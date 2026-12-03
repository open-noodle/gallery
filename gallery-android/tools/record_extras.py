#!/usr/bin/env python3
"""
Records what the servers of tools/testserver.sh answer about Spatial Scene and the moments of people in videos (slice 38), for the
contract tests of core:rest: contracts/extras/<server>/NNN-name.json, as record_collections.py does for albums and spaces.

  GNA_SET=s38 GNA_PORT_OFFSET=3800 tools/record_extras.py [gallery old immich]

These servers run no machine learning. A depth map is a PNG put into the server's volume with a row of SQL, and the moments of a
face are a row of SQL beside a face made through the API, on a short video the server's own ffmpeg makes. Pictures are recorded by
their status and type, not their bytes: the app reads them through its image loader.
"""
import os
import pathlib
import subprocess
import sys
import time
import uuid

import record_collections
from record_collections import PORTS, Recorder, png
from record_people import Database

record_collections.ROOT = pathlib.Path(__file__).resolve().parent.parent / "contracts" / "extras"


def container(server, part):
    name = os.environ.get("GNA_SET")
    return f"gna-testserver{'-' + name if name else ''}-{server}-{part}-1"


def video(server):
    """Two seconds of colour bars, made by the server's ffmpeg, read back here."""
    made = subprocess.run(
        ["docker", "exec", container(server, "server"), "sh", "-c",
         "ffmpeg -loglevel error -y -f lavfi -i testsrc=size=320x240:rate=10 -t 4 -pix_fmt yuv420p /tmp/recorder.mp4 && cat /tmp/recorder.mp4"],
        capture_output=True,
    )
    assert made.returncode == 0, made.stderr
    return made.stdout


def upload(r, user, name, data, kind):
    boundary = "boundary" + uuid.uuid4().hex
    at = "2024-03-01T10:00:00.000Z"
    parts = b""
    for field, value in {"deviceAssetId": name, "deviceId": "recorder", "fileCreatedAt": at, "fileModifiedAt": at}.items():
        parts += f'--{boundary}\r\nContent-Disposition: form-data; name="{field}"\r\n\r\n{value}\r\n'.encode()
    parts += f'--{boundary}\r\nContent-Disposition: form-data; name="assetData"; filename="{name}"\r\nContent-Type: {kind}\r\n\r\n'.encode()
    parts += data + f"\r\n--{boundary}--\r\n".encode()
    return r.ok("POST", "/api/assets", user["token"], raw=parts, headers={"Content-Type": f"multipart/form-data; boundary={boundary}"})["id"]


def picture(r, name, user, path, query=None):
    """A picture's answer: its status and type, as text."""
    url = "/api" + path + ("?" + "&".join(f"{k}={v}" for k, v in query.items()) if query else "")
    request = __import__("urllib.request").request.Request(r.base + url, method="GET")
    request.add_header("Authorization", f"Bearer {user['token']}")
    request.add_header("x-gallery-app", "android")
    try:
        with __import__("urllib.request").request.urlopen(request, timeout=60) as answer:
            status, kind, size = answer.status, answer.headers.get("Content-Type", ""), len(answer.read())
    except __import__("urllib.error").error.HTTPError as error:
        status, kind, size = error.code, error.headers.get("Content-Type", ""), len(error.read())
    fixture = {"request": {"method": "GET", "path": "/api" + path}, "response": {"status": status, "body": f"{kind.split(';')[0]}, {'a picture' if status < 300 and size else 'no picture'}"}}
    if query:
        fixture["request"]["query"] = {k: str(v) for k, v in query.items()}
    r.recorded.append((name, fixture))


