#!/usr/bin/env python3
"""Measures builds of the real app over a large library, one after the other on one device.

  run.py SERIAL REF [REF...] [--traces FOLDER] [--trial] [--resume PARTIAL]

A REF is a tag or a commit, measured in the order given. Name one twice, first and last: the difference between its two measurements
is the noise that report.py holds the others to. Results go to bench/real-results/DATE/MODEL/N-REF.json.

It replaces the app `de.opennoodle.gallery.preview` on the device and everything in it, and never touches the store app. Plug the
device in, unlock it and leave it alone; about half an hour a build. A run that is disturbed ends with an error and leaves no result,
but a .partial that --resume goes on from.
"""
import argparse
import datetime
import hashlib
import json
import pathlib
import re
import subprocess
import sys
import tempfile
import time

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))

import bench
import builds
import library

APP = 'de.opennoodle.gallery.preview'
DRIVER = 'de.opennoodle.gallery.bench'
TEST = f'{DRIVER}.RealAppBenchmark'
OUT = f'/sdcard/Android/media/{DRIVER}/realbench'
RESULTS = builds.ANDROID / 'bench' / 'real-results'
JOURNEYS = ['coldStart', 'timelineFling', 'timelineScrub', 'photoAndDetails', 'searchFilter', 'searchName', 'map', 'place', 'people', 'album', 'space',
            'memories', 'libraryPages']
JOURNEY_LIMIT_S = 1200
THROTTLED = 2  # Android's moderate: 1 is said to change nothing a user notices
STEPS = builds.ANDROID / 'bench' / 'src' / 'main' / 'kotlin' / 'de' / 'opennoodle' / 'gallery' / 'bench'
TRIAL = ['-e', 'iterations', '1', '-e', 'androidx.benchmark.suppressErrors', 'EMULATOR']


class Device(bench.Device):
    def adb(self, *args):
        return self._adb(*args)

    def shell(self, *args):
        return self._adb('shell', *args, check=False, timeout=JOURNEY_LIMIT_S)


def percentile(values, part):
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, round(part * (len(ordered) - 1)))]


def summary(data):
    """One number a pass for every metric. How late frames were is LateFrames.kt's, not `frameOverrunMs`."""
    [measured] = data['benchmarks']
    kept = {name: metric['runs'] for name, metric in measured['metrics'].items()}
    for name, metric in measured.get('sampledMetrics', {}).items():
        if name == 'frameOverrunMs':
            continue
        for label, value in (('p50', lambda v: percentile(v, .5)), ('p99', lambda v: percentile(v, .99)), ('max', max)):
            kept[f'{name}:{label}'] = [round(value(frames), 2) for frames in metric['runs']]
    most = max(map(len, kept.values()))
    # Macrobenchmark now and then leaves one pass out of the totals: report.py says so. More is not a measurement.
    if short := [name for name, runs in kept.items() if len(runs) < most - 1]:
        raise bench.Unusable(f"passes are missing of {', '.join(short)}")
    return kept


def installed_hash(device, package=APP):
    path = device.shell('pm', 'path', package).strip().removeprefix('package:')
    return device.shell('sha256sum', path).split()[0] if path else None


def install(device, package, apk, sha256):
    """Only what is not there: some devices ask their owner every time."""
    if installed_hash(device, package) != sha256:
        device.adb('install', '-r', '-t', str(apk))


def require_server(device, when):
    """Asked from the device: without the server the app still scrolls, and faster, for it has no pictures to load."""
    # nc hangs up when it has nothing more to send: the answer needs a second.
    asked = f"(printf 'GET /api/server/ping HTTP/1.0\\r\\n\\r\\n'; sleep 1) | toybox nc -w 5 127.0.0.1 {library.PORT}"
    if f'tcp:{library.PORT} tcp:{library.PORT}' not in device.adb('reverse', '--list') or 'pong' not in device.shell(asked):
        raise bench.Unusable(f'the device did not reach the server {when}')


def journey(device, name, trial=False):
    """Runs one test of the driver in a folder of its own, and returns nothing unless it ran and passed."""
    device.shell('rm', '-rf', OUT)
    device.shell('mkdir', '-p', OUT)
    said = device.shell(
        # Shaders stay, as they do for a user: dropping them takes a message that Xiaomi's Android does not deliver.
        'am', 'instrument', '-w', '-r', '-e', 'androidx.benchmark.dropShaders.enable', 'false', '-e', 'realbench', str(library.PORT), '-e', 'additionalTestOutputDir', OUT,
        '-e', 'class', f'{TEST}#{name}', *(TRIAL if trial else []), f'{DRIVER}/androidx.test.runner.AndroidJUnitRunner')
    if 'STATUS_CODE: -4' in said or 'STATUS_CODE: -3' in said:
        raise bench.Unusable(f'{name} was skipped')
    if not re.search(r'^OK \(1 test\)', said, re.M):
        why = next((line for line in said.splitlines() if re.search(r'(Error|Exception)\b', line)), said.strip()[-500:])
        raise bench.Unusable(f'{name}: {why[:1500]}')
    require_server(device, f'after {name}')


