#!/usr/bin/env python3
"""Background backup on an emulator of one's own, by the debug app, against tools/testserver.sh (GNA_SET, GNA_PORT_OFFSET):

    ./gradlew :app:assembleDebug && tools/device-background.py emulator-5720 [step …]

Changes the emulator's settings, reboots it and empties FOLDER: emulators only. `phone SERIAL` runs what is allowed on a real one,
which needs its server at an address it reaches (--server, or adb reverse).
"""

import argparse
import os
import pathlib
import sqlite3
import subprocess
import sys
import tempfile
import time
import uuid

from device import ADB, ALBUM, FOLDER, Device, Factory, Failure, Server

ROOT = pathlib.Path(__file__).resolve().parent.parent
PACKAGE = "de.opennoodle.gallery.preview.debug"
APK = ROOT / "app/build/outputs/apk/debug/app-debug.apk"


class Bench:
    def __init__(self, serial, port, address, package, apk):
        self.device = Device(serial, package)
        self.apk = apk
        self.port, self.address = port, address
        self.factory = Factory(ROOT / "build" / "device-files")
        self.base = self.factory.base("jpg", "1600x1200")
        self.number = 0
        self.made = {}
        self.results = []
        self.server = Server(f"http://127.0.0.1:{port}")

    def photos(self, count, base=None):
        base = base or self.base
        files = {}
        for _ in range(count):
            self.number += 1
            name = f"p{int(time.time())}_{self.number}.jpg"
            files[name] = self.factory.make(name, base)
            self.made[name] = self.factory.sha1(name, base)
        self.device.place(files)
        for path in files.values():
            path.unlink()
        return list(files)

    def uploaded(self, names):
        there = self.server.assets()
        return [n for n in names if self.made[n] in there]

    def wait(self, names, limit=120, what="uploaded"):
        return self.device.until(f"{len(names)} photos {what}", lambda: len(self.uploaded(names)) == len(names), limit)

    def setup(self):
        d = self.device
        self.server.login("alice@test.local", "password")
        email = f"device-{uuid.uuid4()}@test.local"
        self.server.user(email, "password")
        self.server.login(email, "password")
        d.install(self.apk)
        d.grant()
        d.clean()
        d.sh(f"mkdir -p {FOLDER}")
        self.photos(1)
        d.open()
        time.sleep(6)
        d.control("signin", server=self.address, email=email, password="password")
        d.control("folder", name=ALBUM)
        d.control("set", on=True, delay=5, charging=False, mobile=False)
        d.control("seen")
        self.wait(list(self.made))

    def hidden(self):
        """Home, and the process gone as when the system needs memory."""
        self.device.home()
        time.sleep(7)
        self.device.kill()
        time.sleep(1)

    def step(self, name, block):
        began = time.time()
        try:
            note = block(self) or ""
            result = "ok"
        except Failure as e:
            note, result = str(e), "FAILED"
            try:
                report = self.device.report()
                print({k: report[k] for k in ("reason", "stopped", "waiting", "link", "running", "scheduled", "interruption")}, report["runs"][:3], flush=True)
            except Failure as other:
                print(other, flush=True)
        self.results.append((name, result, note))
        print(f"{result:6} {name}: {note} ({time.time() - began:.0f} s)", flush=True)

    def runs(self, kind=None):
        return [r for r in self.device.report()["runs"] if kind is None or r["kind"] == kind]


# What may be done to any phone


def photo_closed(b):
    b.hidden()
    first = b.wait(b.photos(1))
    second = b.wait(b.photos(1))
    burst = b.wait(b.photos(4))
    return f"app closed: {first:.0f} s and {second:.0f} s with a delay of 5 s, four in a row {burst:.0f} s"


