#!/usr/bin/env python3
"""
Records what the servers of tools/testserver.sh answer to the requests of people, for the contract tests of core:sync and core:rest:
contracts/people/<server>/NNN-name.json, as record_collections.py does for albums and spaces.

  GNA_SET=s22 GNA_PORT_OFFSET=2200 tools/record_people.py [gallery old immich]

These servers recognize no faces. People and their faces are made through the API, and the people of spaces, which only recognition
makes, with SQL in the test server's own database.
"""
import os
import pathlib
import subprocess
import sys
import time
import uuid

import record_collections
from record_collections import PORTS, Recorder

record_collections.ROOT = pathlib.Path(__file__).resolve().parent.parent / "contracts" / "people"


def recognized(db, faces):
    """Pets are listed once they are individuals, which they are by an embedding of their face."""
    if not db.has("pet_search"):
        return
    size = db.sql("SELECT atttypmod FROM pg_attribute WHERE attrelid = 'pet_search'::regclass AND attname = 'embedding'")
    db.sql(f"""INSERT INTO pet_search ("faceId", embedding) SELECT f, array_fill(0.1, ARRAY[{size}])::vector FROM ({faces}) x(f) ON CONFLICT DO NOTHING""")


class Database:
    def __init__(self, server):
        name = os.environ.get("GNA_SET")
        self.container = f"gna-testserver{'-' + name if name else ''}-{server}-database-1"

    def sql(self, text):
        done = subprocess.run(
            ["docker", "exec", "-i", self.container, "psql", "-U", "postgres", "-d", "immich", "-At", "-v", "ON_ERROR_STOP=1", "-c", text],
            capture_output=True, text=True,
        )
        assert done.returncode == 0, (text, done.stderr)
        return done.stdout.strip()

    def has(self, table, column=None):
        where = f"table_name = '{table}'" + (f" AND column_name = '{column}'" if column else "")
        return self.sql(f"SELECT count(*) FROM information_schema.columns WHERE {where}") != "0"