def compile_with_profile(device):
    """As an installed app is after its first night: compiled by the profile it ships with. Macrobenchmark would ask a stopped app to
    unpack the profile, which Xiaomi's Android does not deliver; after the first sync the app is running."""
    device.shell('am', 'broadcast', '-a', 'androidx.profileinstaller.action.INSTALL_PROFILE', f'{APP}/androidx.profileinstaller.ProfileInstallReceiver')
    device.shell('sleep', '1')
    device.shell('cmd', 'package', 'compile', '-f', '-m', 'speed-profile', APP)
    _, _, about = device.shell('dumpsys', 'package', 'dexopt').partition(f'[{APP}]')
    status = re.search(r'\[status=([\w-]+)\]', about)
    if not status or status[1] != 'speed-profile':
        raise bench.Unusable(f'the app is not compiled with its profile: {status and status[1]}')


def measure(device, build, out, traces, trial=False, sleep=time.sleep, now=time.monotonic, resume=None):
    bench.require_usable(device)
    library.require_whole()
    device.adb('reverse', f'tcp:{library.PORT}', f'tcp:{library.PORT}')
    install(device, APP, build.apk, build.sha256)
    if installed_hash(device) != build.sha256:
        raise bench.Unusable(f'the app on the device is not the build of {build.ref}')

    result = {
        'ref': build.ref, 'commit': build.commit, 'sha256': build.sha256, 'image': library.IMAGE, 'photos': library.PHOTOS,
        'seed': library.SEED, 'library': library.VERSION,
        'driver': library.driver(*STEPS.glob('RealApp*.kt'), STEPS / 'LateFrames.kt', STEPS / 'Touch.kt'), 'device': bench.device_info(device), 'conditions': [bench.conditions(device, 'start')], 'journeys': {}}
    if trial:
        result['trial'] = True
    del result['device']['compile']  # not for speed here, but by its profile: compile_with_profile

    def measured(name):
        bench.cool(device, sleep, now)
        bench.require_usable(device)
        require_server(device, f'before {name}')
        print(f'{build.ref} {name}', flush=True)
        journey(device, name, trial)
        if name == 'firstSync':
            first = json.loads(device.shell('cat', f'{OUT}/first-sync.json'))
            kept = {metric: [value] for metric, value in first.items()}
            compile_with_profile(device)
        else:
            kept = summary(json.loads(device.shell('cat', f'{OUT}/{DRIVER}-benchmarkData.json')))
            if traces:
                device.adb('pull', OUT, str(traces / f'{out.stem}-{name}'))
        result['conditions'].append(after := bench.conditions(device, name))
        if (after['status'] or 0) >= THROTTLED:
            raise bench.Unusable(f"the device was throttled after {name}: thermal status {after['status']}")
        return kept

    earlier = resume and library.earlier(resume, result)
    if earlier:
        result['conditions'] = earlier['conditions'] + result['conditions']
    library.journeys(result, ['firstSync', *JOURNEYS], measured, out, earlier)
    library.require_whole()
    # The driver may not have measured another app than the one that was installed.
    if installed_hash(device) != build.sha256:
        raise bench.Unusable('the app was replaced during the run')
    library.keep(result, out)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('serial')
    parser.add_argument('refs', nargs='+', metavar='REF')
    parser.add_argument('--traces', type=pathlib.Path, help='keep the Perfetto traces here (large)')
    parser.add_argument('--trial', action='store_true', help='one pass of each, on an emulator too: whether it works, not how fast it is')
    parser.add_argument('--resume', type=pathlib.Path, metavar='PARTIAL', help='go on from what a run that failed had measured')
    args = parser.parse_args()
    if args.resume and len(args.refs) > 1:
        parser.error('--resume goes with one REF')
    device, held = Device(args.serial), library.hold()
    try:
        bench.require_usable(device)
        # All that needs this computer's processor comes before the first measurement.
        made = [builds.app(ref) for ref in args.refs]
        driver = builds.driver()
        install(device, DRIVER, driver, hashlib.sha256(driver.read_bytes()).hexdigest())
        kept = pathlib.Path(tempfile.mkdtemp(prefix='realbench-')) if args.trial else RESULTS
        folder = kept / datetime.date.today().isoformat() / bench.slug(device.shell('getprop', 'ro.product.model').strip())
        if args.traces:
            args.traces.mkdir(parents=True, exist_ok=True)
        for build in made:
            # The same server for each: as it was made, with nothing of the build before.
            library.up()
            out = args.resume.with_suffix('.json') if args.resume else folder / f'{len(list(folder.glob("*.json"))) + 1}-{build.ref[:11]}.json'
            measure(device, build, out, args.traces, args.trial, resume=args.resume)
        device.shell('pm', 'clear', APP)
        print(f'report.py {folder}')
    except (bench.Unusable, subprocess.SubprocessError) as problem:
        sys.exit(f'not a result: {problem}')


if __name__ == '__main__':
    main()
