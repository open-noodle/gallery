#!/usr/bin/env python3
"""The offline day of spec 4.12 on an emulator of one's own, by the debug app, against tools/testserver.sh (GNA_SET, GNA_PORT_OFFSET):

    ./gradlew :app:assembleDebug && tools/offline-day.py emulator-5720

No server; 50 photos and videos, a burst, edits, a screenshot, deletions, another time zone; the app killed, the phone rebooted; then the
server is back. Every file that is left is there once and whole, what was deleted was never sent, nothing was sent twice, and
Verify misses nothing.
"""

import argparse
import os
import random
import sys
import time
import uuid
from pathlib import Path

from device import ALBUM, FOLDER, Device, Factory, Failure, Server, sha1

ROOT = Path(__file__).resolve().parent.parent
PACKAGE = "de.opennoodle.gallery.preview.debug"
APK = ROOT / "app/build/outputs/apk/debug/app-debug.apk"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("serial")
    parser.add_argument("--seed", type=int, default=1)
    options = parser.parse_args()
    roll = random.Random(options.seed)
    port = 24811 + int(os.environ.get("GNA_PORT_OFFSET", "0"))
    d = Device(options.serial, PACKAGE)
    d.own()
    factory = Factory(ROOT / "build" / "device-files")
    jpg, mp4 = factory.base("jpg", "1600x1200"), factory.base("mp4", "640x480", 3)
    server = Server(f"http://127.0.0.1:{port}").login("alice@test.local", "password")
    email = f"offline-{uuid.uuid4()}@test.local"
    server.user(email, "password")
    server.login(email, "password")
    zone = d.sh("getprop persist.sys.timezone").strip()
    here = {}
    deleted = set()

    def take(name, contents=None):
        base = mp4 if name.endswith("mp4") else jpg
        path = factory.make(name, base)
        if contents is not None:
            path.write_bytes(path.read_bytes() + contents)
        d.place({name: path})
        here[name] = sha1(path.read_bytes())
        path.unlink()

    def online(is_online):
        d.sh("svc wifi enable; svc data enable" if is_online else "svc wifi disable; svc data disable")

    say = lambda text: print(text, flush=True)
    try:
        d.install(APK)
        d.grant()
        d.clean()
        take("before.jpg")
        d.open()
        time.sleep(6)
        d.control("signin", server=f"http://10.0.2.2:{port}", email=email, password="password")
        d.control("folder", name=ALBUM)
        d.control("set", on=True, delay=5)
        d.until("the first", lambda: len(server.assets()) == 1, 90)
        online(False)
        time.sleep(5)
        say("offline")
        # The morning: the app is open for some, hidden for others.
        for i in range(12):
            take(f"day_{i:02d}.{'mp4' if i % 6 == 5 else 'jpg'}")
        d.home()
        for i in range(12):
            take(f"BURST{i:03d}_COVER.jpg" if i == 0 else f"BURST{i:03d}.jpg")
        take("Screenshot_1.jpg")
        d.kill()
        for i in range(10):
            take(f"noon_{i:02d}.{'mp4' if i % 5 == 4 else 'jpg'}")
        say("killed; another time zone")
        d.sh("cmd alarm set-timezone Asia/Tokyo")
        for i in range(6):
            take(f"tokyo_{i}.jpg")
        # Edited: over itself, after the second has passed.
        time.sleep(2)
        for name in roll.sample([n for n in here if n.endswith("jpg") and n != "before.jpg"], 4):
            take(name, contents=b"edited")
        # Edited of what the server has already.
        old = here["before.jpg"]
        take("before.jpg", contents=b"edited later")
        for name in roll.sample([n for n in here if n != "before.jpg"], 5):
            d.sh(f"rm {FOLDER}/{name}")
            d.scan(f"{FOLDER}/{name}")
            deleted.add(here.pop(name))
        d.open()
        time.sleep(4)
        report = d.report()
        say(f"opened offline: {report['waiting']} wait, {report['reason']}")
        if report["reason"] not in ("Offline", "ServerUnreachable"):
            raise Failure(f"says {report['reason']}")
        d.home()
        say("reboot")
        # As the power menu does it: Android 11 forgets how the app was used in a reboot it is not told of.
        d.sh("svc power reboot")
        time.sleep(15)
        d.adb("wait-for-device", timeout=300)
        d.until("the boot", lambda: "1" in d.sh("getprop sys.boot_completed"), 300)
        time.sleep(20)
        online(False)
        for i in range(9):
            take(f"evening_{i}.{'mp4' if i == 8 else 'jpg'}")
        if len(server.assets()) != 1:
            raise Failure("something was sent while offline")
        say(f"online again, {len(here)} files on the phone, the app is not opened")
        online(True)
        took = d.until("all there", lambda: all(sha in server.assets() for sha in here.values()), 900, 5)
        say(f"all there {took:.0f} s later")
        time.sleep(20)
        there = server.assets()
        lost = [n for n, sha in here.items() if sha not in there]
        twice = [sha for sha, found in there.items() if len(found) > 1]
        expected = set(here.values()) | {old}
        extra = set(there) - expected
        if lost or twice or extra & deleted or extra:
            raise Failure(f"lost {lost}, twice {twice}, deleted and sent {extra & deleted}, unknown {extra - deleted}")
        stack = [a for found in there.values() for a in found if a.get("stack")]
        verify = d.control("verify")
        say(f"{len(here)} files, {len(there)} on the server (one of them before its edit), {len(stack)} in a stack; Verify {verify['verify']}")
        if verify["verify"] != f"{{BackedUp={len(here)}}}" or verify["waiting"] or verify["confirming"]:
            raise Failure(f"Verify: {verify['verify']}, {verify['waiting']} wait, {verify['confirming']} unconfirmed")
        d.open()
        time.sleep(5)
        if d.sh(f"pidof {PACKAGE}").strip() == "":
            raise Failure("it does not run")
        say("PASSED")
    except Failure as e:
        try:
            report = d.report()
            print({k: report.get(k) for k in ("reason", "stopped", "waiting", "link", "running", "scheduled", "failing")}, report["runs"][:4])
        except Failure:
            pass
        sys.exit(f"FAILED: {e}")
    finally:
        online(True)
        d.sh(f"cmd alarm set-timezone {zone or 'Europe/Berlin'}")


if __name__ == "__main__":
    main()
