#!/usr/bin/env python3
"""
Records what the servers of tools/testserver.sh answer to the requests of albums and spaces, for the contract tests of core:sync and
core:rest: contracts/collections/<server>/NNN-name.json, in the form of mobile/test/fixtures/search_contract.

  GNA_PORT_OFFSET=1700 tools/record_collections.py [gallery old immich]

Each run makes users of its own. Ids become the same ones every time, and times stay as they were answered.
"""
import json
import os
import pathlib
import re
import struct
import sys
import time
import urllib.error
import urllib.request
import uuid
import zlib

PORTS = {"gallery": 24811, "old": 24812, "immich": 24813}
ROOT = pathlib.Path(__file__).resolve().parent.parent / "contracts" / "collections"
UUID = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")


def png(seed: int) -> bytes:
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

    rows = b"".join(b"\0" + bytes((seed * (x + 3) * (y + 5)) % 256 for x in range(8 * 3)) for y in range(8))
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 8, 8, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b"")


class Recorder:
    def __init__(self, server):
        self.server = server
        self.base = f"http://127.0.0.1:{PORTS[server] + int(os.environ.get('GNA_PORT_OFFSET', 0))}"
        self.recorded = []
        # Tokens stay here, apart from the users, so nothing that is written out can carry one.
        self._tokens = {}
        self.admin = self.login("alice@test.local")

    def send(self, method, path, user, body=None, headers=None, raw=None):
        token = self.token(user)
        data = raw if raw is not None else (json.dumps(body).encode() if body is not None else (b"" if method in ("POST", "PUT", "PATCH") else None))
        request = urllib.request.Request(self.base + path, data=data, method=method)
        if body is not None:
            request.add_header("Content-Type", "application/json")
        request.add_header("x-gallery-app", "android")
        request.add_header("User-Agent", "noodle-gallery/5.12.0")
        if token:
            request.add_header("Authorization", f"Bearer {token}")
        for name, value in (headers or {}).items():
            request.add_header(name, value)
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                return response.status, response.read().decode()
        except urllib.error.HTTPError as error:
            return error.code, error.read().decode()

    def token(self, user):
        """The token of a user made here; none for anyone else, such as a request that is meant to go without one."""
        return self._tokens.get((user or {}).get("id"))

    def ok(self, method, path, user, body=None, **more):
        status, text = self.send(method, path, user, body, **more)
        assert status < 300, (method, path, status, text)
        return json.loads(text) if text else None

    def login(self, email):
        answer = self.ok("POST", "/api/auth/login", None, {"email": email, "password": "password"})
        self._tokens[answer["userId"]] = answer["accessToken"]
        return {"id": answer["userId"]}

    def user(self, name):
        email = f"{name}-{uuid.uuid4().hex[:10]}@test.local"
        self.ok("POST", "/api/admin/users", self.admin, {"email": email, "password": "password", "name": name.capitalize(), "shouldChangePassword": False})
        return self.login(email) | {"email": email}

    def photo(self, user, seed):
        boundary = "boundary" + uuid.uuid4().hex
        at = "2024-03-01T10:00:00.000Z"
        parts = b""
        for name, value in {"deviceAssetId": f"p{seed}", "deviceId": "recorder", "fileCreatedAt": at, "fileModifiedAt": at}.items():
            parts += f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode()
        parts += f'--{boundary}\r\nContent-Disposition: form-data; name="assetData"; filename="p{seed}.png"\r\nContent-Type: image/png\r\n\r\n'.encode()
        parts += png(seed) + f"\r\n--{boundary}--\r\n".encode()
        return self.ok("POST", "/api/assets", user, raw=parts, headers={"Content-Type": f"multipart/form-data; boundary={boundary}"})["id"]

    def record(self, name, user, method, path, body=None, query=None, expect=None):
        full = "/api" + path
        url = full + ("?" + "&".join(f"{k}={str(v).lower() if isinstance(v, bool) else v}" for k, v in query.items()) if query else "")
        status, text = self.send(method, url, user, body)
        if expect is not None:
            assert status == expect, (self.server, name, status, text)
        answer = None
        if text:
            try:
                answer = json.loads(text)
            except ValueError:
                answer = text
        request = {"method": method, "path": full}
        if query:
            request["query"] = {k: (v if isinstance(v, bool) else str(v)) for k, v in query.items()}
        if body is not None:
            request["body"] = body
        response = {"status": status}
        if text:
            response["body"] = answer
        self.recorded.append((name, {"request": request, "response": response}))
        return answer if status < 300 else None

    def write(self, world):
        folder = ROOT / self.server
        folder.mkdir(parents=True, exist_ok=True)
        for old in folder.glob("*.json"):
            old.unlink()
        ids = {}

        def stable(text):
            for found in UUID.findall(text):
                ids.setdefault(found, str(uuid.UUID(int=(len(ids) + 1) | (4 << 76) | (8 << 60))))
            return UUID.sub(lambda m: ids[m.group()], text)

        def clean(value):
            text = stable(json.dumps(value, ensure_ascii=False, indent=2))
            text = re.sub(r"-[0-9a-f]{10}@test\.local", "@test.local", text)
            return re.sub(r'"correlationId": "[^"]*"', '"correlationId": "recorded"', text) + "\n"

        files = {"world.json": clean(world)}
        for number, (name, fixture) in enumerate(self.recorded):
            files[f"{number + 1:03d}-{name}.json"] = clean(fixture)
        for file, text in files.items():
            assert not any(token in text for token in self._tokens.values()), f"{file} would hold a token"
            (folder / file).write_text(text)
        print(self.server, len(self.recorded))