def left(b):
    d = b.device
    d.open()
    time.sleep(3)
    large = b.factory.base("jpg", "4000x3000")
    d.control("set", on=False)
    names = b.photos(25, large)
    d.control("set", on=True)
    d.until("some uploads", lambda: len(b.uploaded(names)) >= 3, 120, 0.5)
    at_leaving = len(b.uploaded(names))
    d.home()
    took = b.wait(names, 300)
    times = sorted(a["createdAt"] for found in b.server.assets().values() for a in found)
    gaps = [(_seconds(y) - _seconds(x)) for x, y in zip(times[-25:], times[-24:])]
    return f"left after {at_leaving} of 25, the rest in {took:.0f} s, longest gap {max(gaps):.1f} s"


def _seconds(text):
    import datetime

    return datetime.datetime.fromisoformat(text.replace("Z", "+00:00")).timestamp()


def memory(b):
    d = b.device
    d.open()
    time.sleep(3)
    large = b.factory.base("jpg", "4000x3000")
    names = b.photos(25, large)
    d.until("an upload", lambda: len(b.uploaded(names)) >= 1, 120, 0.5)
    d.home()
    most = 0
    for _ in range(200):
        out = d.sh(f"dumpsys meminfo {d.package} | grep -m1 'TOTAL PSS'")
        digits = [t for t in out.replace(",", "").split() if t.isdigit()]
        most = max(most, int(digits[0]) if digits else 0)
        if len(b.uploaded(names)) == len(names):
            break
        time.sleep(0.5)
    b.wait(names, 300)
    if most > 200_000:
        raise Failure(f"{most // 1000} MB while uploading hidden")
    return f"at most {most // 1000} MB (PSS) while uploading hidden"


def notification(b):
    d = b.device
    text = d.sh("dumpsys notification --noredact")
    return "progress shown" if d.package in text and "items left" in text else "none now"


# What changes the device: emulators only


def force_stop(b):
    d = b.device
    d.home()
    d.sh(f"am force-stop {d.package}")
    time.sleep(2)
    names = b.photos(2)
    time.sleep(25)
    if b.uploaded(names):
        raise Failure("uploaded although it was force-stopped")
    d.open()
    took = b.wait(names, 60)
    interruption = d.report()["interruption"]
    if not interruption or "ForceStop" not in interruption:
        raise Failure(f"interruption: {interruption}")
    d.control("seen")
    return f"nothing while stopped; {took:.0f} s after opening; {interruption}"


def hibernation(b):
    d = b.device
    if d.sdk < 31:
        return "not on Android 11"
    d.home()
    d.sh(f"cmd app_hibernation set-state {d.package} true")
    d.sh(f"cmd app_hibernation set-state --global {d.package} true")
    time.sleep(3)
    names = b.photos(1)
    time.sleep(20)
    early = len(b.uploaded(names))
    d.open()
    took = b.wait(names, 60)
    report = d.report()
    d.control("seen")
    return f"{early} while hibernating; {took:.0f} s after opening; {report['interruption']}"


def task_manager(b):
    d = b.device
    d.open()
    time.sleep(3)
    d.home()
    time.sleep(6)
    if d.sdk >= 33:
        d.sh(f"cmd activity stop-app {d.package}")
    else:
        return "no Task Manager before 13"
    time.sleep(2)
    took = b.wait(b.photos(1))
    if d.report()["interruption"]:
        raise Failure("taken for a force stop")
    return f"triggers survive: {took:.0f} s"


def update(b):
    d = b.device
    d.home()
    d.install(b.apk)
    time.sleep(3)
    took = b.wait(b.photos(1))
    if d.report()["interruption"]:
        raise Failure("an update taken for a force stop")
    return f"after an update, not opened: {took:.0f} s"


