#!/usr/bin/env python3
"""
Records what the servers of tools/testserver.sh answer to the requests of the folders view, for the contract tests of core:rest:
contracts/folders/<server>/NNN-name.json, in the form of record_collections.py.

  GNA_SET=s36 GNA_PORT_OFFSET=3600 tools/record_folders.py [gallery old immich]
"""
import sys
import time

import record_collections
from record_collections import PORTS, Recorder

record_collections.ROOT = record_collections.ROOT.parent / "folders"


def folder_of(path):
    return path.rsplit("/", 1)[0]


def scenario(server):
    r = Recorder(server)
    me, ben = r.user("me"), r.user("ben")
    mine = [r.photo(me, seed) for seed in (61, 62)]
    bens = r.photo(ben, 63)
    time.sleep(8)  # metadata

    r.record("nothing-yet", ben, "GET", "/view/folder/unique-paths", expect=200)
    paths = r.record("paths", me, "GET", "/view/folder/unique-paths", expect=200)
    first = r.ok("GET", f"/api/assets/{mine[0]}", me["token"])["originalPath"]
    folder = folder_of(first)
    # The server takes the folder with and without its leading slash; the app sends it without, as the Flutter app does.
    r.record("photos", me, "GET", "/view/folder", query={"path": folder.lstrip("/")}, expect=200)
    r.record("photos-slashed", me, "GET", "/view/folder", query={"path": folder}, expect=200)
    r.record("photos-of-a-parent", me, "GET", "/view/folder", query={"path": folder_of(folder).lstrip("/")}, expect=200)
    r.record("photos-of-the-root", me, "GET", "/view/folder", query={"path": "/"}, expect=200)
    r.record("photos-of-nothing", me, "GET", "/view/folder", query={"path": "no/such/folder"}, expect=200)
    r.record("photos-of-a-stranger", me, "GET", "/view/folder", query={"path": folder_of(r.ok("GET", f"/api/assets/{bens}", ben["token"])["originalPath"]).lstrip("/")}, expect=200)

    # What is in the trash or archived is in no folder.
    r.ok("PUT", "/api/assets", me["token"], {"ids": [mine[1]], "visibility": "archive"})
    r.record("paths-archived", me, "GET", "/view/folder/unique-paths", expect=200)
    r.ok("DELETE", "/api/assets", me["token"], {"ids": [mine[0]]})
    r.record("paths-trashed", me, "GET", "/view/folder/unique-paths", expect=200)

    # A space brings its photos into the folders of its members, on Gallery.
    status, _ = r.send("POST", "/api/shared-spaces", ben["token"], {"name": "Family"})
    if status < 300:
        space = r.ok("GET", "/api/shared-spaces", ben["token"])[0]["id"]
        r.ok("POST", f"/api/shared-spaces/{space}/members", ben["token"], {"userId": me["id"], "role": "viewer"})
        r.ok("POST", f"/api/shared-spaces/{space}/assets", ben["token"], {"assetIds": [bens]})
    r.record("paths-with-a-space", me, "GET", "/view/folder/unique-paths", expect=200)

    r.record("no-token", {"token": None}, "GET", "/view/folder/unique-paths", expect=401)

    r.write({"me": me["id"], "ben": ben["id"], "mine": mine, "bens": bens, "paths": paths, "folder": folder.lstrip("/")})


if __name__ == "__main__":
    for name in sys.argv[1:] or PORTS:
        scenario(name)
