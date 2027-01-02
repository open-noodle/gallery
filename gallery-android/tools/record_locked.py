#!/usr/bin/env python3
"""
Records what the servers of tools/testserver.sh answer to the requests of the locked folder, for the contract tests of core:rest and
core:sync: contracts/locked/<server>/NNN-name.json, in the form of record_collections.py.

  GNA_SET=s30 GNA_PORT_OFFSET=3000 tools/record_locked.py [gallery old immich]
"""
import sys
import time
import uuid

import record_collections
from record_collections import PORTS, Recorder

record_collections.ROOT = record_collections.ROOT.parent / "locked"

PIN, OTHER, WRONG = "123456", "654321", "000000"


def scenario(server):
    r = Recorder(server)
    me = r.user("me")
    a, b = r.photo(me, 51), r.photo(me, 52)
    time.sleep(8)  # thumbnails
    stranger = str(uuid.uuid4())
    pin, unlock, lock, status = "/auth/pin-code", "/auth/session/unlock", "/auth/session/lock", "/auth/status"

    # The PIN
    r.record("status-no-pin", me, "GET", status, expect=200)
    r.record("unlock-no-pin", me, "POST", unlock, {"pinCode": PIN}, expect=400)
    r.record("change-no-pin", me, "PUT", pin, {"pinCode": PIN, "newPinCode": OTHER}, expect=400)
    r.record("reset-no-pin", me, "DELETE", pin, {"password": "password"}, expect=400)
    r.record("setup-short", me, "POST", pin, {"pinCode": "1234"}, expect=400)
    r.record("setup", me, "POST", pin, {"pinCode": PIN})
    r.record("setup-again", me, "POST", pin, {"pinCode": OTHER}, expect=400)
    r.record("status-pin", me, "GET", status, expect=200)

    # Locked photos without the PIN
    r.record("lock-photo", me, "PATCH", "/assets", {"ids": [a, b], "visibility": "locked"})
    r.record("closed-asset", me, "GET", f"/assets/{a}")
    r.record("closed-thumbnail", me, "GET", f"/assets/{a}/thumbnail", query={"size": "thumbnail", "edited": True})
    r.record("closed-original", me, "GET", f"/assets/{a}/original", query={"edited": True})
    r.record("closed-timeline", me, "GET", "/timeline/buckets", query={"visibility": "locked"})
    r.record("closed-unlock-photo", me, "PATCH", "/assets", {"ids": [a], "visibility": "timeline"})
    r.record("closed-delete", me, "DELETE", "/assets", {"ids": [a], "force": True})
    r.record("closed-search", me, "POST", "/search/metadata", {"size": 10})

    # Wrong, as often as one likes
    for number in range(12):
        r.record("unlock-wrong" if number == 11 else f"unlock-wrong-{number}", me, "POST", unlock, {"pinCode": WRONG})
    r.recorded = [entry for entry in r.recorded if not entry[0].startswith("unlock-wrong-")]
    r.record("unlock-short", me, "POST", unlock, {"pinCode": "12"})
    r.record("unlock-nothing", me, "POST", unlock, {})

    # And with it
    r.record("unlock", me, "POST", unlock, {"pinCode": PIN})
    r.record("status-open", me, "GET", status, expect=200)
    r.record("open-asset", me, "GET", f"/assets/{a}")
    r.record("open-timeline", me, "GET", "/timeline/buckets", query={"visibility": "locked"})
    r.record("open-search", me, "POST", "/search/metadata", {"size": 10})
    r.record("open-unlock-photo", me, "PATCH", "/assets", {"ids": [b], "visibility": "timeline"})
    r.record("open-delete", me, "DELETE", "/assets", {"ids": [a], "force": True})
    r.record("change-wrong", me, "PUT", pin, {"pinCode": WRONG, "newPinCode": OTHER})
    r.record("change", me, "PUT", pin, {"pinCode": PIN, "newPinCode": OTHER})
    r.record("status-changed", me, "GET", status, expect=200)
    r.record("lock", me, "POST", lock)
    r.record("status-locked", me, "GET", status, expect=200)
    r.record("lock-again", me, "POST", lock)
    r.record("unlock-old-pin", me, "POST", unlock, {"pinCode": PIN})
    r.record("unlock-new-pin", me, "POST", unlock, {"pinCode": OTHER})

    # Forgotten
    r.record("reset-wrong", me, "DELETE", pin, {"password": "wrong"})
    r.record("reset", me, "DELETE", pin, {"password": "password"})
    r.record("status-reset", me, "GET", status, expect=200)

    r.write({"me": me["id"], "a": a, "b": b, "stranger": stranger})


if __name__ == "__main__":
    for name in sys.argv[1:] or PORTS:
        scenario(name)