def reboot(b):
    d = b.device
    d.home()
    # Android writes down with a delay that a stopped app was opened again.
    time.sleep(20)
    # As the power menu does it: Android 11 forgets how the app was used in a reboot it is not told of.
    d.sh("svc power reboot")
    time.sleep(15)
    d.adb("wait-for-device", timeout=300)
    d.until("the boot", lambda: "1" in d.sh("getprop sys.boot_completed"), 300)
    time.sleep(30)
    d.sh("wm dismiss-keyguard")
    b.reverse()
    took = b.wait(b.photos(1), 300)
    if d.report()["interruption"]:
        raise Failure("a reboot taken for a force stop")
    return f"not opened since the boot: {took:.0f} s"


def doze(b):
    d = b.device
    b.hidden()
    d.sh("dumpsys battery unplug; input keyevent KEYCODE_SLEEP")
    time.sleep(2)
    d.sh("dumpsys deviceidle force-idle")
    state = d.sh("dumpsys deviceidle get deep").strip()
    names = b.photos(2)
    time.sleep(40)
    during = len(b.uploaded(names))
    d.sh("dumpsys deviceidle unforce; dumpsys battery reset; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard")
    took = b.wait(names, 180)
    return f"deep {state}: {during} of 2 while asleep, all {took:.0f} s after waking"


def transfer_in_doze(b):
    d = b.device
    d.open()
    time.sleep(3)
    d.control("set", on=False)
    large = b.factory.base("jpg", "4000x3000")
    names = b.photos(40, large)
    d.control("set", on=True)
    begun = d.control("now")["begun"]
    d.until("some", lambda: len(b.uploaded(names)) >= 2, 120, 0.5)
    d.home()
    d.sh("dumpsys battery unplug; input keyevent KEYCODE_SLEEP; dumpsys deviceidle force-idle")
    before = len(b.uploaded(names))
    took = b.wait(names, 300)
    d.sh("dumpsys deviceidle unforce; dumpsys battery reset; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard")
    return f"{begun}, {before} of 40 when it fell asleep, all {took:.0f} s later, asleep"


def big(b):
    d = b.device
    d.open()
    time.sleep(3)
    d.control("set", on=False)
    names = b.photos(60, b.factory.base("jpg", "4000x3000"))
    d.control("set", on=True)
    d.until("a transfer", lambda: any(k in d.report()["running"] for k in ("Transfer", "Service")), 60, 0.5)
    d.until("some", lambda: len(b.uploaded(names)) >= 5, 120, 0.5)
    time.sleep(3)
    shown = notification(b)
    d.home()
    # The process dies in the middle, and Android begins the job again.
    at = len(b.uploaded(names))
    d.sh(f"su 0 kill -9 {d.pid()}")
    # Android 11 to 13 begin no service again: a job takes over after ten minutes.
    took = b.wait(names, 900)
    died = [r for r in b.runs() if r["why"] == "Died"]
    if not died:
        raise Failure("no run that died")
    return f"killed after {at} of {len(names)}, not opened again, all in {took:.0f} s; {shown}; {died[0]['kind']} died: {died[0]['detail']}"


TOO_LARGE_MB = int(os.environ.get("GNA_TOO_LARGE_MB", "120"))
TOO_LARGE_KBPS = int(os.environ.get("GNA_TOO_LARGE_KBPS", "1500"))
# LONG_INTO_IT in Attempt.kt is five minutes: a stop sooner into the send is not counted.
SENDING = 330


def _sent(d):
    """Bytes the emulator has sent over its Wi-Fi, which the server is reached over."""
    for line in d.sh("cat /proc/net/dev").splitlines():
        if line.strip().startswith("wlan0:"):
            return int(line.split(":", 1)[1].split()[8])
    raise Failure("no wlan0")


