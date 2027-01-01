#!/usr/bin/env python3
"""The real-app benchmark's server: a throwaway Gallery holding 200,000 photos of one user.

  library.py up      the server with the full library, restored from its copy, or made first (needs Pillow and piexif:
                     uv run --with pillow --with piexif library.py up)
  library.py down    removes the server; the copy stays in ~/.cache/gallery-realbench

300 pictures go through the server's own upload, so their thumbnails, facts and places are real. The rest are rows copied in the
database that share those files. The same seed always gives the same library.
"""
import argparse
import collections
import concurrent.futures
import datetime
import fcntl
import hashlib
import json
import os
import pathlib
import random
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.request
import uuid

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))

from bench import Unusable

SEED = 20261231
PHOTOS = 200_000
TRASHED = 1_500  # older than the others and on top of them
ALL = PHOTOS + TRASHED
TEMPLATES = 300
PEOPLE = 300
ALBUMS, BIG_ALBUM = 60, 10_000
SPACES, BIG_SPACE = 10, 20_000
MEMORIES = 6
TRIP = 150  # photos in a row from one place
# Two devices measured at once have a server each: REALBENCH_SERVER=2 for the second.
SERVER = int(os.environ.get('REALBENCH_SERVER', 1))
SET = 'realbench' + (str(SERVER) if SERVER > 1 else '')
PORT = 28711 + 100 * SERVER  # far from the ones other sets of testserver.sh take
IMAGE = 'ghcr.io/open-noodle/gallery-server:v6.0.1'
EMAIL, PASSWORD = 'alice@test.local', 'password'
CACHE = pathlib.Path.home() / '.cache' / 'gallery-realbench'
VERSION = 2  # of what is in the library: raise it with a change here, or the old copy is used
COPY = CACHE / f"{IMAGE.rpartition(':')[2]}-{SEED}-{VERSION}"
PROJECT = f'gna-testserver-{SET}-gallery'
VOLUMES = ('data', 'postgres')
TAR_IMAGE = 'node:24-alpine'  # the test server's own, so nothing else is pulled
TESTSERVER = pathlib.Path(__file__).resolve().parents[1] / 'testserver.sh'

NEWEST = datetime.datetime(2026, 12, 31, 12)
STEP = datetime.timedelta(days=365 * 20) / PHOTOS
SHIFT = f"- c.n * interval '{TEMPLATES * STEP.total_seconds()} seconds'"

FACE_ID = "overlay(overlay(md5({} || c.n::text) placing '4' from 13) placing '8' from 17)::uuid"
# What seeding copies: the column that names the photo (or the face) and what a copy has of its own. None leaves the column's
# default: updateId has to differ, the sync pages by it.
COPIED = {
    'asset': ('id', {
        'id': 'c.id', 'checksum': "substring(sha256(c.id::text::bytea) from 1 for 20)", 'updateId': None,
        **{name: f't."{name}" {SHIFT}' for name in ('fileCreatedAt', 'fileModifiedAt', 'localDateTime')},
    }),
    'asset_exif': ('assetId', {
        'assetId': 'c.id', 'updateId': None, **{name: f't."{name}" {SHIFT}' for name in ('dateTimeOriginal', 'modifyDate')},
        **{name: f'c."{name}"' for name in ('latitude', 'longitude', 'city', 'state', 'country')},
    }),
    'asset_file': ('assetId', {'id': 'gen_random_uuid()', 'assetId': 'c.id', 'updateId': None}),
    'asset_job_status': ('assetId', {'assetId': 'c.id'}),
    'tag_asset': ('assetId', {'assetId': 'c.id'}),
    'asset_job_status_gallery': ('assetId', {'assetId': 'c.id'}),
    'asset_quality': ('assetId', {'assetId': 'c.id'}),
    'asset_face': ('assetId', {'id': FACE_ID.format('t.id::text'), 'assetId': 'c.id', 'updateId': None, 'personGroupId': 'c."personGroupId"'}),
}
COPIED_OF_FACES = {
    'face_identity_face': ('assetFaceId', {'assetFaceId': FACE_ID.format('t."assetFaceId"::text'), 'updateId': None, 'identityId': 'c."identityId"'}),
}
# Written by a trigger when the photo is, or one row for a person however many photos there are.
NOT_COPIED = {'asset_favorite', 'person', 'face_identity'}


