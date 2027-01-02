#!/usr/bin/env python3
"""See docs/overnight.md."""

import argparse
import datetime
import json
import os
import pathlib
import re
import secrets
import signal
import subprocess
import sys
import time

from device import ALBUM, FOLDER, Device, Factory, Failure, Server

ROOT = pathlib.Path(__file__).resolve().parent.parent
HOME = ROOT / "build" / "overnight"
PACKAGE = "de.opennoodle.gallery.preview"
# The phone of these nights, where the test app may be uninstalled; another device keeps it.
PHONE = os.environ.get("GNA_PHONE", "")
OFFSET = 2100
PORT = 24811 + OFFSET
ON_DEVICE = "/data/local/tmp/gna_overnight"
BEFORE_LEAVING = 100


def names(count):
    """Every twentieth is a video."""
    return [f"night_{i:03d}.{'mp4' if i % 20 == 19 else 'jpg'}" for i in range(count)]


def plan(count, hours, start):
    """When each of what comes after leaving is made: in small bursts, as people take photos. (second, name)"""
    rest = names(count)[BEFORE_LEAVING:]
    bursts = [rest[i : i + 5] for i in range(0, len(rest), 5)]
    step = hours * 3600 / max(1, len(bursts))
    return [(int(start + 120 + i * step), name) for i, burst in enumerate(bursts) for name in burst]


def maker(when):
    """Runs on the device under the shell. It holds no wake lock: what is due while the phone sleeps is made when it wakes."""
    lines = "\n".join(f"{at} {name}" for at, name in when)
    return f"""#!/system/bin/sh
D={FOLDER}
L={ON_DEVICE}/log
W={ON_DEVICE}
looked=0
look() {{
  now=$(date +%s)
  [ $((now - looked)) -lt 240 ] && return
  looked=$now
  echo "$now state bucket=$(am get-standby-bucket {PACKAGE}) deep=$(dumpsys deviceidle get deep) light=$(dumpsys deviceidle get light) level=$(dumpsys battery | grep '^  level:' | tr -dc 0-9) plugged=$(dumpsys battery | grep -c 'powered: true') screen=$(dumpsys power | grep -o 'mWakefulness=[A-Za-z]*' | head -1 | cut -d= -f2)" >> $L
}}
make() {{
  case $1 in *.mp4) base=$W/base.mp4 ;; *) base=$W/base.jpg ;; esac
  cp $base $D/.$1 && printf '\\n%s\\n' "$1" >> $D/.$1 && mv $D/.$1 $D/$1
  content call --uri content://media --method scan_file --arg $D/$1 > /dev/null 2>&1
  echo "$(date +%s) made $1" >> $L
}}
echo "$(date +%s) started" >> $L
while read at name; do
  while [ $(date +%s) -lt $at ]; do look; sleep 30; done
  make $name
done <<'WHEN'
{lines}
WHEN
echo "$(date +%s) all made" >> $L
while true; do look; sleep 60; done
"""