def _cuts(d, name):
    """What the journal counts for the file of that name: the attempt has no name, the media store has."""
    media = d.sh(f"content query --uri content://media/external/video/media --projection _id --where \"_display_name='{name}'\"").strip()
    media_id = media.split("_id=")[-1].strip() if "_id=" in media else None
    if not media_id:
        raise Failure(f"{name} is not in the media store: {media}")
    # Read here: the sqlite3 of Android 11 is older than the journal's STRICT tables.
    with tempfile.TemporaryDirectory() as folder:
        for suffix in ("", "-wal", "-shm"):
            path = f"/data/data/{d.package}/no_backup/backup/backup.sqlite{suffix}"
            with open(f"{folder}/backup.sqlite{suffix}", "wb") as copy:
                subprocess.run([ADB, "-s", d.serial, "exec-out", "su", "0", "cat", path], stdout=copy, check=True, timeout=60)
        db = sqlite3.connect(f"{folder}/backup.sqlite")
        try:
            rows = db.execute("SELECT phase, cuts FROM attempt WHERE media_id = ?", (int(media_id),)).fetchall()
            if not rows:
                return f"none for {media_id} (all: {db.execute('SELECT media_id, phase, cuts FROM attempt').fetchall()})"
            return "|".join(map(str, rows[0]))
        finally:
            db.close()


def _sending(d, limit=120):
    """Waits until a job sends; forces the regular one when Android does not begin one by itself."""
    began = time.time()
    while time.time() - began < limit:
        report = d.report()
        if report["uploading"] and report["running"]:
            return report["running"]
        if time.time() - began > 30:
            d.sh(f"cmd jobscheduler run -f {d.package} 9001")
        time.sleep(3)
    raise Failure(f"no job sends: {d.report()['running']}, scheduled {d.report()['scheduled']}")


def too_large(b):
    """
    A video a job's ten minutes are too few for, on a slow network: two jobs stopped five minutes and more into it, then jobs send
    everything else and leave it, until the app is seen and a run that may take long sends it, after the app was left again.
    """
    d = b.device
    f = b.factory
    base = f.folder / f"base-too-large-{TOO_LARGE_MB}"
    if not base.exists():
        # A real video, and behind it bytes of nobody's: the server keeps what it gets, and its video is eight seconds.
        base.write_bytes(f.base("mp4", "640x360", 8).read_bytes() + os.urandom(TOO_LARGE_MB << 20))
    name = f"v{int(time.time())}_too_large.mp4"
    path = f.make(name, base)
    b.made[name] = f.sha1(name, base)
    notes = []
    began = time.time()

    def note(text):
        notes.append(f"{time.time() - began:.0f} s {text}")
        print(f"  {notes[-1]}", flush=True)

    b.hidden()
    # What leaves by Wi-Fi, in the emulator itself: the console's "network speed" leaves its Wi-Fi as fast as ever (Android 14), and
    # the kernel of Android 11's has htb but no tbf.
    d.sh("su 0 tc qdisc del dev wlan0 root 2>/dev/null")
    d.sh(f"su 0 tc qdisc add dev wlan0 root handle 1: htb default 10 && su 0 tc class add dev wlan0 parent 1: classid 1:10 htb rate {TOO_LARGE_KBPS}kbit ceil {TOO_LARGE_KBPS}kbit", check=True)
    try:
        d.place({name: path})
        path.unlink()
        cuts = []
        for cut in (1, 2):
            kinds = _sending(d)
            sent, at = _sent(d), time.time()
            note(f"sending by {kinds}")
            time.sleep(20)
            rate = (_sent(d) - sent) / (time.time() - at)
            if cut == 1:
                note(f"sends {rate * 8 / 1000:.0f} kbit/s")
                if (TOO_LARGE_MB << 20) / rate < SENDING + 60:
                    raise Failure(f"{rate / 1000:.0f} kB/s: the network is not slowed down enough to keep it sending {SENDING} s")
            time.sleep(max(0, SENDING - (time.time() - at)))
            if b.uploaded([name]):
                raise Failure(f"it arrived before the {cut}. stop")
            # As Android does after about ten minutes: its reason is a timeout.
            d.sh(f"cmd jobscheduler timeout {d.package}")
            d.until("a run ended as stopped", lambda: len([r for r in b.runs() if r["why"] == "Stopped"]) >= cut, 60)
            stopped = [r for r in b.runs() if r["why"] == "Stopped"]
            cuts.append(_cuts(d, name))
            note(f"stopped {stopped[0]['kind']} ({stopped[0]['detail']}), {stopped[0]['ended'] - stopped[0]['began']} ms long; attempt {cuts[-1]}")
            if not cuts[-1].endswith(f"|{cut}"):
                raise Failure(f"cuts after the {cut}. stop: {cuts[-1]}")

        # Jobs now send everything but it.
        time.sleep(5)
        sent = _sent(d)
        small = b.photos(1)
        d.sh(f"cmd jobscheduler run -f {d.package} 9001")
        took = b.wait(small, 180)
        time.sleep(20)
        report = d.report()
        sent = _sent(d) - sent
        if b.uploaded([name]):
            raise Failure("a job sent it")
        if report["uploading"]:
            raise Failure(f"a job still sends: {report['running']}, {report['uploading']} uploading")
        last = b.runs()[0]
        note(f"photo by {last['kind']} in {took:.0f} s, {last['why']}, uploaded {last['uploaded']}; {sent >> 10} kB sent; attempt {_cuts(d, name)}")
        if sent > 20 << 20:
            raise Failure(f"{sent >> 20} MB sent while only a photo was to go")

        d.open()
        seen = time.time()
        kind = None

        def long_run():
            nonlocal kind
            kind = next((k for k in ("Transfer", "Service") if k in d.report()["running"]), None)
            return kind

        d.until("a transfer", long_run, 60, 1)
        note(f"{kind} {time.time() - seen:.0f} s after the app was opened")
        time.sleep(5)
        d.home()
        left = time.time()
        b.wait([name], 3600, "arrived")
        note(f"arrived {time.time() - left:.0f} s after the app was left")
        copies = b.server.assets().get(b.made[name], [])
        if len(copies) != 1:
            raise Failure(f"{len(copies)} copies on the server")
        runs = [r for r in b.runs() if r["kind"] in ("Transfer", "Service")]
        note(f"{runs[0]['kind']} run {runs[0]['why'] or 'running'}, {len(runs)} of them; attempt {_cuts(d, name)}")
    finally:
        d.sh("su 0 tc qdisc del dev wlan0 root")
    return "; ".join(notes)