def taken(number: int) -> datetime.datetime:
    return NEWEST - number * STEP


Facts = collections.namedtuple('Facts', 'place north east person')


def facts_of(number: int) -> Facts:
    """Where a photo was taken, as the number of a place and the degrees from its middle, and who is on it. Every other trip or so is
    at home, place 0; a few people are on many photos and most on few."""
    trip = random.Random(f'{SEED}-trip-{number // TRIP}')
    place = 0 if trip.random() < .5 else trip.randrange(1, TEMPLATES)
    rng = random.Random(f'{SEED}-photo-{number}')
    north, east = (max(-.19, min(.19, rng.gauss(0, .03))) for _ in range(2))
    return Facts(place, round(north, 5), round(east, 5), int(PEOPLE * rng.random() ** 2.5))


def copy_sql(table, key, columns, overrides, of_face=False):
    """Copies the rows of the template photos in `table`, `columns` being (name, is_generated) as the database has them."""
    names = [name for name, generated in columns if not generated]
    for name in overrides:
        if name not in names:
            raise KeyError(f'{table} has no column {name}')
    names = [name for name in names if overrides.get(name, '') is not None]
    into = ', '.join(f'"{name}"' for name in names)
    values = ', '.join(overrides.get(name, f't."{name}"') for name in names)
    photo = f'JOIN asset_face f ON f.id = t."{key}" JOIN copies c ON c.template = f."assetId"' if of_face else f'JOIN copies c ON c.template = t."{key}"'
    return f'INSERT INTO "{table}" ({into}) SELECT {values} FROM "{table}" t {photo};'


def require_known(tables):
    unknown = sorted(set(tables) - set(COPIED) - set(COPIED_OF_FACES) - NOT_COPIED)
    if unknown:
        raise SystemExit(f"seeding does not know how to copy {', '.join(unknown)}: add it to COPIED")


def psql(sql):
    return subprocess.run(
        ['docker', 'exec', '-i', f'{PROJECT}-database-1', 'psql', '-U', 'postgres', '-d', 'immich', '-qAt', '-v', 'ON_ERROR_STOP=1'],
        input=sql, text=True, check=True, stdout=subprocess.PIPE).stdout.strip()


def count() -> int:
    return int(psql('''SELECT count(*) FROM asset WHERE "deletedAt" IS NULL AND visibility = 'timeline';'''))


def require_whole():
    if (photos := count()) != PHOTOS:
        raise Unusable(f'the library has {photos} photos, not {PHOTOS}')


def ping() -> bool:
    try:
        with urllib.request.urlopen(f'http://127.0.0.1:{PORT}/api/server/ping', timeout=5) as answer:
            return answer.status == 200
    except OSError:
        return False


def testserver(action):
    subprocess.run([TESTSERVER, action, 'gallery'], check=True, env={
        # Its passwords are known: this computer only, whatever the shell says. ios.py changes them before it opens a door.
        **os.environ, 'GNA_BIND': '127.0.0.1', 'GNA_SET': SET, 'GNA_PORT_OFFSET': str(PORT - 24811), 'GNA_GALLERY_IMAGE': IMAGE})