def scenario(server):
    r = Recorder(server)
    me, ben, eve = r.user("me"), r.user("ben"), r.user("eve")
    photos = [r.photo(me, seed) for seed in (11, 12, 13)]
    bens = r.photo(ben, 21)
    time.sleep(8)  # thumbnails
    stranger = str(uuid.uuid4())
    a, b, c = photos

    # Albums
    album = r.record("album-create", me, "POST", "/albums", {"albumName": "Alps", "assetIds": [a]}, expect=201)["id"]
    described = r.record("album-create-described", me, "POST", "/albums", {"albumName": "Empty", "description": "of snow", "assetIds": []}, expect=201)["id"]
    r.record("album-name", me, "PATCH", f"/albums/{album}", {"albumName": "Alps 2024"}, expect=200)
    r.record("album-describe", me, "PATCH", f"/albums/{album}", {"description": "in winter"}, expect=200)
    r.record("album-describe-nothing", me, "PATCH", f"/albums/{album}", {"description": ""}, expect=200)
    r.record("album-date", me, "PATCH", f"/albums/{album}", {"createdAt": "2020-05-06T07:08:09Z"})
    r.record("album-order", me, "PATCH", f"/albums/{album}", {"order": "asc"}, expect=200)
    r.record("album-activity", me, "PATCH", f"/albums/{album}", {"isActivityEnabled": False}, expect=200)
    r.record("album-cover", me, "PATCH", f"/albums/{album}", {"albumThumbnailAssetId": a}, expect=200)
    r.record("album-cover-of-nothing", me, "PATCH", f"/albums/{album}", {"albumThumbnailAssetId": bens}, expect=400)
    r.record("album-add", me, "PUT", f"/albums/{album}/assets", {"ids": [a, b, bens, stranger]}, expect=200)
    r.record("album-users", me, "PUT", f"/albums/{album}/users", {"albumUsers": [{"userId": ben["id"]}, {"userId": eve["id"]}]}, expect=200)
    r.record("album-users-unknown", me, "PUT", f"/albums/{album}/users", {"albumUsers": [{"userId": stranger}]}, expect=400)
    r.record("album-user-removed", me, "DELETE", f"/albums/{album}/user/{eve['id']}", expect=204)
    r.record("album-user-removed-again", me, "DELETE", f"/albums/{album}/user/{eve['id']}", expect=400)
    r.record("album-leave-own", me, "DELETE", f"/albums/{album}/user/{me['id']}", expect=400)
    r.record("album-of-a-stranger", me, "PATCH", f"/albums/{stranger}", {"albumName": "No"})
    r.record("album-delete-stranger", me, "DELETE", f"/albums/{stranger}")
    r.record("album-remove", me, "DELETE", f"/albums/{album}/assets", {"ids": [b, stranger]}, expect=200)
    bens_album = r.ok("POST", "/api/albums", ben, {"albumName": "Ben's", "albumUsers": [{"userId": me["id"], "role": "viewer"}]})["id"]
    r.record("album-add-as-viewer", me, "PUT", f"/albums/{bens_album}/assets", {"ids": [a]})
    r.record("album-edit-as-viewer", me, "PATCH", f"/albums/{bens_album}", {"albumName": "Mine"})
    r.record("album-leave", me, "DELETE", f"/albums/{bens_album}/user/{me['id']}", expect=204)
    r.record("users", me, "GET", "/users", expect=200)

    # Spaces
    space = r.record("space-create", me, "POST", "/shared-spaces", {"name": "Family"})
    space = space["id"] if space else stranger
    gone = r.record("space-create-described", me, "POST", "/shared-spaces", {"name": "Short", "description": "lived"})
    gone = gone["id"] if gone else stranger
    r.record("space-name", me, "PATCH", f"/shared-spaces/{space}", {"name": "The family"})
    r.record("space-describe", me, "PATCH", f"/shared-spaces/{space}", {"description": ""})
    r.record("space-color", me, "PATCH", f"/shared-spaces/{space}", {"color": "green"})
    r.record("space-color-unknown", me, "PATCH", f"/shared-spaces/{space}", {"color": "octarine"})
    r.record("space-permission", me, "PATCH", f"/shared-spaces/{space}", {"editorsCanAddMembers": True})
    r.record("space-permission-default", me, "PATCH", f"/shared-spaces/{space}", {"editorsCanChangeRoles": None})
    r.record("space-view", me, "PATCH", f"/shared-spaces/{space}/view")
    r.record("space-timeline", me, "PATCH", f"/shared-spaces/{space}/members/me/timeline", {"showInTimeline": False})
    r.record("member-add", me, "POST", f"/shared-spaces/{space}/members", {"userId": ben["id"], "role": "viewer"})
    r.record("member-add-again", me, "POST", f"/shared-spaces/{space}/members", {"userId": ben["id"], "role": "viewer"})
    r.record("member-role", me, "PATCH", f"/shared-spaces/{space}/members/{ben['id']}", {"role": "editor"})
    r.record("member-own-role", me, "PATCH", f"/shared-spaces/{space}/members/{me['id']}", {"role": "viewer"})
    r.record("space-add", me, "POST", f"/shared-spaces/{space}/assets", {"assetIds": [a, b]})
    r.record("space-add-not-mine", me, "POST", f"/shared-spaces/{space}/assets", {"assetIds": [c, bens]})
    r.record("link", me, "PUT", f"/shared-spaces/{space}/albums/{album}")
    r.record("link-not-mine", me, "PUT", f"/shared-spaces/{space}/albums/{bens_album}")
    folder = r.record("folder", me, "POST", f"/shared-spaces/{space}/album-folders", {"name": "Trips"})
    folder = folder["id"] if folder else stranger
    nested = r.record("folder-nested", me, "POST", f"/shared-spaces/{space}/album-folders", {"name": "2024", "parentId": folder})
    nested = nested["id"] if nested else stranger
    r.record("folder-name-taken", me, "POST", f"/shared-spaces/{space}/album-folders", {"name": "Trips"})
    deep = nested
    for level in range(3, 11):
        made = r.send("POST", f"/api/shared-spaces/{space}/album-folders", me, {"name": f"level {level}", "parentId": deep})
        deep = json.loads(made[1])["id"] if made[0] < 300 else deep
    r.record("folder-too-deep", me, "POST", f"/shared-spaces/{space}/album-folders", {"name": "eleven", "parentId": deep})
    r.record("folder-rename", me, "PATCH", f"/shared-spaces/{space}/album-folders/{nested}", {"name": "2025"})
    r.record("folder-into-itself", me, "PATCH", f"/shared-spaces/{space}/album-folders/{folder}", {"parentId": nested})
    r.record("folder-to-the-top", me, "PATCH", f"/shared-spaces/{space}/album-folders/{nested}", {"parentId": None})
    r.record("album-into-folder", me, "PUT", f"/shared-spaces/{space}/albums/{album}/folder", {"folderId": folder})
    r.record("album-to-the-top", me, "PUT", f"/shared-spaces/{space}/albums/{album}/folder", {"folderId": None})
    r.record("link-into-folder", me, "PUT", f"/shared-spaces/{space}/albums/{described}", query={"folderId": folder})
    r.record("album-hidden-in-space", me, "PATCH", f"/shared-spaces/{space}/albums/{album}", {"showInTimeline": False})
    r.record("album-shown-in-space", me, "PATCH", f"/shared-spaces/{space}/albums/{album}", {"showInTimeline": True})
    r.record("hide-preview", me, "GET", f"/shared-spaces/{space}/timeline-hide-preview")
    r.record("hide-preview-album", me, "GET", f"/shared-spaces/{space}/albums/{album}/timeline-hide-preview")
    r.record("album-hidden-for-me", me, "PATCH", f"/shared-spaces/{space}/albums/{album}/me/timeline", {"showInTimeline": False})
    r.record("album-hidden-for-me-no-more", me, "PATCH", f"/shared-spaces/{space}/albums/{album}/me/timeline", {"showInTimeline": True})
    r.record("album-links", me, "GET", f"/albums/{album}")
    r.record("space-remove", me, "DELETE", f"/shared-spaces/{space}/assets", {"assetIds": [a, b]})
    r.record("space-remove-kept", me, "DELETE", f"/shared-spaces/{space}/assets", {"assetIds": [a]})
    r.record("space-remove-kept-by", me, "POST", f"/shared-spaces/{space}/assets/linked-albums", {"assetIds": [a]})
    r.send("POST", f"/api/shared-spaces/{space}/assets", ben, {"assetIds": [bens]})
    r.record("spaces", me, "GET", "/shared-spaces")
    r.record("space", me, "GET", f"/shared-spaces/{space}")
    r.record("members", me, "GET", f"/shared-spaces/{space}/members")
    r.record("activity", me, "GET", f"/shared-spaces/{space}/activities", query={"limit": 50, "offset": 0})
    r.record("people", me, "GET", f"/shared-spaces/{space}/people", query={"limit": 100, "offset": 0, "withHidden": False})
    r.record("people-pets", me, "GET", f"/shared-spaces/{space}/people", query={"limit": 100, "offset": 0, "withHidden": False, "type": "pet"})
    r.record("folder-delete", me, "DELETE", f"/shared-spaces/{space}/album-folders/{folder}")
    r.record("unlink", me, "DELETE", f"/shared-spaces/{space}/albums/{album}")
    r.record("unlink-again", me, "DELETE", f"/shared-spaces/{space}/albums/{album}")
    r.record("member-remove", me, "DELETE", f"/shared-spaces/{space}/members/{ben['id']}")
    r.record("leave-own", me, "DELETE", f"/shared-spaces/{space}/members/{me['id']}")
    bens_space = r.send("POST", "/api/shared-spaces", ben, {"name": "Ben's"})
    bens_space = json.loads(bens_space[1])["id"] if bens_space[0] < 300 else stranger
    r.record("space-of-a-stranger", me, "GET", f"/shared-spaces/{bens_space}")
    r.send("POST", f"/api/shared-spaces/{bens_space}/members", ben, {"userId": me["id"], "role": "viewer"})
    r.record("space-add-as-viewer", me, "POST", f"/shared-spaces/{bens_space}/assets", {"assetIds": [a]})
    r.record("member-add-as-viewer", me, "POST", f"/shared-spaces/{bens_space}/members", {"userId": eve["id"], "role": "viewer"})
    r.record("leave", me, "DELETE", f"/shared-spaces/{bens_space}/members/{me['id']}")
    r.record("space-delete", me, "DELETE", f"/shared-spaces/{gone}")
    r.record("album-delete", me, "DELETE", f"/albums/{described}", expect=204)
    r.write({
        "me": me["id"], "ben": ben["id"], "eve": eve["id"], "a": a, "b": b, "c": c, "bens": bens, "stranger": stranger, "album": album, "described": described,
        "bensAlbum": bens_album, "space": space, "gone": gone, "folder": folder, "nested": nested, "deep": deep, "bensSpace": bens_space,
    })


if __name__ == "__main__":
    for name in sys.argv[1:] or PORTS:
        scenario(name)