def metered(b):
    d = b.device
    b.hidden()
    d.sh("cmd netpolicy set metered-network AndroidWifi true")
    time.sleep(8)
    names = b.photos(1)
    time.sleep(40)
    if b.uploaded(names):
        raise Failure("uploaded over a metered network")
    reason = d.report()["reason"]
    d.sh("cmd netpolicy set metered-network AndroidWifi undefined")
    took = b.wait(names, 180)
    return f"metered: waits ({reason}); {took:.0f} s after it was unmetered again"


def network_off(b):
    d = b.device
    b.hidden()
    d.sh("svc wifi disable; svc data disable")
    time.sleep(5)
    names = b.photos(2)
    time.sleep(20)
    d.sh("svc wifi enable")
    took = b.wait(names, 180)
    d.sh("svc data enable")
    return f"{took:.0f} s after Wi-Fi was switched on"


CAPTIVE = ("captive_portal_http_url", "captive_portal_fallback_url", "captive_portal_other_fallback_urls")


def no_internet(b):
    """Wi-Fi that Android does not believe to reach the internet, and a server on it."""
    d = b.device
    b.hidden()
    d.sh("svc data disable")
    for key in CAPTIVE:
        d.sh(f"settings put global {key} http://10.0.2.2:9/generate_204")
    d.sh("settings put global captive_portal_https_url https://10.0.2.2:9/generate_204; settings put global private_dns_mode off")
    d.sh("svc wifi disable")
    time.sleep(4)
    names = b.photos(1)
    d.sh("svc wifi enable")
    try:
        took = b.wait(names, 180)
        conditions = b.runs("Upload")[0]["conditions"]
        if "not validated" not in conditions:
            raise Failure(f"the network was validated: {conditions}")
    finally:
        for key in (*CAPTIVE, "captive_portal_https_url", "private_dns_mode"):
            d.sh(f"settings delete global {key}")
        d.sh("svc wifi disable; sleep 3; svc wifi enable; svc data enable")
        time.sleep(10)
    return f"{took:.0f} s after Wi-Fi without internet came: {conditions}"


