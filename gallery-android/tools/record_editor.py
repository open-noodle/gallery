#!/usr/bin/env python3
"""
Records what the servers of tools/testserver.sh answer to the requests of the editor, for the contract tests of core:rest:
contracts/editor/<server>/NNN-name.json, in the form of record_collections.py.

  GNA_SET=s34 GNA_PORT_OFFSET=3400 tools/record_editor.py [gallery old immich]

Crop, rotate and mirror are Immich's (`/assets/{id}/edits`); colour adjustments (`/adjust`) and video trims (`/trim`) are
Gallery's alone, from 5.11.1 on. What an older Gallery or stock Immich answers to those is recorded too: the app never asks them.
"""
import pathlib
import sys
import time
import uuid

import record_collections
from record_collections import PORTS, Recorder

record_collections.ROOT = record_collections.ROOT.parent / "editor"
VIDEO = pathlib.Path(__file__).resolve().parents[2] / "server" / "test" / "fixtures" / "videos" / "normal.mp4"


def upload(r, user, name, data, kind):
    boundary = "boundary" + uuid.uuid4().hex
    at = "2024-03-01T10:00:00.000Z"
    parts = b""
    for field, value in {"deviceAssetId": name, "deviceId": "recorder", "fileCreatedAt": at, "fileModifiedAt": at}.items():
        parts += f'--{boundary}\r\nContent-Disposition: form-data; name="{field}"\r\n\r\n{value}\r\n'.encode()
    parts += f'--{boundary}\r\nContent-Disposition: form-data; name="assetData"; filename="{name}"\r\nContent-Type: {kind}\r\n\r\n'.encode()
    parts += data + f"\r\n--{boundary}--\r\n".encode()
    return r.ok("POST", "/api/assets", user["token"], raw=parts, headers={"Content-Type": f"multipart/form-data; boundary={boundary}"})["id"]


def scenario(server):
    r = Recorder(server)
    me, ben = r.user("me"), r.user("ben")
    photo = r.photo(me, 71)
    video = upload(r, me, "clip.mp4", VIDEO.read_bytes(), "video/mp4")
    time.sleep(10)  # metadata: dimensions and duration

    r.record("server-version", me, "GET", "/server/version", expect=200)
    r.record("server-features", me, "GET", "/server/features", expect=200)
    r.record("photo", me, "GET", f"/assets/{photo}", expect=200)
    r.record("edits-none", me, "GET", f"/assets/{photo}/edits")

    # The order the app sends: crop first (the server insists), then the mirror, then the turn.
    edits = [
        {"action": "crop", "parameters": {"x": 1, "y": 2, "width": 5, "height": 4}},
        {"action": "mirror", "parameters": {"axis": "horizontal"}},
        {"action": "rotate", "parameters": {"angle": 90}},
    ]
    r.record("edits-save", me, "PUT", f"/assets/{photo}/edits", {"edits": edits})
    time.sleep(3)  # the edit job
    r.record("edits-saved", me, "GET", f"/assets/{photo}/edits")
    r.record("photo-edited", me, "GET", f"/assets/{photo}")
    # A quick turn from a selection: what was there, turned a quarter more.
    r.record("edits-turned", me, "PUT", f"/assets/{photo}/edits", {"edits": edits[:2] + [{"action": "rotate", "parameters": {"angle": 180}}]})
    r.record("edits-crop-too-large", me, "PUT", f"/assets/{photo}/edits", {"edits": [{"action": "crop", "parameters": {"x": 4, "y": 0, "width": 8, "height": 8}}]})
    r.record("edits-crop-not-first", me, "PUT", f"/assets/{photo}/edits", {"edits": list(reversed(edits))})
    r.record("edits-angle-not-square", me, "PUT", f"/assets/{photo}/edits", {"edits": [{"action": "rotate", "parameters": {"angle": 45}}]})
    r.record("edits-unknown-action", me, "PUT", f"/assets/{photo}/edits", {"edits": [{"action": "adjust", "parameters": {"exposure": 10}}]})
    r.record("edits-of-a-stranger", ben, "PUT", f"/assets/{photo}/edits", {"edits": edits[2:]})
    r.record("edits-of-a-video", me, "PUT", f"/assets/{video}/edits", {"edits": edits[2:]})
    r.record("edits-remove", me, "DELETE", f"/assets/{photo}/edits")
    time.sleep(2)
    r.record("edits-removed", me, "GET", f"/assets/{photo}/edits")

    # Colours, Gallery's: a side table, never an action of asset_edit.
    r.record("adjust-none", me, "GET", f"/assets/{photo}/adjust")
    r.record("adjust-save", me, "PUT", f"/assets/{photo}/adjust", {"exposure": 20, "contrast": -10, "saturation": 35.5, "invert": False})
    time.sleep(2)
    r.record("adjust-saved", me, "GET", f"/assets/{photo}/adjust")
    r.record("adjust-out-of-range", me, "PUT", f"/assets/{photo}/adjust", {"exposure": 101, "contrast": 0, "saturation": 0, "invert": False})
    r.record("adjust-of-a-video", me, "PUT", f"/assets/{video}/adjust", {"exposure": 10, "contrast": 0, "saturation": 0, "invert": False})
    r.record("adjust-of-a-stranger", ben, "PUT", f"/assets/{photo}/adjust", {"exposure": 10, "contrast": 0, "saturation": 0, "invert": True})
    r.record("adjust-neutral", me, "PUT", f"/assets/{photo}/adjust", {"exposure": 0, "contrast": 0, "saturation": 0, "invert": False})
    r.record("adjust-after-neutral", me, "GET", f"/assets/{photo}/adjust")
    r.record("adjust-remove", me, "DELETE", f"/assets/{photo}/adjust")

    # Trims, Gallery's: a side table too.
    r.record("video", me, "GET", f"/assets/{video}", expect=200)
    r.record("trim-none", me, "GET", f"/assets/{video}/trim")
    r.record("trim-save", me, "PUT", f"/assets/{video}/trim", {"startTime": 0.5, "endTime": 2.25})
    r.record("trim-saved", me, "GET", f"/assets/{video}/trim")
    r.record("trim-backwards", me, "PUT", f"/assets/{video}/trim", {"startTime": 2, "endTime": 1})
    r.record("trim-of-a-photo", me, "PUT", f"/assets/{photo}/trim", {"startTime": 0, "endTime": 1})
    r.record("trim-of-a-stranger", ben, "PUT", f"/assets/{video}/trim", {"startTime": 0, "endTime": 1})
    r.record("trim-remove", me, "DELETE", f"/assets/{video}/trim")
    r.record("trim-after-remove", me, "GET", f"/assets/{video}/trim")

    r.record("no-token", {"token": None}, "GET", f"/assets/{photo}/edits", expect=401)

    r.write({"me": me["id"], "ben": ben["id"], "photo": photo, "video": video})


if __name__ == "__main__":
    for name in sys.argv[1:] or PORTS:
        scenario(name)