class Api:
    def __init__(self):
        self.token = None
        self.token = self.call('POST', '/auth/login', {'email': EMAIL, 'password': PASSWORD})['accessToken']

    def call(self, method, path, body=None, kind='application/json'):
        data = body if isinstance(body, bytes) else None if body is None else json.dumps(body).encode()
        headers = {'Content-Type': kind} | ({'Authorization': f'Bearer {self.token}'} if self.token else {})
        request = urllib.request.Request(f'http://127.0.0.1:{PORT}/api{path}', data, headers, method=method)
        with urllib.request.urlopen(request, timeout=60) as answer:
            text = answer.read()
        return json.loads(text) if text else None

    def upload(self, path, when, favorite):
        edge = uuid.uuid4().hex
        moment = when.isoformat(timespec='milliseconds') + 'Z'
        fields = {'fileCreatedAt': moment, 'fileModifiedAt': moment, 'filename': path.name, 'isFavorite': str(favorite).lower()}
        body = b''.join(f'--{edge}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n'.encode() for k, v in fields.items())
        body += (f'--{edge}\r\nContent-Disposition: form-data; name="assetData"; filename="{path.name}"\r\n'
                 'Content-Type: image/jpeg\r\n\r\n').encode() + path.read_bytes() + f'\r\n--{edge}--\r\n'.encode()
        return self.call('POST', '/assets', body, f'multipart/form-data; boundary={edge}')['id']


def wait_for(what, sql, wanted, limit=300):
    end = time.monotonic() + limit
    while (now := int(psql(sql))) != wanted:
        if time.monotonic() > end:
            raise SystemExit(f'{what}: {now} of {wanted} after {limit} s')
        time.sleep(1)


def seed_through_the_server():
    import pictures

    api = Api()
    config = api.call('GET', '/system-config')
    # Nothing may change the library between two builds, and midnight is no exception.
    for name, value in config['nightlyTasks'].items():
        if isinstance(value, bool):
            config['nightlyTasks'][name] = False
    config['newVersionCheck']['enabled'] = False
    config['trash']['days'] = 36_500
    api.call('PUT', '/system-config', config)
    api.call('PUT', '/users/me/preferences', {'tags': {'enabled': True}, 'ratings': {'enabled': True}, 'folders': {'enabled': True}})

    with tempfile.TemporaryDirectory() as folder, concurrent.futures.ThreadPoolExecutor(4) as pool:
        # Berlin, and as many of the places the server knows.
        elsewhere = psql(f"SELECT latitude, longitude FROM geodata_places ORDER BY md5(id::text || '{SEED}') LIMIT {TEMPLATES - 1};").splitlines()
        made = pictures.make(pathlib.Path(folder), [(52.52, 13.405), *(tuple(map(float, line.split('|'))) for line in elsewhere)])
        ids = list(pool.map(lambda n: api.upload(made[n], taken(n), n % 10 == 0), range(TEMPLATES)))
        wait_for('thumbnails and facts', '''SELECT count(*) FROM asset a JOIN asset_exif e ON e."assetId" = a.id
          WHERE a.thumbhash IS NOT NULL AND e."dateTimeOriginal" IS NOT NULL AND e.city IS NOT NULL
          AND (SELECT count(*) FROM asset_file f WHERE f."assetId" = a.id AND f.type IN ('preview', 'thumbnail')) = 2;''', TEMPLATES)

    rng = random.Random(SEED)
    tags = [api.call('POST', '/tags', {'name': f'Tag {n + 1:02}'})['id'] for n in range(40)]
    tagged = {tag: [] for tag in tags}
    for photo in ids:
        for tag in rng.sample(tags, 3):
            tagged[tag].append(photo)
    for tag, photos in tagged.items():
        if photos:
            api.call('PUT', f'/tags/{tag}/assets', {'ids': photos})
    for photo in range(PEOPLE):
        person = api.call('POST', '/people', {'name': f'Person {photo + 1:03}'})['id']
        width, height = pictures.SIZES[photo % len(pictures.SIZES)]
        api.call('POST', '/faces', {
            'assetId': ids[photo], 'personId': person, 'imageWidth': width, 'imageHeight': height,
            'x': rng.randrange(width - 400), 'y': rng.randrange(height - 400), 'width': 320, 'height': 320})
    return ids


