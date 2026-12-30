#!/usr/bin/env python3
"""Runs the in-app benchmark on devices and keeps what it measured.

  bench.py TAG SERIAL [SERIAL...] [--runs 3] [--apk FILE] [--only SCENE] [--extra slow=busy]

Builds the sample (or takes --apk), installs and AOT-compiles it, runs it, and writes
bench/results/TAG/MODEL/run-N.jsonl for tools/compare.py and run-N.txt for a person. Devices run side by side.

A run on a locked screen, without scenes, with a crash, a touch, or a throttling device is not a result: it is written as
run-N.failed.txt, named on the screen, and the exit code is 1. Plug the device in, unlock it and leave it alone.
"""
import argparse
import hashlib
import json
import os
import pathlib
import queue
import re
import subprocess
import sys
import threading
import time
import uuid

import compare

ADB = os.environ.get('ADB', 'adb')
GALLERY = pathlib.Path(__file__).resolve().parent.parent
RESULTS = GALLERY / 'bench' / 'results'
LOG_TAG = 'gallery-bench'
COOL_DOWN_S = 600
# A frame report the platform lost is not a fast frame. A few at the start of a scene are normal.
DROPPED_SHARE = .02


class Unusable(Exception):
    """The run says nothing. Never a result."""


class App:
    def __init__(self, package, activity):
        self.package, self.activity = package, activity


HOST = App('de.opennoodle.gallery.bench.host', '.HostActivity')
HOST_TASK, HOST_APK = ':bench:host:assembleRelease', GALLERY / 'bench/host/build/outputs/apk/release/host-release.apk'


# ---- what the device says ---------------------------------------------------------------------------------------------


def thermal(text):
    """(status, skin temperature or None). 0 is not throttled."""
    m = re.search(r'Thermal Status: (\d+)', text)
    if not m:
        raise Unusable(f'cannot read the thermal status: {text.strip()[:80]!r}')
    skin = re.search(r'mValue=([\d.]+), mType=3\b', temperatures(text))
    return int(m.group(1)), float(skin.group(1)) if skin else None


def temperatures(text):
    """As they are, where the device says so: what it remembers can be hours old."""
    _, found, now = text.partition('Current temperatures from HAL:')
    return now.partition('static thresholds')[0] if found else text


def screen_problem(power, idle):
    if 'mScreenLocked=true' in idle:
        return 'the screen is locked'
    if 'mWakefulness=Awake' not in power or 'mScreenOn=true' not in idle:
        return 'the screen is off'
    if 'mScreenLocked=false' not in idle:
        return 'cannot tell whether the screen is locked'
    return None