def scenario(server):
    r = Recorder(server)
    db = Database(server)
    me, eve = r.user("me"), r.user("eve")
    deep = r.photo(me, 61)
    flat = r.photo(me, 62)
    film = upload(r, me, "v1.mp4", video(server), "video/mp4")
    time.sleep(8)  # sizes and the video's metadata

    gallery = server == "gallery"
    if gallery:
        # The administrator turns Spatial Scene on, which needs machine learning on; no server answers it here.
        config = r.ok("GET", "/api/system-config", r.admin["token"])
        config["machineLearning"]["enabled"] = True
        config["machineLearning"]["spatialScene"]["enabled"] = True
        config["machineLearning"]["spatialScene"]["offer"] = "all"
        r.ok("PUT", "/api/system-config", r.admin["token"], config)
        depth = png(7)
        done = subprocess.run(["docker", "exec", "-i", container(server, "server"), "sh", "-c", "cat > /data/thumbs/recorder_depth.png"], input=depth)
        assert done.returncode == 0
        db.sql(
            f"""INSERT INTO asset_spatial_scene ("assetId", path, width, height, "boundarySharpness", "edgeDensity", "foregroundRatio", focus, "modelName", "createdAt")
            VALUES ('{deep}', '/data/thumbs/recorder_depth.png', 8, 8, 0.5, 0.5, 0.3, 0.6, 'depth-anything-v2-small', '2026-11-17T10:00:00Z')"""
        )

    r.record("features", me, "GET", "/server/features")
    r.record("deep", me, "GET", f"/assets/{deep}", expect=200)
    r.record("flat", me, "GET", f"/assets/{flat}", expect=200)
    r.record("film", me, "GET", f"/assets/{film}", expect=200)
    picture(r, "depth", me, f"/assets/{deep}/depth", {"c": "x", "v": "2026-11-17T10:00:00.000Z"})
    picture(r, "depth-none", me, f"/assets/{flat}/depth")
    picture(r, "depth-of-a-stranger", eve, f"/assets/{deep}/depth")
    # Per-photo actions came after this release: what it answers is what a client finds when it asks anyway.
    r.record("refresh", me, "POST", f"/assets/{deep}/depth")
    r.record("offer", me, "PUT", f"/assets/{flat}/spatial-scene", {"offered": True})
    r.record("refresh-of-a-stranger", eve, "POST", f"/assets/{deep}/depth")

    # Alex has two faces in the video and one in a photo; a face of nobody's is left out.
    alex = r.ok("POST", "/api/people", me["token"], {"name": "Alex"})["id"]
    bo = r.ok("POST", "/api/people", me["token"], {"name": "Bo"})["id"]

    def face(asset, person):
        r.ok("POST", "/api/faces", me["token"], {
            "assetId": asset, "personId": person, "x": 40, "y": 30, "width": 80, "height": 90, "imageWidth": 320, "imageHeight": 240,
        })

    face(film, alex)
    face(film, alex)
    face(film, bo)
    face(deep, alex)
    faces = r.record("faces", me, "GET", "/faces", query={"id": film}, expect=200)
    by_person = {}
    for one in faces:
        by_person.setdefault((one.get("person") or {}).get("id"), []).append(one["id"])
    first, second = by_person[alex]
    if gallery:
        for face_id, sightings in (
            (first, '[{"t":0.5,"x1":40,"y1":30,"x2":120,"y2":120,"score":0.8},{"t":2.5,"x1":60,"y1":30,"x2":140,"y2":120,"score":0.9}]'),
            (second, '[{"t":1.5,"x1":100,"y1":40,"x2":180,"y2":130,"score":0.95}]'),
        ):
            best = 2.5 if face_id == first else 1.5
            db.sql(
                f"""INSERT INTO asset_face_video_frame ("faceId", path, "timeSeconds", quality, sightings, version)
                VALUES ('{face_id}', '/data/thumbs/recorder_depth.png', {best}, 0.9, '{sightings}'::jsonb, 1)"""
            )
    r.record("sightings", me, "GET", f"/faces/{first}/sightings")
    r.record("sightings-second", me, "GET", f"/faces/{second}/sightings")
    r.record("sightings-of-the-poster", me, "GET", f"/faces/{by_person[bo][0]}/sightings")
    r.record("sightings-of-a-stranger", eve, "GET", f"/faces/{first}/sightings")
    r.record("sightings-unknown", me, "GET", f"/faces/{uuid.uuid4()}/sightings")
    picture(r, "sighting-picture", me, f"/faces/{first}/sightings/thumbnail", {"time": "2.5"})
    picture(r, "sighting-picture-elsewhere", me, f"/faces/{first}/sightings/thumbnail", {"time": "3.5"})
    r.write({"me": me["id"], "eve": eve["id"], "deep": deep, "flat": flat, "film": film, "alex": alex, "bo": bo, "first": first, "second": second})


if __name__ == "__main__":
    for name in sys.argv[1:] or PORTS:
        scenario(name)