def multiply(ids):
    references = psql('''SELECT DISTINCT c.conrelid::regclass::text FROM pg_constraint c
      WHERE c.contype = 'f' AND c.confrelid IN ('asset'::regclass, 'asset_face'::regclass);''').replace('"', '').split()
    require_known(t for t in references if psql(f'SELECT EXISTS (SELECT 1 FROM "{t}");') == 't')

    # A photo's own facts, with the names the server gave the places and people of the first ones.
    rows = '\n'.join('\t'.join(map(str, (ids[n % TEMPLATES], n // TEMPLATES, facts.north, facts.east, ids[facts.place], ids[facts.person])))
                     for n in range(TEMPLATES, ALL) for facts in [facts_of(n)])
    statements = ['BEGIN;', 'CREATE TEMP TABLE facts (template uuid, n int, north float, east float, place uuid, person uuid) ON COMMIT DROP;',
                  f'COPY facts FROM STDIN;\n{rows}\n\\.', '''CREATE TEMP TABLE copies ON COMMIT DROP AS
      SELECT facts.template, facts.n, gen_random_uuid() AS id, p.latitude + north AS latitude, p.longitude + east AS longitude, p.city, p.state, p.country,
        f."personGroupId", i."identityId"
      FROM facts JOIN asset_exif p ON p."assetId" = facts.place JOIN asset_face f ON f."assetId" = facts.person
      JOIN face_identity_face i ON i."assetFaceId" = f.id;''',
                  'CREATE INDEX ON copies (template);', 'ANALYZE copies;']
    for table, (key, overrides) in {**COPIED, **COPIED_OF_FACES}.items():
        columns = [tuple(line.split('|')) for line in psql(
            f"SELECT column_name, is_generated FROM information_schema.columns WHERE table_schema = 'public' AND table_name = '{table}' "
            'ORDER BY ordinal_position;').splitlines()]
        statements.append(copy_sql(table, key, [(name, generated == 'ALWAYS') for name, generated in columns], overrides, table in COPIED_OF_FACES))
    psql('\n'.join([*statements, 'COMMIT;', 'VACUUM ANALYZE;']))


def collect():
    """What a person makes of the photos, through the server: albums, spaces, memories and a trash."""
    api = Api()
    rng = random.Random(f'{SEED}-collections')
    ids = psql('SELECT id FROM asset ORDER BY "fileCreatedAt" DESC, id;').splitlines()
    kept, trashed = ids[:PHOTOS], ids[PHOTOS:]
    api.call('DELETE', '/assets', {'ids': trashed})

    def run(length):
        """Photos in a row, as those of an album are."""
        start = rng.randrange(PHOTOS - length)
        return kept[start:start + length]

    for n in range(ALBUMS):
        api.call('POST', '/albums', {'albumName': f'Album {n + 1:02}', 'assetIds': run(BIG_ALBUM if n == 0 else rng.randrange(20, 600))})
    others = [user['id'] for user in api.call('GET', '/users') if user['email'] != EMAIL]
    for n in range(SPACES):
        space = api.call('POST', '/shared-spaces', {'name': f'Space {n + 1:02}'})['id']
        for user in others:
            api.call('POST', f'/shared-spaces/{space}/members', {'userId': user, 'role': 'editor'})
        photos = run(BIG_SPACE if n == 0 else rng.randrange(50, 1_000))
        for start in range(0, len(photos), 5_000):
            api.call('POST', f'/shared-spaces/{space}/assets', {'assetIds': photos[start:start + 5_000]})
    for n in range(MEMORIES):
        # Shown on whatever day the library is used.
        api.call('POST', '/memories', {
            'type': 'on_this_day', 'data': {'year': 2025 - n}, 'memoryAt': f'{2025 - n}-12-31T12:00:00.000Z', 'assetIds': run(12),
            'showAt': '2026-01-01T00:00:00.000Z', 'hideAt': '2099-01-01T00:00:00.000Z'})
    # Matching the faces of a space goes on after the answer.
    quiet, end = 0, time.monotonic() + 1_800
    while quiet < 5:
        if time.monotonic() > end:
            raise SystemExit('the server is still busy with the collections')
        jobs = api.call('GET', '/jobs').values()
        busy = sum(job['jobCounts'][state] for job in jobs for state in ('active', 'waiting', 'delayed'))
        quiet = 0 if busy else quiet + 1
        time.sleep(1)
    psql('VACUUM ANALYZE;')


def in_volume(volume, folder, command):
    subprocess.run(['docker', 'run', '--rm', '-v', f'{PROJECT}_{volume}:/volume', '-v', f'{folder}:/copy', TAR_IMAGE,
                    'sh', '-c', command], check=True)


def save():
    partial = COPY.with_name(COPY.name + '.partial')
    shutil.rmtree(partial, ignore_errors=True)
    partial.mkdir(parents=True)
    # A stopped server's files are a copy of it, statistics and indexes included.
    subprocess.run(['docker', 'compose', '-p', PROJECT, 'stop'], check=True)
    for volume in VOLUMES:
        in_volume(volume, partial, f'tar -cf /copy/{volume}.tar -C /volume .')
    partial.rename(COPY)


def restore():
    for volume in VOLUMES:
        subprocess.run(['docker', 'volume', 'create', '--label', f'com.docker.compose.project={PROJECT}',
                        '--label', f'com.docker.compose.volume={volume}', f'{PROJECT}_{volume}'], check=True, stdout=subprocess.DEVNULL)
        in_volume(volume, COPY, f'tar -xf /copy/{volume}.tar -C /volume')


def hold():
    """This server for one run, until what is returned is closed or the process ends."""
    CACHE.mkdir(parents=True, exist_ok=True)
    lock = open(CACHE / f'{SET}.lock', 'w')
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        lock.close()
        raise SystemExit(f'another run has server {SERVER}: put REALBENCH_SERVER={SERVER + 1} in front')
    return lock


def up():
    """Always the library as it was made: a server left from before may have been changed."""
    testserver('down')
    if COPY.exists():
        restore()
    else:
        testserver('up')
        multiply(seed_through_the_server())
        collect()
        save()
    testserver('up')
    if (now := count()) != PHOTOS:
        raise SystemExit(f'the library has {now} photos, not {PHOTOS}')
    print(f'{PHOTOS} photos at http://127.0.0.1:{PORT}')


def journeys(result, names, measured, out, before=None):
    """Measures `names` one after the other into `out`. If one fails, what was measured by then stays beside it as `.partial`, and a
    run given that as `before` signs in again (the first name) and goes on from there."""
    done = (before or {}).get('journeys', {})
    partial = out.with_suffix('.partial')
    partial.parent.mkdir(parents=True, exist_ok=True)
    if done:
        result['resumedAt'] = next((name for name in names if name not in done), None)
    for name in names:
        new = None if name in done and name != names[0] else measured(name)
        result['journeys'][name] = done.get(name, new)
        partial.write_text(json.dumps({**result, 'journeys': {**done, **result['journeys']}}, indent=1) + '\n')
    result['journeys'] = {name: result['journeys'][name] for name in names}


def keep(result, out):
    out.write_text(json.dumps(result, indent=1) + '\n')
    out.with_suffix('.partial').unlink(missing_ok=True)


def earlier(partial, result):
    """What an earlier run had, if it measured the same thing as `result` is going to, in the same way and on the same kind of device."""
    before = json.loads(pathlib.Path(partial).read_text())
    for key in ('commit', 'library', 'image', 'driver', 'device', 'trial'):
        if before.get(key) != result.get(key):
            raise SystemExit(f'{partial} has another {key}: {before.get(key)}, not {result.get(key)}')
    return before


def driver(*sources):
    """Which steps measured: two results of different steps cannot be compared."""
    sha = hashlib.sha256()
    for path in sorted(sources):
        sha.update(path.name.encode() + b'\0' + path.read_bytes())
    return sha.hexdigest()[:12]


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('action', choices=['up', 'down'])
    action, held = parser.parse_args().action, hold()
    up() if action == 'up' else testserver('down')