def charger(b):
    d = b.device
    d.control("set", charging=True)
    d.sh("dumpsys battery unplug")
    b.hidden()
    names = b.photos(1)
    time.sleep(30)
    if b.uploaded(names):
        raise Failure("uploaded on battery")
    reason = d.report()["reason"]
    d.sh("dumpsys battery set ac 1; dumpsys battery set status 2")
    took = b.wait(names, 400)
    d.sh("dumpsys battery reset")
    d.control("set", charging=False)
    return f"on battery: waits ({reason}); {took:.0f} s after it was plugged in"


def pause(b):
    d = b.device
    d.home()
    d.control("pause", seconds=45)
    names = b.photos(1)
    time.sleep(25)
    if b.uploaded(names):
        raise Failure("uploaded while paused")
    took = b.wait(names, 180)
    return f"paused for 45 s, uploaded {took + 25:.0f} s after it began"


def signed_out_count(b):
    """Every photo that was ever made, exactly once."""
    there = b.server.assets()
    lost = [n for n, sha in b.made.items() if sha not in there]
    twice = [n for n, sha in b.made.items() if len(there.get(sha, [])) > 1]
    if lost or twice:
        raise Failure(f"lost {lost}, twice {twice}")
    verify = b.device.control("verify")["verify"]
    return f"{len(b.made)} photos, each once; {verify}"


SAFE = {"photo_closed": photo_closed, "left": left, "memory": memory}
ALL = {
    **SAFE, "big": big, "too_large": too_large, "transfer_in_doze": transfer_in_doze, "pause": pause, "metered": metered, "network_off": network_off, "no_internet": no_internet,
    "charger": charger, "doze": doze, "task_manager": task_manager, "update": update, "force_stop": force_stop, "hibernation": hibernation, "reboot": reboot,
}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("serial")
    parser.add_argument("steps", nargs="*")
    parser.add_argument("--server")
    parser.add_argument("--package", default=PACKAGE)
    parser.add_argument("--apk", default=str(APK))
    parser.add_argument("--keep", action="store_true", help="what was made and installed stays")
    options = parser.parse_args()
    port = 24811 + int(os.environ.get("GNA_PORT_OFFSET", "0"))
    emulator = options.serial.startswith("emulator-")
    # Over its network, not over adb: what the network is like has to matter.
    address = options.server or (f"http://10.0.2.2:{port}" if emulator else f"http://127.0.0.1:{port}")
    bench = Bench(options.serial, port, address, options.package, options.apk)
    bench.reverse = lambda: bench.device.adb("reverse", f"tcp:{port}", f"tcp:{port}") if "127.0.0.1" in address else None
    steps = ALL if emulator else SAFE
    if emulator:
        bench.device.own()
    chosen = {n: steps[n] for n in (options.steps or steps)}
    bench.reverse()
    try:
        bench.setup()
        for name, block in chosen.items():
            bench.step(name, block)
        bench.step("count", signed_out_count)
    finally:
        if not options.keep:
            bench.device.clean()
            # Only where the app is a test's alone: an emulator, or the phone GNA_PHONE names.
            if emulator or options.serial == os.environ.get("GNA_PHONE"):
                bench.device.adb("uninstall", options.package, check=False)
    print(f"\nAndroid {bench.device.sdk}\n" + "\n".join(f"| {n} | {r} | {t} |" for n, r, t in bench.results))
    sys.exit(any(r != "ok" for _, r, _ in bench.results))


if __name__ == "__main__":
    main()