def apk(rebuild=False):
    """The pinned build: a release as it ships, with the receiver these tools drive it by."""
    commit = subprocess.run(["git", "rev-parse", "--short=11", "HEAD"], cwd=ROOT, capture_output=True, text=True, check=True).stdout.strip()
    pinned = HOME / f"gallery-{commit}.apk"
    there = sorted(HOME.glob("gallery-*.apk"), key=lambda p: p.stat().st_mtime)
    if there and not rebuild:
        return there[-1]
    if subprocess.run(["git", "status", "--porcelain", "--", "."], cwd=ROOT, capture_output=True, text=True).stdout.strip():
        raise Failure("uncommitted changes: a pinned build has a commit")
    print("building the pinned release, some minutes …", flush=True)
    latest = subprocess.run([ROOT.parent / "branding/scripts/latest-version.sh"], capture_output=True, text=True, check=True).stdout.strip()
    env = dict(os.environ, GALLERY_ANDROID_VERSION_NAME=f"{latest}-{commit}", GALLERY_ANDROID_VERSION_CODE=str(int(time.time() // 60)))
    subprocess.run(["./gradlew", "--no-daemon", "-q", ":app:assembleRelease", "-Pgallery.control"], cwd=ROOT, env=env, check=True)
    HOME.mkdir(parents=True, exist_ok=True)
    built = ROOT / "app/build/outputs/apk/release/app-release.apk"
    pinned.write_bytes(built.read_bytes())
    return pinned


def lan_address():
    for interface in ("en0", "en1", "en2", "en3", "en4", "en5"):
        address = subprocess.run(["ipconfig", "getifaddr", interface], capture_output=True, text=True).stdout.strip()
        if address:
            return address
    raise Failure("this Mac has no address on a local network")


def testserver(*arguments):
    env = dict(os.environ, GNA_SET="overnight", GNA_PORT_OFFSET=str(OFFSET), GNA_BIND="0.0.0.0")
    return subprocess.run([str(ROOT / "tools/testserver.sh"), *arguments], env=env, check=True, capture_output=True, text=True).stdout


def server_user(state):
    """Nobody on the network signs in to it: the accounts' known passwords are replaced, and the test has one of its own."""
    server = Server(f"http://127.0.0.1:{PORT}")
    admin = state.get("admin")
    if admin is None:
        server.login("alice@test.local", "password")
        for user in server.call("GET", "/admin/users"):
            if user["email"] != "alice@test.local":
                server.call("PATCH", f"/admin/users/{user['id']}", {"password": secrets.token_urlsafe(24)})
        admin = secrets.token_urlsafe(24)
        server.call("POST", "/auth/change-password", {"password": "password", "newPassword": admin})
        state["admin"] = admin
        save(state)
    server.login("alice@test.local", admin)
    state["email"], state["password"] = f"night-{int(time.time())}@test.local", secrets.token_urlsafe(24)
    server.user(state["email"], state["password"])
    return server.login(state["email"], state["password"])


def state_file():
    return HOME / "state.json"


def save(state):
    HOME.mkdir(parents=True, exist_ok=True)
    state_file().write_text(json.dumps(state, indent=1))
    state_file().chmod(0o600)


def load():
    return json.loads(state_file().read_text()) if state_file().exists() else {}


def device(state, serial=None):
    return Device(serial or state.get("serial") or PHONE, PACKAGE)


def stop_process(pid):
    try:
        os.kill(pid, signal.SIGTERM)
    except (OSError, TypeError):
        pass


def prepare(options):
    state = load()
    phone = Device(options.serial, PACKAGE)
    stop_process(state.pop("watch", None))
    pinned = apk(options.rebuild)
    print("the server …", flush=True)
    testserver("up", "gallery")
    server = server_user(state)
    address = f"http://{lan_address()}:{PORT}"
    reach = phone.sh(f"echo | nc -w 4 {address[7:].replace(':', ' ')} >/dev/null 2>&1 && echo yes")
    if "yes" not in reach:
        raise Failure(f"the phone does not reach {address}: is it on the same network, and not a guest one?")
    print("the app …", flush=True)
    phone.sh(f"pkill -f {ON_DEVICE}/make.sh")
    phone.sh(f"rm -rf {ON_DEVICE}; mkdir -p {ON_DEVICE} {FOLDER}", check=True)
    phone.clean()
    phone.sh(f"mkdir -p {FOLDER}", check=True)
    phone.install(pinned)
    phone.grant()
    factory = Factory(HOME / "files")
    jpg, mp4 = factory.base("jpg", "2400x1800"), factory.base("mp4", "1920x1080", 20)
    phone.adb("push", str(jpg), f"{ON_DEVICE}/base.jpg", timeout=600)
    phone.adb("push", str(mp4), f"{ON_DEVICE}/base.mp4", timeout=600)
    now = int(phone.sh("date +%s"))
    state.update(serial=options.serial, address=address, commit=pinned.stem, hours=options.hours, count=options.photos, network=options.network, started=now)
    save(state)
    # All of the first ones are there before backup is turned on, so that it is a large backup.
    first = [(0, name) for name in names(options.photos)[:BEFORE_LEAVING]]
    when = plan(options.photos, options.hours, now + 600)
    (HOME / "server.log").unlink(missing_ok=True)
    script = HOME / "make.sh"
    script.write_text(maker(first + when))
    phone.adb("push", str(script), f"{ON_DEVICE}/make.sh")
    phone.sh(f"nohup setsid sh {ON_DEVICE}/make.sh >/dev/null 2>&1 &")
    phone.until("the first photos", lambda: len(phone.sh(f"ls {FOLDER}").split()) >= BEFORE_LEAVING, 600)
    phone.open()
    time.sleep(8)
    print("sign-in …", flush=True)
    answer = phone.control("signin", server=address, email=state["email"], password=state["password"])
    if answer.get("signin") != "SignedIn":
        raise Failure(f"sign-in: {answer}")
    phone.control("folder", name=ALBUM)
    phone.control("set", on=True, delay=30)
    watch = subprocess.Popen([sys.executable, __file__, "watch"] + (["--network"] if options.network else []), stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)
    state["watch"] = watch.pid
    save(state)
    print("uploading …", flush=True)
    phone.until("the first uploads", lambda: len(server.assets()) >= 10, 600, 3)
    # Left in the middle of it: the rest goes on without the app.
    phone.home()
    left = len(server.assets())
    time.sleep(20)
    after = len(server.assets())
    print(f"left with {left} uploaded, {after} twenty seconds later")
    print(f"""
READY. {options.photos} photos in all, {BEFORE_LEAVING} of them now and the rest over {options.hours} hours, in Pictures/{ALBUM} only.
 1. Unplug the phone and leave it alone. Use it as always if you want to; nothing of yours is uploaded.
 2. The Mac stays awake by itself while this runs: keep it plugged in and its lid open.
 3. In the morning: plug the phone in, unlock it, and run   tools/overnight.sh collect
""")


def watch(options):
    """On the Mac: keeps it awake and notes when photos arrive. With --network the server is away for a while, twice."""
    keep = subprocess.Popen(["caffeinate", "-i", "-s"])
    state = load()
    server = Server(f"http://127.0.0.1:{PORT}").login(state["email"], state["password"])
    log = HOME / "server.log"
    begun = time.time()
    away = [(2.0, 2.5), (4.5, 5.5)] if options.network else []
    is_away = False
    try:
        while time.time() - begun < 14 * 3600:
            hours = (time.time() - begun) / 3600
            should = any(a <= hours < b for a, b in away)
            if should != is_away:
                testserver("stop" if should else "start", "gallery")
                is_away = should
                with log.open("a") as out:
                    out.write(f"{int(time.time())} server {'stopped' if should else 'started'}\n")
            if not is_away:
                try:
                    with log.open("a") as out:
                        out.write(f"{int(time.time())} assets {sum(len(a) for a in server.assets().values())}\n")
                except (Failure, OSError) as e:
                    with log.open("a") as out:
                        out.write(f"{int(time.time())} server error {e}\n")
            time.sleep(60)
    finally:
        keep.terminate()


def status(_):
    state = load()
    print(f"prepared {datetime.datetime.fromtimestamp(state['started'])}, {state['commit']}, {state['address']}")
    assets = Server(f"http://127.0.0.1:{PORT}").login(state["email"], state["password"]).assets()
    print(f"on the server: {sum(len(a) for a in assets.values())}")
    phone = device(state)
    try:
        made = phone.sh(f"grep -c made {ON_DEVICE}/log").strip()
    except (Failure, subprocess.TimeoutExpired):
        made = None
    if not made:
        print("the phone is not connected")
        return
    print(f"made on the phone: {made}; the maker runs: {'yes' if phone.sh(f'pgrep -f {ON_DEVICE}/make.sh').strip() else 'no'}")
    print(phone.sh(f"tail -2 {ON_DEVICE}/log").strip())


def device_log(text):
    made, states = {}, []
    for line in text.splitlines():
        parts = line.split()
        if len(parts) >= 3 and parts[1] == "made":
            made[parts[2]] = int(parts[0])
        elif len(parts) >= 3 and parts[1] == "state":
            states.append((int(parts[0]), dict(p.split("=", 1) for p in parts[2:] if "=" in p)))
    return made, states


BUCKETS = {"5": "exempted", "10": "active", "20": "working set", "30": "frequent", "40": "rare", "45": "restricted"}


def state_at(states, at):
    before = [s for when, s in states if when <= at]
    return before[-1] if before else {}


def seconds(text):
    return datetime.datetime.fromisoformat(text.replace("Z", "+00:00")).timestamp()


def missing(expected, made, assets):
    return sorted(n for n in made if n in expected and not assets.get(expected[n]))


def evaluate(expected, made, states, assets, runs, at_first=()):
    """expected: name -> sha1. [at_first]: not there when the phone was plugged in. Returns the report's lines and whether nothing is wrong."""
    lines, problems = [], []
    known = set(expected.values())
    there = {name: assets.get(sha, []) for name, sha in expected.items() if name in made}
    lost = sorted(n for n, a in there.items() if not a)
    twice = sorted(n for n, a in there.items() if len(a) > 1)
    foreign = sum(len(a) for sha, a in assets.items() if sha not in known)
    lines.append(f"made {len(made)} of {len(expected)}, on the server {sum(1 for a in there.values() if a)}, each exactly once: {'yes' if not twice else 'NO'}")
    if at_first:
        lines.append(f"not there yet when it was plugged in: {len(at_first)} ({', '.join(at_first[:20])}{' …' if len(at_first) > 20 else ''})")
    if lost:
        problems.append(f"not on the server: {', '.join(lost)}")
    if twice:
        problems.append(f"more than once: {', '.join(twice)}")
    if foreign:
        problems.append(f"{foreign} files that are not of this test are on the server")
    lines += [f"PROBLEM {p}" for p in problems]
    waits = {}
    for name, found in there.items():
        if found:
            bucket = BUCKETS.get(state_at(states, made[name]).get("bucket", ""), "unknown")
            idle = state_at(states, made[name]).get("deep", "?")
            waits.setdefault((bucket, idle), []).append(seconds(found[0]["createdAt"]) - made[name])
    lines += ["", "| Standby bucket, doze when made | Photos | Median wait | Longest |", "| --- | --- | --- | --- |"]
    for (bucket, idle), all_waits in sorted(waits.items()):
        all_waits.sort()
        lines.append(f"| {bucket}, {idle} | {len(all_waits)} | {span(all_waits[len(all_waits) // 2])} | {span(all_waits[-1])} |")
    lines += ["", "| Run | Began | Took | Uploaded | Ended | Phone |", "| --- | --- | --- | --- | --- | --- |"]
    for run in sorted(runs, key=lambda r: r["began"]):
        began = datetime.datetime.fromtimestamp(run["began"] / 1000).strftime("%H:%M:%S")
        took = span((run["ended"] - run["began"]) / 1000) if run.get("ended") else "runs"
        why = " ".join(str(x) for x in (run.get("why"), run.get("detail")) if x)
        lines.append(f"| {run['kind']} | {began} | {took} | {run['uploaded']} | {why} | {run['conditions']} |")
    changes, last = [], None
    for at, s in states:
        now = (BUCKETS.get(s.get("bucket", ""), s.get("bucket")), s.get("deep"))
        if now != last:
            changes.append(f"{datetime.datetime.fromtimestamp(at).strftime('%H:%M')} {now[0]}, {now[1]}, {s.get('level')}%")
            last = now
    lines += ["", "Standby bucket and doze: " + "; ".join(changes)]
    return lines, not problems


def span(value):
    value = int(value)
    return f"{value} s" if value < 120 else f"{value // 60} min" if value < 7200 else f"{value / 3600:.1f} h"


def battery(states, batterystats, uid_text):
    lines = []
    on_battery = [(at, int(s["level"])) for at, s in states if s.get("plugged") == "0" and s.get("level", "").isdigit()]
    if len(on_battery) > 1:
        hours = (on_battery[-1][0] - on_battery[0][0]) / 3600
        lines.append(f"battery: {on_battery[0][1]}% to {on_battery[-1][1]}% in {hours:.1f} h unplugged")
    uid = re.search(r"userId=(\d+)|appId=(\d+)", uid_text)
    if uid:
        app = int(uid.group(1) or uid.group(2)) % 100000 - 10000
        match = re.search(rf"^\s*(?:UID|Uid) u0a{app}:.*$", batterystats, re.MULTILINE)
        lines.append(f"of it this app, as Android estimates: {match.group(0).strip() if match else 'not listed'}")
    return lines


def collect(_):
    state = load()
    phone = device(state)
    out = HOME / datetime.datetime.now().strftime("%Y-%m-%d-%H%M")
    out.mkdir(parents=True, exist_ok=True)

    def keep(name, text):
        (out / name).write_text(text)
        return text

    stop_process(state.pop("watch", None))
    save(state)
    phone.adb("wait-for-device", timeout=60)
    stats = keep("batterystats.txt", phone.sh(f"dumpsys batterystats --charged {PACKAGE}", timeout=300))
    phone.sh(f"pkill -f {ON_DEVICE}/make.sh")
    log = keep("device.log", phone.sh(f"cat {ON_DEVICE}/log"))
    made, states = device_log(log)
    factory = Factory(HOME / "files")
    bases = {"jpg": factory.base("jpg", "2400x1800"), "mp4": factory.base("mp4", "1920x1080", 20)}
    expected = {name: factory.sha1(name, bases[name[-3:]]) for name in names(state["count"])}
    server = Server(f"http://127.0.0.1:{PORT}").login(state["email"], state["password"])
    at_first = missing(expected, made, server.assets())
    keep("jobscheduler.txt", phone.sh(f"dumpsys jobscheduler {PACKAGE}", timeout=300))
    keep("deviceidle.txt", phone.sh("dumpsys deviceidle"))
    keep("usagestats.txt", phone.sh(f"dumpsys usagestats appstandby {PACKAGE}"))
    exits = keep("exits.txt", phone.sh(f"dumpsys activity exit-info {PACKAGE}"))
    keep("logcat.txt", phone.sh("logcat -d -v time -s AndroidRuntime ActivityManager JobScheduler GalleryControl", timeout=300)[-4_000_000:])
    uid = keep("package.txt", phone.sh(f"dumpsys package {PACKAGE} | grep -E 'userId|appId|versionName' | head -3"))
    assets = server.assets()
    for _ in range(60):
        if not missing(expected, made, assets):
            break
        time.sleep(5)
        assets = server.assets()
    keep("server.json", json.dumps(assets, indent=1))
    report = phone.report()
    keep("report.json", json.dumps(report, indent=1))
    if (HOME / "server.log").exists():
        keep("server.log", (HOME / "server.log").read_text())
    lines, good = evaluate(expected, made, states, assets, report["runs"], at_first)
    crashes = len(re.findall(r"reason=(?:4|5|6) ", exits))
    head = [
        f"# Overnight, {out.name}", "", f"Build {state['commit']}, phone {state['serial']}, Android {phone.sdk}, server {state['address']}{', server away twice' if state.get('network') else ''}.",
        f"Verdict: {'every photo once, whole' if good and len(made) == len(expected) else 'nothing wrong with what was made, but not all was made' if good else 'PROBLEMS'}. Crashes and hangs: {crashes}.",
        f"App: {report.get('backedUp')} backed up, {report.get('waiting')} waiting ({report.get('reason')}), interruption {report.get('interruption')}.", f"{report['health']}", "",
    ]
    text = "\n".join(head + battery(states, stats, uid) + [""] + lines) + "\n"
    keep("report.md", text)
    print(text)
    print(f"in {out}\ntools/overnight.sh clean deletes the files of this test, ours alone, and the app.")


def clean(_):
    state = load()
    phone = device(state)
    phone.sh(f"pkill -f {ON_DEVICE}/make.sh")
    print(f"deleted {phone.clean()} files of {FOLDER}")
    phone.sh(f"rm -rf {ON_DEVICE}")
    # On the tablet every new package asks its owner: it stays there.
    if phone.serial == PHONE or phone.is_emulator:
        phone.adb("uninstall", PACKAGE, check=False)
    stop_process(state.get("watch"))
    testserver("down", "gallery")
    state_file().unlink(missing_ok=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("what", choices=["prepare", "status", "collect", "clean", "watch"])
    parser.add_argument("serial", nargs="?", default=PHONE)
    parser.add_argument("--hours", type=float, default=8)
    parser.add_argument("--photos", type=int, default=300)
    parser.add_argument("--network", action="store_true", help="the server is away twice; nothing of the phone's is changed")
    parser.add_argument("--rebuild", action="store_true", help="pin the current commit instead of the build there is")
    options = parser.parse_args()
    if options.what == "prepare" and not options.serial:
        parser.error("name the device: SERIAL, or GNA_PHONE")
    try:
        {"prepare": prepare, "status": status, "collect": collect, "clean": clean, "watch": watch}[options.what](options)
    except Failure as e:
        sys.exit(f"FAILED: {e}")


if __name__ == "__main__":
    main()
