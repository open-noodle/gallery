#!/usr/bin/env python3
"""The real-app benchmark's server: a throwaway Gallery holding 200,000 photos of one user.

  library.py up      the server with the full library, restored from its copy, or made first (needs Pillow and piexif:
                     uv run --with pillow --with piexif library.py up)
  library.py down    removes the server; the copy stays in ~/.cache/gallery-realbench

300 pictures go through the server's own upload, so their thumbnails, facts and places are real. The rest are rows copied in the
database that share those files. The same seed always gives the same library.
"""
import argparse
import concurrent.futures
import datetime
import json
import os
import pathlib
import random
import shutil
import subprocess
import tempfile
import time
import urllib.request
import uuid

SEED = 20261231
PHOTOS = 200_000
TEMPLATES = 300
PORT = 28811  # far from the ones other sets of testserver.sh take
IMAGE = 'ghcr.io/open-noodle/gallery-server:v6.0.1'
EMAIL, PASSWORD = 'alice@test.local', 'password'
CACHE = pathlib.Path.home() / '.cache' / 'gallery-realbench'
COPY = CACHE / f"{IMAGE.rpartition(':')[2]}-{SEED}"
PROJECT = 'gna-testserver-realbench-gallery'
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
    }),
    'asset_file': ('assetId', {'id': 'gen_random_uuid()', 'assetId': 'c.id', 'updateId': None}),
    'asset_job_status': ('assetId', {'assetId': 'c.id'}),
    'tag_asset': ('assetId', {'assetId': 'c.id'}),
    'asset_job_status_gallery': ('assetId', {'assetId': 'c.id'}),
    'asset_quality': ('assetId', {'assetId': 'c.id'}),
    'asset_face': ('assetId', {'id': FACE_ID.format('t.id::text'), 'assetId': 'c.id', 'updateId': None}),
}
COPIED_OF_FACES = {
    'face_identity_face': ('assetFaceId', {'assetFaceId': FACE_ID.format('t."assetFaceId"::text'), 'updateId': None}),
}
# Written by a trigger when the photo is, or one row for a person however many photos there are.
NOT_COPIED = {'asset_favorite', 'person', 'face_identity'}


def taken(number: int) -> datetime.datetime:
    return NEWEST - number * STEP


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


def ping() -> bool:
    try:
        with urllib.request.urlopen(f'http://127.0.0.1:{PORT}/api/server/ping', timeout=5) as answer:
            return answer.status == 200
    except OSError:
        return False


def testserver(action):
    subprocess.run([TESTSERVER, action, 'gallery'], check=True, env={
        **os.environ, 'GNA_SET': 'realbench', 'GNA_PORT_OFFSET': str(PORT - 24811), 'GNA_GALLERY_IMAGE': IMAGE})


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
    api.call('PUT', '/system-config', config)
    api.call('PUT', '/users/me/preferences', {'tags': {'enabled': True}, 'ratings': {'enabled': True}})

    with tempfile.TemporaryDirectory() as folder, concurrent.futures.ThreadPoolExecutor(4) as pool:
        made = pictures.make(pathlib.Path(folder), TEMPLATES)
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
    for n in range(60):
        person = api.call('POST', '/people', {'name': f'Person {n + 1:02}'})['id']
        for photo in rng.sample(range(TEMPLATES), rng.randint(1, 3)):
            width, height = pictures.SIZES[photo % len(pictures.SIZES)]
            api.call('POST', '/faces', {
                'assetId': ids[photo], 'personId': person, 'imageWidth': width, 'imageHeight': height,
                'x': rng.randrange(width - 400), 'y': rng.randrange(height - 400), 'width': 320, 'height': 320})
    return ids


def multiply(ids):
    references = psql('''SELECT DISTINCT c.conrelid::regclass::text FROM pg_constraint c
      WHERE c.contype = 'f' AND c.confrelid IN ('asset'::regclass, 'asset_face'::regclass);''').replace('"', '').split()
    require_known(t for t in references if psql(f'SELECT EXISTS (SELECT 1 FROM "{t}");') == 't')

    numbered = ', '.join(f"('{photo}'::uuid, {number})" for number, photo in enumerate(ids))
    statements = ['BEGIN;', f'''CREATE TEMP TABLE copies ON COMMIT DROP AS
      SELECT p.id AS template, n, gen_random_uuid() AS id FROM (VALUES {numbered}) p(id, number),
      generate_series(1, {PHOTOS // TEMPLATES}) n WHERE n * {TEMPLATES} + p.number < {PHOTOS};''',
                  'CREATE INDEX ON copies (template);', 'ANALYZE copies;']
    for table, (key, overrides) in {**COPIED, **COPIED_OF_FACES}.items():
        columns = [tuple(line.split('|')) for line in psql(
            f"SELECT column_name, is_generated FROM information_schema.columns WHERE table_schema = 'public' AND table_name = '{table}' "
            'ORDER BY ordinal_position;').splitlines()]
        statements.append(copy_sql(table, key, [(name, generated == 'ALWAYS') for name, generated in columns], overrides, table in COPIED_OF_FACES))
    psql('\n'.join([*statements, 'COMMIT;', 'VACUUM ANALYZE;']))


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


def up():
    """Always the library as it was made: a server left from before may have been changed."""
    testserver('down')
    if COPY.exists():
        restore()
    else:
        testserver('up')
        multiply(seed_through_the_server())
        save()
    testserver('up')
    if (now := count()) != PHOTOS:
        raise SystemExit(f'the library has {now} photos, not {PHOTOS}')
    print(f'{PHOTOS} photos at http://127.0.0.1:{PORT}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('action', choices=['up', 'down'])
    up() if parser.parse_args().action == 'up' else testserver('down')