def scenario(server):
    r = Recorder(server)
    db = Database(server)
    me, ben, eve = r.user("me"), r.user("ben"), r.user("eve")
    mine = [r.photo(me, seed) for seed in (41, 42, 43)]
    bens = [r.photo(ben, seed) for seed in (51, 52, 53)]
    time.sleep(8)  # sizes, which faces need
    stranger = str(uuid.uuid4())

    def face(user, asset, person):
        r.ok("POST", "/api/faces", user["token"], {
            "assetId": asset, "personId": person, "x": 1, "y": 1, "width": 4, "height": 4, "imageWidth": 8, "imageHeight": 8,
        })

    def person(user, assets, **fields):
        made = r.ok("POST", "/api/people", user["token"], fields)["id"]
        for asset in assets:
            face(user, asset, made)
        return made

    ann = person(me, mine[:1], name="Ann", birthDate="1990-01-02")
    fay = person(me, mine[:1], name="Fay", isFavorite=True)
    unnamed = person(me, mine)
    few = person(me, mine[:2])
    hidden = person(me, mine[:1], name="Hidden", isHidden=True)
    rex = person(me, mine[:1], name="Rex")
    if server == "gallery":
        r.ok("PATCH", f"/api/people/{rex}", me["token"], {"type": "pet"})
    elif server == "old":
        db.sql(f"UPDATE person SET type = 'pet' WHERE id = '{rex}'")
    if server != "immich":
        key = "personGroupId" if db.has("asset_face", "personGroupId") else "personId"
        recognized(db, f"""SELECT id FROM asset_face WHERE "{key}" = '{rex}'""")

    family = watched = bella = blank = secret = spaniel = carl = stranger
    if server != "immich":
        # A space of Ben's the viewer edits, and one they only see.
        family = r.ok("POST", "/api/shared-spaces", ben["token"], {"name": "Family"})["id"]
        watched = r.ok("POST", "/api/shared-spaces", ben["token"], {"name": "Watched"})["id"]
        for space, role in ((family, "editor"), (watched, "viewer")):
            r.ok("POST", f"/api/shared-spaces/{space}/members", ben["token"], {"userId": me["id"], "role": role})
            r.ok("PATCH", f"/api/shared-spaces/{space}/members/me/timeline", me["token"], {"showInTimeline": True})
            r.ok("POST", f"/api/shared-spaces/{space}/assets", ben["token"], {"assetIds": bens})
        time.sleep(4)  # whatever the server does about faces by itself

        group = "personGroupId" if db.has("asset_face", "personGroupId") else "personId"

        def of_space(space, name, assets, is_hidden=False, kind="person", identity=None):
            """One of Ben's people, and the profile the space has of them. Returns the profile and the identity."""
            if identity is None:
                owned = person(ben, assets, name=name or "Somebody of Ben's")
                time.sleep(1)
                identity = db.sql(
                    f"""SELECT "identityId" FROM person_identity WHERE "personGroupId" = '{owned}'""" if db.has("person_identity")
                    else f"""SELECT "identityId" FROM person WHERE id = '{owned}'"""
                )
                if not identity:
                    identity = db.sql(f"INSERT INTO face_identity (type) VALUES ('{kind}') RETURNING id").splitlines()[0]
                    if db.has("person_identity"):
                        db.sql(f"""INSERT INTO person_identity ("personGroupId", "ownerId", "identityId") VALUES ('{owned}', '{ben["id"]}', '{identity}')""")
                    else:
                        db.sql(f"""UPDATE person SET "identityId" = '{identity}' WHERE id = '{owned}'""")
                db.sql(
                    f"""INSERT INTO face_identity_face ("assetFaceId", "identityId") SELECT id, '{identity}' FROM asset_face WHERE "{group}" = '{owned}' ON CONFLICT DO NOTHING"""
                )
            faces = f"""SELECT "assetFaceId" FROM face_identity_face WHERE "identityId" = '{identity}'"""
            db.sql(f"""DELETE FROM shared_space_person WHERE "spaceId" = '{space}' AND "identityId" = '{identity}'""")
            if kind == "pet":
                recognized(db, faces)
            made = db.sql(
                f"""INSERT INTO shared_space_person ("spaceId", name, "isHidden", type, "identityId", "faceCount", "assetCount", "representativeFaceId")
                VALUES ('{space}', '{name}', {is_hidden}, '{kind}', '{identity}', {len(assets)}, {len(assets)}, ({faces} LIMIT 1)) RETURNING id"""
            ).splitlines()[0]
            db.sql(f"""INSERT INTO shared_space_person_face ("personId", "assetFaceId") SELECT '{made}', f."assetFaceId" FROM ({faces}) f""")
            return made, identity

        bella, identity = of_space(family, "Bella", bens[:2])
        of_space(watched, "Bella of Watched", bens[:2], identity=identity)
        blank, _ = of_space(family, "", bens)
        secret, _ = of_space(family, "Secret", bens[:1], is_hidden=True)
        spaniel, _ = of_space(family, "Spaniel", bens[:1], kind="pet")
        carl, _ = of_space(watched, "Carl", bens[:1])

    def everybody(name, **more):
        r.record(name, me, "GET", "/people", query={"withSharedSpaces": True, "withHidden": False, "page": 1, "size": 1000, **more})

    def of(name, space, **more):
        r.record(name, me, "GET", f"/shared-spaces/{space}/people", query={"limit": 100, "offset": 0, "withHidden": False, **more})

    everybody("everybody")
    everybody("everybody-people", type="person")
    everybody("everybody-pets", type="pet")
    of("people", family)
    of("people-pets", family, type="pet")
    of("people-people", family, type="person")
    of("people-of-a-stranger", stranger)
    one = f"/shared-spaces/{family}/people"
    r.record("person", me, "GET", f"{one}/{bella}")
    r.record("person-unknown", me, "GET", f"{one}/{uuid.uuid4()}")
    r.record("person-of-a-stranger", eve, "GET", f"{one}/{bella}")
    r.record("photos", me, "GET", f"{one}/{bella}/assets")
    r.record("photos-of-a-stranger", eve, "GET", f"{one}/{bella}/assets")
    r.record("on", me, "GET", f"/assets/{bens[0]}")

    r.record("own-name", me, "PATCH", f"/people/{ann}", {"name": "Anna"}, expect=200)
    r.record("own-birthday", me, "PATCH", f"/people/{ann}", {"birthDate": "1991-02-03"}, expect=200)
    r.record("own-name-taken", me, "PATCH", f"/people/{ann}", {"name": ""}, expect=200)
    r.record("own-birthday-to-come", me, "PATCH", f"/people/{ann}", {"birthDate": "2190-01-01"})
    r.record("own-unknown", me, "PATCH", f"/people/{uuid.uuid4()}", {"name": "No"})
    # The profile of a space is no person of the viewer's, whatever the endpoint.
    r.record("own-of-a-space", me, "PATCH", f"/people/{bella}", {"name": "No"})
    r.record("space-name", me, "PUT", f"{one}/{bella}", {"name": "Isabella"})
    r.record("space-birthday", me, "PUT", f"{one}/{bella}", {"birthDate": "1991-02-03"})
    r.record("space-name-long", me, "PUT", f"{one}/{bella}", {"name": "x" * 101})
    r.record("space-birthday-to-come", me, "PUT", f"{one}/{spaniel}", {"birthDate": "2190-01-01"})
    r.record("space-unknown", me, "PUT", f"{one}/{uuid.uuid4()}", {"name": "No"})
    r.record("space-as-viewer", me, "PUT", f"/shared-spaces/{watched}/people/{carl}", {"name": "No"})
    r.record("space-of-a-stranger", eve, "PUT", f"{one}/{bella}", {"name": "No"})
    r.record("space-of-another", me, "PUT", f"{one}/{carl}", {"name": "No"})
    everybody("everybody-after")
    r.write({
        "me": me["id"], "ben": ben["id"], "a": mine[0], "bens": bens[0], "bens2": bens[1], "stranger": stranger, "family": family, "watched": watched,
        "ann": ann, "fay": fay, "unnamed": unnamed, "few": few, "hidden": hidden, "rex": rex, "bella": bella, "blank": blank, "secret": secret,
        "spaniel": spaniel, "carl": carl,
    })


if __name__ == "__main__":
    for name in sys.argv[1:] or PORTS:
        scenario(name)
