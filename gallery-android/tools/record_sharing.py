#!/usr/bin/env python3
"""
Records what the servers of tools/testserver.sh answer to the requests of shared links, partners and activity, for the contract tests
of core:rest and core:sync: contracts/sharing/<server>/NNN-name.json, in the form of record_collections.py.

  GNA_SET=s26 GNA_PORT_OFFSET=2600 tools/record_sharing.py [gallery old immich]
"""
import sys
import time
import uuid

import record_collections
from record_collections import PORTS, Recorder

record_collections.ROOT = record_collections.ROOT.parent / "sharing"


def scenario(server):
    r = Recorder(server)
    me, ben, eve = r.user("me"), r.user("ben"), r.user("eve")
    a, b = r.photo(me, 31), r.photo(me, 32)
    bens, secret = r.photo(ben, 41), r.photo(ben, 42)
    time.sleep(8)  # thumbnails
    stranger, slug, other = str(uuid.uuid4()), str(uuid.uuid4()), str(uuid.uuid4())
    album = r.ok("POST", "/api/albums", me["token"], {"albumName": "Alps", "assetIds": [a], "albumUsers": [{"userId": ben["id"], "role": "viewer"}]})["id"]
    bens_album = r.ok("POST", "/api/albums", ben["token"], {"albumName": "Ben's", "assetIds": [bens], "albumUsers": [{"userId": me["id"], "role": "editor"}]})["id"]
    space = r.send("POST", "/api/shared-spaces", me["token"], {"name": "Family"})
    if space[0] < 300:
        space = record_collections.json.loads(space[1])["id"]
        r.ok("POST", f"/api/shared-spaces/{space}/members", me["token"], {"userId": ben["id"], "role": "editor"})
        r.send("POST", f"/api/shared-spaces/{space}/assets", me["token"], {"assetIds": [a]})
        r.send("POST", f"/api/shared-spaces/{space}/assets", ben["token"], {"assetIds": [bens]})
        r.send("PUT", f"/api/shared-spaces/{space}/albums/{album}", me["token"])
    else:
        space = stranger

    # Shared links
    plain = {"allowUpload": False, "allowDownload": True, "showMetadata": True}
    r.record("links-none", me, "GET", "/shared-links", expect=200)
    link = r.record("link-create", me, "POST", "/shared-links", {
        "type": "INDIVIDUAL", "assetIds": [a, b], "description": "Summer", "password": "secret", "slug": slug, "expiresAt": "2031-02-03T04:05:06Z",
    } | plain, expect=201)["id"]
    of_album = r.record("link-create-album", me, "POST", "/shared-links", {"type": "ALBUM", "albumId": album, "allowUpload": True, "allowDownload": True, "showMetadata": True}, expect=201)["id"]
    r.record("link-create-private", me, "POST", "/shared-links", {"type": "INDIVIDUAL", "assetIds": [b], "allowUpload": False, "allowDownload": False, "showMetadata": False}, expect=201)
    r.record("link-create-not-mine", me, "POST", "/shared-links", {"type": "INDIVIDUAL", "assetIds": [secret]} | plain, expect=400)
    r.record("link-create-slug-taken", me, "POST", "/shared-links", {"type": "INDIVIDUAL", "assetIds": [a], "slug": slug} | plain)
    r.record("link-create-space", me, "POST", "/shared-links", {"type": "INDIVIDUAL", "assetIds": [a, bens], "spaceId": space} | plain)
    r.record("link-create-space-album", me, "POST", "/shared-links", {"type": "ALBUM", "albumId": album, "spaceId": space} | plain)
    r.record("link-create-album-as-editor", me, "POST", "/shared-links", {"type": "ALBUM", "albumId": bens_album} | plain)
    r.record("links", me, "GET", "/shared-links", expect=200)
    r.record("link-edit", me, "PATCH", f"/shared-links/{link}", {
        "description": "Autumn", "password": "other", "slug": other, "expiresAt": "2031-03-03T04:05:06Z", "allowUpload": True, "allowDownload": False, "showMetadata": False,
    }, expect=200)
    r.record("link-edit-clear", me, "PATCH", f"/shared-links/{link}", {"description": None, "password": None, "slug": None, "expiresAt": None}, expect=200)
    r.record("link-edit-one", me, "PATCH", f"/shared-links/{link}", {"slug": None, "allowDownload": True, "showMetadata": True}, expect=200)
    r.record("link-edit-unknown", me, "PATCH", f"/shared-links/{stranger}", {"description": "No", "slug": None})
    r.record("links-edited", me, "GET", "/shared-links", expect=200)
    r.record("link-delete", me, "DELETE", f"/shared-links/{of_album}")
    r.record("link-delete-again", me, "DELETE", f"/shared-links/{of_album}")

    # Partners
    r.record("partner-add", me, "POST", "/partners", {"sharedWithId": ben["id"]})
    r.record("partner-add-again", me, "POST", "/partners", {"sharedWithId": ben["id"]})
    r.record("partner-add-unknown", me, "POST", "/partners", {"sharedWithId": stranger})
    r.ok("POST", "/api/partners", eve["token"], {"sharedWithId": me["id"]})
    r.record("partner-show", me, "PUT", f"/partners/{eve['id']}", {"inTimeline": True})
    r.record("partner-hide", me, "PUT", f"/partners/{eve['id']}", {"inTimeline": False})
    r.record("partner-show-not-mine", me, "PUT", f"/partners/{ben['id']}", {"inTimeline": True})
    r.record("partner-remove", me, "DELETE", f"/partners/{ben['id']}")
    r.record("partner-remove-again", me, "DELETE", f"/partners/{ben['id']}")

    # Activity
    def of(album, asset=None):
        return {"albumId": album} | ({"assetId": asset} if asset else {})

    r.record("activities-none", me, "GET", "/activities", query=of(album), expect=200)
    comment = r.record("comment", me, "POST", "/activities", of(album) | {"type": "comment", "comment": "Lovely"}, expect=201)["id"]
    r.record("comment-asset", me, "POST", "/activities", of(album, a) | {"type": "comment", "comment": "This one"}, expect=201)
    like = r.record("like-asset", me, "POST", "/activities", of(album, a) | {"type": "like"}, expect=201)["id"]
    r.record("like-asset-again", me, "POST", "/activities", of(album, a) | {"type": "like"}, expect=200)
    r.record("like", me, "POST", "/activities", of(album) | {"type": "like"}, expect=201)
    theirs = r.ok("POST", "/api/activities", ben["token"], of(album) | {"type": "comment", "comment": "Hello"})["id"]
    ben_on_his = r.ok("POST", "/api/activities", ben["token"], of(bens_album) | {"type": "comment", "comment": "Mine"})["id"]
    r.record("activities", me, "GET", "/activities", query=of(album), expect=200)
    r.record("activities-asset", me, "GET", "/activities", query=of(album, a), expect=200)
    r.record("unlike", me, "DELETE", f"/activities/{like}", expect=204)
    r.record("comment-delete", me, "DELETE", f"/activities/{comment}", expect=204)
    r.record("comment-delete-again", me, "DELETE", f"/activities/{comment}")
    r.record("comment-delete-as-owner", me, "DELETE", f"/activities/{theirs}", expect=204)
    r.record("comment-delete-not-mine", me, "DELETE", f"/activities/{ben_on_his}")
    r.record("activities-of-a-stranger", me, "GET", "/activities", query=of(stranger))
    r.ok("PATCH", f"/api/albums/{album}", me["token"], {"isActivityEnabled": False})
    r.record("comment-disabled", me, "POST", "/activities", of(album) | {"type": "comment", "comment": "No"})
    r.record("like-disabled", me, "POST", "/activities", of(album, a) | {"type": "like"})

    r.write({
        "me": me["id"], "ben": ben["id"], "eve": eve["id"], "a": a, "b": b, "bens": bens, "secret": secret, "stranger": stranger, "album": album, "bensAlbum": bens_album, "space": space,
        "link": link, "ofAlbum": of_album, "slug": slug, "other": other, "comment": comment, "like": like, "theirs": theirs, "onHis": ben_on_his,
    })


if __name__ == "__main__":
    for name in sys.argv[1:] or PORTS:
        scenario(name)