def meminfo(text):
    total = re.search(r'TOTAL PSS:\s+(\d+)', text)
    if not total:
        return None
    bitmaps = re.search(r'Bitmap \(nonmalloced\):\s+(?:\d+\s+)?(\d+)', text)
    return {'type': 'meminfo', 'pssMb': int(total.group(1)) // 1024, 'bitmapsMb': int(bitmaps.group(1)) // 1024 if bitmaps else 0}


def conditions(device, at):
    """What could make one session slower than another. Unknown is None. Read only: settings are the owner's."""
    def number(text, pattern, scale=1.0):
        found = re.findall(pattern, text)
        return max(float(x) for x in found) * scale if found else None

    battery, heat = device.shell('dumpsys', 'battery'), device.shell('dumpsys', 'thermalservice')
    level = number(battery, r'\blevel: (\d+)')
    hz = number(device.shell('dumpsys', 'display'), r'mActiveRenderFrameRate=([\d.]+)')
    brightness = number(device.shell('settings', 'get', 'system', 'screen_brightness'), r'^\s*(\d+)')
    auto = number(device.shell('settings', 'get', 'system', 'screen_brightness_mode'), r'^\s*(\d+)')
    memory = number(device.shell('cat', '/proc/meminfo'), r'MemAvailable:\s+(\d+)', 1 / 1024)
    whole = lambda x: None if x is None else int(x)
    return {
        'type': 'conditions', 'at': at, 'battery': whole(level), 'batteryC': number(battery, r'\btemperature: (\d+)', .1),
        'status': whole(number(heat, r'Thermal Status: (\d+)')), 'skinC': number(temperatures(heat), r'mValue=([\d.]+), mType=3\b'),
        'cpuC': number(temperatures(heat), r'mValue=([\d.]+), mType=0\b'), 'hz': None if hz is None else round(hz, 1),
        'brightness': whole(brightness), 'brightnessAuto': None if auto is None else auto == 1,
        'load': number(device.shell('cat', '/proc/loadavg'), r'^\s*([\d.]+)'), 'memAvailableMb': whole(memory),
    }


def records(lines, run):
    out = []
    for line in lines:
        _, found, text = line.partition(': J ')
        if not found or LOG_TAG not in line:
            continue
        try:
            r = json.loads(text)
        except ValueError:
            continue
        if r.get('run') == run:
            out.append(r)
    return out


def problems(recs):
    """Why these records are not a run. Empty when they are."""
    out = []
    of = lambda kind: [r for r in recs if r['type'] == kind]
    for r in of('interrupted'):
        out.append(f"interrupted in {r['scene']!r}: {r['why']}")
    for r in of('failed'):
        out.append(f"{r['scene']!r} failed: {r['error']}")
    scenes = of('scene')
    if not scenes:
        out.append('zero scenes: a locked screen renders nothing')
    if not of('end'):
        out.append('it did not finish')
    if [r['seq'] for r in recs] != list(range(len(recs))):
        out.append('records were lost on the way through the system log')
    ran = {(s['pass'], s['name']): s for s in scenes}
    for start in of('start')[:1]:
        for number in range(1, start['passes'] + (2 if start['counting'] else 1)):
            for name in start['scenes']:
                s = ran.get((number, name))
                if scenes and s is None:
                    out.append(f'{number} {name} did not run')
                elif s and s['frames'] == 0:
                    out.append(f'{number} {name} rendered nothing')
                elif s and s['dropped'] > DROPPED_SHARE * s['frames']:
                    out.append(f"{number} {name}: {s['dropped']} frame reports dropped of {s['frames']}")
    return out


# ---- one run ----------------------------------------------------------------------------------------------------------


class Device:
    def __init__(self, serial):
        self.serial = serial

    def _adb(self, *args, check=True, timeout=300):
        r = subprocess.run([ADB, '-s', self.serial, *args], capture_output=True, text=True, errors='replace', timeout=timeout)
        if check and r.returncode:
            raise Unusable(f'adb {" ".join(args)}: {(r.stdout + r.stderr).strip()}')
        return r.stdout

    def shell(self, *args):
        # pidof answers "none" with an error code.
        return self._adb('shell', *args, check=False)

    def install(self, apk):
        out = self._adb('install', '-r', str(apk))
        if 'Success' not in out:
            raise Unusable(f'install: {out.strip()}')

    def log(self):
        return Log(self.serial)


class Log:
    """Follows the system log from now on. Clearing it would take other people's lines."""

    def __init__(self, serial):
        self.process = subprocess.Popen(
            [ADB, '-s', serial, 'logcat', '-v', 'brief', '-T', '1', '-s', f'{LOG_TAG}:I', 'AndroidRuntime:E'],
            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, errors='replace')
        self.lines = queue.SimpleQueue()
        threading.Thread(target=self._read, daemon=True).start()

    def _read(self):
        for line in self.process.stdout:
            self.lines.put(line.rstrip('\n'))

    def take(self):
        out = []
        while not self.lines.empty():
            out.append(self.lines.get())
        return out

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.process.kill()


def require_usable(device):
    problem = screen_problem(device.shell('dumpsys', 'power'), device.shell('dumpsys', 'deviceidle'))
    if problem:
        raise Unusable(problem)
    if device.shell('settings', 'get', 'global', 'low_power').strip() == '1':
        raise Unusable('battery saver is on')


def cool(device, sleep, now):
    """Throttling says more about the last run than about this one."""
    t0 = now()
    while True:
        status, skin = thermal(device.shell('dumpsys', 'thermalservice'))
        if status == 0:
            return skin
        if now() - t0 > COOL_DOWN_S:
            raise Unusable(f'the device did not cool down: thermal status {status}')
        sleep(15)


def run_once(device, app, out, number, about, extras, only, run_id, sleep=time.sleep, now=time.monotonic, timeout=1200):
    """Runs the app's scenes once and writes run-N.jsonl, or run-N.failed.txt and raises Unusable."""
    lines, extra = [], []
    try:
        try:
            require_usable(device)
            skin = cool(device, sleep, now)
            extra.append({'type': 'thermal', 'status': 0, 'skin': skin, 'at': 'start'})
            extra.append(conditions(device, 'start'))
            with device.log() as log:
                launch(device, app, run_id, extras, only)
                follow(device, app, log, lines, extra, run_id, sleep, now, timeout)
            require_usable(device)
            extra.append(conditions(device, 'end'))
            bad = problems(records(lines, run_id))
            if bad:
                raise Unusable('; '.join(bad))
        finally:
            device.shell('am', 'force-stop', app.package)
    except Unusable:
        (out / f'run-{number}.failed.txt').write_text('\n'.join(lines) + '\n')
        raise
    human = [text for line in lines if (text := line.partition('): ')[2]) and not text.startswith('J ')]
    (out / f'run-{number}.txt').write_text('\n'.join(human) + '\n')
    path = out / f'run-{number}.jsonl'
    whole = [{**about, 'extras': extras, 'only': only}, *records(lines, run_id), *extra, {'type': 'result', 'ok': True}]
    path.write_text(''.join(json.dumps(r, separators=(',', ':')) + '\n' for r in whole))
    return path


def launch(device, app, run_id, extras, only):
    device.shell('am', 'force-stop', app.package)
    args = ['am', 'start', '-W', '-n', f'{app.package}/{app.activity}', '--ez', 'bench', 'true', '--es', 'run', run_id]
    if only:
        args += ['--es', 'only', f"'{only}'"]
    for k, v in extras.items():
        args += ['--es', k, v]
    device.shell(*args)


def follow(device, app, log, lines, extra, run_id, sleep, now, timeout):
    t0, polled = now(), 0
    while True:
        sleep(2)
        lines += log.take()
        recs = records(lines, run_id)
        if recs and recs[-1]['type'] == 'end':
            return
        status, skin = thermal(device.shell('dumpsys', 'thermalservice'))
        extra.append({'type': 'thermal', 'status': status, 'skin': skin, 'at': f'{now() - t0:.0f}s'})
        if status > 0:
            raise Unusable(f'the device throttled: thermal status {status}')
        pid = device.shell('pidof', app.package).strip()
        if not pid:
            # The last lines of a crash may still be on their way.
            sleep(2)
            lines += log.take()
            raise Unusable('the process is gone' + crash(lines, None))
        if crash(lines, pid):
            sleep(2)
            lines += log.take()
            raise Unusable(f'it crashed{crash(lines, pid)}')
        # Asking for memory stops the app for a moment, so only while nothing is timed.
        counting = any(r['type'] == 'scene' and r['counted'] for r in recs[-4:])
        if counting or not any(r['type'] == 'start' and r['counting'] for r in recs) and recs:
            sample = meminfo(device.shell('dumpsys', 'meminfo', app.package))
            if sample:
                extra.append(sample)
        polled += 1
        if polled % 10 == 0:
            require_usable(device)
        if now() - t0 > timeout:
            raise Unusable(f'it did not finish in time ({timeout} s)')


def crash(lines, pid):
    mine = [x for x in lines if 'AndroidRuntime' in x and (pid is None or f'({pid.rjust(5)})' in x or re.search(rf'\(\s*{pid}\)', x))]
    return ': ' + ' '.join(x.partition('): ')[2] for x in mine[:4]) if mine else ''


# ---- devices, builds, runs --------------------------------------------------------------------------------------------


def slug(model):
    return re.sub(r'[^a-z0-9]+', '-', model.lower()).strip('-')


def next_number(out):
    return max([compare.number(p) for p in out.glob('run-*.jsonl')], default=0) + 1


def build_info(apk, built):
    root = compare.git(GALLERY, 'rev-parse', '--show-toplevel').strip()
    globs = compare.covered_globs(compare.load_toml(GALLERY / 'bench/budgets.toml'))
    status = compare.git(root, 'status', '--porcelain', '--untracked-files=all', '-z', '--', 'gallery-android').split('\0')
    return {
        'commit': compare.git(root, 'rev-parse', 'HEAD').strip(),
        'sources': compare.sources_digest(root, 'HEAD', globs),
        'dirty': any(compare.watched(line[3:], globs) for line in status if line),
        'built': built,
        'apk': hashlib.sha256(pathlib.Path(apk).read_bytes()).hexdigest(),
    }


def device_info(device):
    prop = lambda name: device.shell('getprop', name).strip()
    # No serial number: results are public.
    return {
        'type': 'device', 'v': 1, 'model': prop('ro.product.model'), 'soc': prop('ro.soc.model'), 'sdk': prop('ro.build.version.sdk'),
        'fingerprint': prop('ro.build.fingerprint'), 'compile': 'speed',
    }


def prepare(device, apk, app):
    # Some devices ask before installing, which nobody can answer on a locked screen.
    require_usable(device)
    device.install(apk)
    out = device.shell('cmd', 'package', 'compile', '-m', 'speed', '-f', app.package)
    if 'Success' not in out:
        raise Unusable(f'AOT compile: {out.strip()}')


def size_class(device):
    size, density = device.shell('wm', 'size'), device.shell('wm', 'density')
    w, h = map(int, re.findall(r'(\d+)x(\d+)', size)[-1])
    return 'tablet' if min(w, h) * 160 / int(re.findall(r'\d+', density)[-1]) >= 600 else 'phone'


def measure(serial, args, info, failures):
    device = Device(serial)
    about = {**device_info(device), 'class': size_class(device), **info}
    out = RESULTS / args.tag / slug(about['model'])
    out.mkdir(parents=True, exist_ok=True)
    say = lambda text: print(f"{about['class']:6} {text}", flush=True)
    try:
        prepare(device, args.apk, HOST)
        good, bad = 0, 0
        while good < args.runs:
            number = next_number(out)
            battery = re.search(r'level: (\d+)', device.shell('dumpsys', 'battery'))
            try:
                path = run_once(
                    device, HOST, out, number, {**about, 'battery': int(battery.group(1)) if battery else None, 'at': time.strftime('%FT%TZ', time.gmtime())},
                    dict(args.extra), args.only, uuid.uuid4().hex[:12])
            except Unusable as e:
                bad += 1
                failures.append(f'{serial} run {number}: {e}')
                say(f'RUN {number} IS NOT A RESULT: {e}')
                if bad > args.retries:
                    return
                continue
            good += 1
            say(f'run {number} of {args.tag}: {path.relative_to(GALLERY)}')
    except Exception as e:  # A thread that dies quietly would look like a device that passed.
        failures.append(f'{serial}: {e!r}' if not isinstance(e, Unusable) else f'{serial}: {e}')
        say(f'FAILED: {e}')


def main(argv):
    p = argparse.ArgumentParser(prog='bench.py', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument('tag')
    p.add_argument('serials', nargs='+')
    p.add_argument('--runs', type=int, default=3)
    p.add_argument('--retries', type=int, default=0, help='runs that may fail before a device is given up on')
    p.add_argument('--apk', type=pathlib.Path, help='an APK built earlier; compare.py ci accepts it only beside runs that built the same bytes')
    p.add_argument('--only', default='', help='only scenes with this in their name; compare.py ci does not accept the results')
    p.add_argument('--extra', action='append', default=[], type=lambda s: tuple(s.split('=', 1)), help='an intent extra, key=value')
    args = p.parse_args(argv)
    built = args.apk is None
    if built:
        subprocess.run([GALLERY / 'gradlew', '-p', GALLERY, '-q', HOST_TASK], check=True)
        args.apk = HOST_APK
    info = build_info(args.apk, built)
    failures = []
    threads = [threading.Thread(target=measure, args=(s, args, info, failures)) for s in args.serials]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    for f in failures:
        print(f'FAILED {f}', file=sys.stderr)
    return 1 if failures else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
