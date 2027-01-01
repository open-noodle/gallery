#!/usr/bin/env python3
"""Measures builds of the real iOS app over the library that Android is measured with.

  ios.py DEVICE REF [REF...] [--trial] [--resume PARTIAL]

DEVICE is the UDID of an iPhone, an iPad or a simulator, a REF a tag or a commit. A simulator is only good for --trial, one pass of
each journey: whether it works, not how fast it is. Results go to gallery-ios/Bench/real-results/DATE/MODEL/N-REF.json.

It removes the app `de.opennoodle.gallery.preview` from the device with everything in it, and never touches the store app. The app is
the Release build, signed for development: one from TestFlight cannot be measured. Plug the device in, unlock it, turn auto-lock off
and leave it alone.

A device reaches the server over the local network, so for the run a door to it is open on this computer's Wi-Fi address. Before that
every account's password, which are all known, becomes a random one.
"""
import argparse
import asyncio
import contextlib
import datetime
import json
import os
import pathlib
import re
import secrets
import signal
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))

import builds
import library
from bench import Unusable, slug

APP = 'de.opennoodle.gallery.preview'
IOS = builds.ANDROID.parent / 'gallery-ios'
CACHE = builds.CACHE.parent / 'ios'
RESULTS = IOS / 'Bench' / 'real-results'
ACCOUNTS = ['alice@test.local', 'bob@test.local', 'carol@test.local']
DOOR_PORT = library.PORT + 1
JOURNEYS = [
    'FirstSync', 'ColdStart', 'TimelineFling', 'TimelineScrub', 'PhotoAndDetails', 'SearchFilter', 'SearchName', 'Map', 'Place', 'People', 'Album',
    'Space', 'Memories', 'LibraryPages']
UNRECORDED = {'FirstSync', 'ColdStart'}
STEPS = [IOS / 'Bench' / 'RealApp' / 'RealAppTests.swift', IOS / 'Bench' / 'Drive' / 'Drive.swift']
JOURNEY_LIMIT_S = 1200


# The server on the local network

def call(method, path, body, token=None):
    request = urllib.request.Request(
        f'http://127.0.0.1:{library.PORT}/api{path}', json.dumps(body).encode(), method=method,
        headers={'Content-Type': 'application/json', **({'Authorization': f'Bearer {token}'} if token else {})})
    with urllib.request.urlopen(request, timeout=30) as answer:
        return json.load(answer)


def change_password(email, new):
    token = call('POST', '/auth/login', {'email': email, 'password': library.PASSWORD})['accessToken']
    call('PUT', '/users/me', {'password': new}, token)


def refused(email):
    try:
        call('POST', '/auth/login', {'email': email, 'password': library.PASSWORD})
        return False
    except urllib.error.HTTPError as problem:
        return problem.code == 401


def lock_accounts():
    """Gives every account the same new random password and returns it, once none of them takes the known one."""
    new = secrets.token_hex(16)  # typed on the device's keyboard: only letters and digits
    for email in ACCOUNTS:
        change_password(email, new)
    for email in ACCOUNTS:
        if not refused(email):
            raise Unusable(f'{email} still takes the known password')
    return new


class Door:
    """The port it has, and when the server was asked something through it."""
    def __init__(self):
        self.number, self.heard = None, []


@contextlib.contextmanager
def door(host, port, to):
    """Passes connections to `host`:`port` on to this computer's `to`. Shut when the block ends, whatever ends it."""
    loop = asyncio.new_event_loop()
    opened = Door()

    async def pump(reader, writer, asks=False):
        try:
            while data := await reader.read(1 << 16):
                if asks:
                    opened.heard.append(time.time())
                writer.write(data)
                await writer.drain()
            if writer.can_write_eof():
                writer.write_eof()
        except (ConnectionError, OSError):
            writer.close()

    async def visit(reader, writer):
        try:
            inside, outside = await asyncio.open_connection('127.0.0.1', to)
        except OSError:
            writer.close()
            return
        try:
            await asyncio.gather(pump(reader, outside, asks=True), pump(inside, writer))
        except asyncio.CancelledError:
            pass  # the door is shut
        finally:
            for end in (writer, outside):
                end.close()

    async def shut(server):
        server.close()
        rest = asyncio.all_tasks() - {asyncio.current_task()}
        for task in rest:
            task.cancel()
        await asyncio.gather(*rest, return_exceptions=True)

    thread = threading.Thread(target=loop.run_forever, daemon=True)
    thread.start()
    server = None
    try:
        server = asyncio.run_coroutine_threadsafe(asyncio.start_server(visit, host, port), loop).result(10)
        opened.number = server.sockets[0].getsockname()[1]
        yield opened
    finally:
        if server:
            asyncio.run_coroutine_threadsafe(shut(server), loop).result(10)
        loop.call_soon_threadsafe(loop.stop)
        thread.join(10)


# The builds

def xcodebuild(log, *args, cwd=IOS, env=None):
    with open(log, 'w') as out:
        done = subprocess.run(['xcodebuild', *args], cwd=cwd, env={**os.environ, **(env or {})}, stdout=out, stderr=subprocess.STDOUT, timeout=JOURNEY_LIMIT_S)
    if done.returncode:
        text = log.read_text(errors='replace')
        why = next((line for line in text.splitlines() if 'error:' in line), text[-500:])
        raise Unusable(f'xcodebuild: {why[:1500]} ({log})')


def build_number(commit):
    """Of its own for every commit, so that the device can be asked which one it has."""
    return str(int(commit[:7], 16) + 1)


def app(ref, simulated):
    commit = builds.commit_of(ref)
    home = CACHE / commit
    data = home / ('dd-sim' if simulated else 'dd')
    products = 'Release-iphonesimulator' if simulated else 'Release-iphoneos'
    bundle, done = data / 'Build' / 'Products' / products / 'GalleryPreview.app', data / 'realbench-numbered'
    if not done.exists():
        source = home / 'src' / 'gallery-ios'
        if not source.exists():
            home.mkdir(parents=True, exist_ok=True)
            with tempfile.TemporaryDirectory(dir=home) as partial:
                builds.export(commit, partial)
                os.rename(partial, home / 'src')
                os.mkdir(partial)  # for its own removal
        for tool in ('openapi', 'strings', 'fetch-sqlite'):
            subprocess.run(['node', f'tools/{tool}.mjs'], cwd=source, check=True, stdout=subprocess.DEVNULL)
        subprocess.run(['xcodegen', '-q'], cwd=source, check=True)
        xcodebuild(
            home / f'{data.name}.log', '-project', 'GalleryPreview.xcodeproj', '-scheme', 'GalleryPreview', '-configuration', 'Release',
            '-destination', f"generic/platform=iOS{' Simulator' if simulated else ''}", '-derivedDataPath', str(data),
            f'MARKETING_VERSION={builds.version_name(ref)}', f'CURRENT_PROJECT_VERSION={build_number(commit)}', *(['ARCHS=arm64'] if simulated else ['-allowProvisioningUpdates']), 'build', cwd=source)
        done.touch()
    return commit, bundle


def driver(simulated):
    # One for each server: a run beside this one would lose its driver to a new build.
    data = IOS / 'build' / f"realapp{'-sim' if simulated else ''}{library.SERVER if library.SERVER > 1 else ''}"
    data.parent.mkdir(exist_ok=True)
    subprocess.run(['xcodegen', '-q'], cwd=IOS, check=True)
    xcodebuild(
        data.with_suffix('.log'), '-project', 'GalleryPreview.xcodeproj', '-scheme', 'RealAppDrive', '-destination',
        f"generic/platform=iOS{' Simulator' if simulated else ''}", '-derivedDataPath', str(data),
        *(['ARCHS=arm64'] if simulated else ['-allowProvisioningUpdates']), 'build-for-testing')
    [made] = (data / 'Build' / 'Products').glob('RealAppDrive_*.xctestrun')
    return made


# The device

def about(udid):
    with tempfile.NamedTemporaryFile(suffix='.json') as out:
        subprocess.run(['xcrun', 'devicectl', 'list', 'devices', '--json-output', out.name], check=True, stdout=subprocess.DEVNULL)
        devices = json.load(out)['result']['devices']
    for device in devices:
        hardware = device.get('hardwareProperties', {})
        if hardware.get('udid') == udid:
            return {
                'model': hardware.get('marketingName'), 'product': hardware.get('productType'), 'simulated': hardware.get('reality') == 'simulated',
                'system': device.get('deviceProperties', {}).get('osVersionNumber')}
    raise Unusable('no such device')


def replace_app(udid, bundle, simulated):
    if simulated:
        subprocess.run(['xcrun', 'simctl', 'uninstall', udid, APP], check=True)
        subprocess.run(['xcrun', 'simctl', 'install', udid, str(bundle)], check=True)
        return
    control = ['xcrun', 'devicectl', 'device']
    # It may not be there; that it is gone is what the install and the sign-in show.
    subprocess.run([*control, 'uninstall', 'app', '--device', udid, APP], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    subprocess.run([*control, 'install', 'app', '--device', udid, str(bundle)], check=True, stdout=subprocess.DEVNULL)


def require_installed(udid, commit, simulated):
    if simulated:
        return
    with tempfile.NamedTemporaryFile(suffix='.json') as out:
        subprocess.run(['xcrun', 'devicectl', 'device', 'info', 'apps', '--device', udid, '--bundle-id', APP, '--json-output', out.name],
                       check=True, stdout=subprocess.DEVNULL)
        apps = json.load(out)['result']['apps']
    if [a.get('bundleVersion') for a in apps] != [build_number(commit)]:
        raise Unusable(f'the app on the device is not the build of {commit}')


def require_heard(passes, heard, began):
    """The app starts anew for each pass and asks the server then. One that cannot reach it still scrolls, and faster: no pictures to load."""
    for start, end in passes or [[began, float('inf')]]:
        if not any(began <= at <= end for at in heard):
            raise Unusable('the device did not reach the server in every pass')
        began = end


def require_seen(journeys):
    """Not one in a whole run is Instruments not seeing them, as after a change in Xcode, rather than a perfect app."""
    if not any(any(kept['lateFrames']['values']) for kept in journeys.values() if 'lateFrames' in kept):
        raise Unusable('Instruments saw not one late frame in the whole run')


def summary(tests, timed):
    """Every pass of every metric. XCTest leaves its first pass out; what the driver timed itself has it apart."""
    kept = {
        metric.get('identifier') or metric['displayName']: {'unit': metric['unitOfMeasurement'], 'values': metric['measurements']}
        for test in tests for run in test['testRuns'] for metric in run['metrics']}
    for name, values in timed.items():
        if isinstance(values, list):
            kept[name] = {'unit': 'ms', 'values': values[1:], 'first': values[0]}
        else:
            kept[name] = {'unit': 'ms', 'values': [values]}
    if not kept:
        raise Unusable('nothing was measured')
    return kept


def hitches(table, began):
    """The app's rows of Instruments' table of hitches: when, in seconds since 1970, and how many ms a frame came late."""
    known, found = {}, []
    root = xml.etree.ElementTree.fromstring(table)
    if root.find('.//schema[@name="hitches"]') is None:
        raise Unusable('the recording has no table of hitches')
    for row in root.iter('row'):
        cells = {}
        for cell in row:
            if 'id' in cell.attrib:
                known[cell.attrib['id']] = cell
            cells[cell.tag] = known.get(cell.attrib.get('ref'), cell)
        if cells.get('process') is not None and cells['process'].get('fmt', '').startswith('GalleryPreview '):
            found.append((began + int(cells['start-time'].text) / 1e9, int(cells['duration'].text) / 1e6))
    return found


def late(passes, found, began, ended):
    """What of `found` lies in each pass but the first, which XCTest does not count either."""
    each = []
    for start, end in passes[1:]:
        if start < began or end > ended:
            raise Unusable('a pass was not recorded whole')
        each.append((end - start, [ms for at, ms in found if start <= at <= end]))
    return {
        'lateFrames': {'unit': 'frames', 'values': [len(ms) for _, ms in each]},
        'lateMsPerS': {'unit': 'ms per s', 'values': [round(sum(ms) / seconds, 3) for seconds, ms in each]},
        'latestFrameMs': {'unit': 'ms', 'values': [round(max(ms, default=0), 3) for _, ms in each]}}


@contextlib.contextmanager
def recording(udid, trace):
    """Instruments beside a journey. XCTHitchMetric says 0 for the app of another target, also where Instruments sees hitches."""
    with open(trace.with_suffix('.xctrace.log'), 'w') as log:
        process = subprocess.Popen(
            ['xcrun', 'xctrace', 'record', '--instrument', 'Hitches', '--device', udid, '--all-processes', '--time-limit', f'{JOURNEY_LIMIT_S}s',
             '--no-prompt', '--output', str(trace)], stdout=log, stderr=subprocess.STDOUT)
        try:
            for _ in range(60):
                time.sleep(1)
                if process.poll() is not None or 'Ctrl-C to stop' in pathlib.Path(log.name).read_text():
                    break
            if process.poll() is not None:
                raise Unusable(f'Instruments did not start ({log.name})')
            time.sleep(3)
            yield
        finally:
            if process.poll() is None:
                process.send_signal(signal.SIGINT)
            process.wait(300)


def recorded(trace):
    """(hitches, began, ended) of a recording."""
    def export(*what):
        return subprocess.check_output(['xcrun', 'xctrace', 'export', '--input', str(trace), *what], text=True, stderr=subprocess.DEVNULL)

    about = export('--toc')
    began, ended = (datetime.datetime.fromisoformat(re.search(f'<{name}>(.*?)</', about)[1]).timestamp() for name in ('start-date', 'end-date'))
    return hitches(export('--xpath', '/trace-toc/run/data/table[@schema="hitches"]'), began), began, ended


def journey(udid, made, name, folder, env, heard, simulated=False):
    """(what was measured, the device's state) of one test of the driver, on a device with Instruments beside it."""
    began = time.time()
    if simulated or name in UNRECORDED:
        kept, passes, state = drive(udid, made, name, folder, env)
        require_heard(passes, heard, began)
        return kept, state
    trace = folder / f'{name}.trace'
    with recording(udid, trace):
        kept, passes, state = drive(udid, made, name, folder, env)
    require_heard(passes, heard, began)
    return kept | late(passes, *recorded(trace)), state


def drive(udid, made, name, folder, env):
    bundle = folder / f'{name}.xcresult'
    xcodebuild(
        folder / f'{name}.log', 'test-without-building', '-xctestrun', str(made), '-destination', f'id={udid}', '-resultBundlePath', str(bundle),
        f'-only-testing:RealAppDrive/RealAppTests/test{name}', env={f'TEST_RUNNER_REALBENCH_{key}': value for key, value in env.items()})
    tool = ['xcrun', 'xcresulttool']
    result = json.loads(subprocess.check_output([*tool, 'get', 'test-results', 'summary', '--path', str(bundle)]))
    if result.get('passedTests') != 1:
        raise Unusable(f"{name} did not run: {result.get('result')}")
    if not library.ping():
        raise Unusable(f'the server was gone after {name}')
    metrics = json.loads(subprocess.check_output([*tool, 'get', 'test-results', 'metrics', '--path', str(bundle)]))
    kept = folder / f'{name}-attachments'
    subprocess.run([*tool, 'export', 'attachments', '--path', str(bundle), '--output-path', str(kept)], check=True, stdout=subprocess.DEVNULL)
    timed = {}
    for test in json.loads((kept / 'manifest.json').read_text()):
        for attachment in test['attachments']:
            if re.match('realbench', attachment.get('suggestedHumanReadableName', '')):
                timed.update(json.loads((kept / attachment['exportedFileName']).read_text()))
    passes, state = timed.pop('passes', []), timed.pop('state', None)
    return summary(metrics, timed), passes, state


def measure(udid, device, ref, commit, bundle, made, out, folder, env, heard, resume=None):
    result = {
        'ref': ref, 'commit': commit, 'image': library.IMAGE, 'photos': library.PHOTOS, 'seed': library.SEED, 'library': library.VERSION,
        'driver': library.driver(*STEPS), 'device': device, 'load': [os.getloadavg()[0]], 'states': [], 'journeys': {}}
    if 'PASSES' in env:
        result['trial'] = True

    def measured(name):
        print(f'{ref} {name}', flush=True)
        kept, state = journey(udid, made, name, folder, env, heard, device['simulated'])
        result['states'].append({'at': name, **(state or {})})
        result['load'].append(round(os.getloadavg()[0], 2))
        return kept

    earlier = resume and library.earlier(resume, result)
    if earlier:
        for key in ('load', 'states'):
            result[key] = earlier[key] + result[key]
    replace_app(udid, bundle, device['simulated'])
    require_installed(udid, commit, device['simulated'])
    library.journeys(result, JOURNEYS, measured, out, earlier)
    # Another session may have put its own build there meanwhile, or its own photos on the server.
    library.require_whole()
    require_installed(udid, commit, device['simulated'])
    if not device['simulated']:
        require_seen(result['journeys'])
    library.keep(result, out)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('device')
    parser.add_argument('refs', nargs='+', metavar='REF')
    parser.add_argument('--trial', action='store_true')
    parser.add_argument('--resume', type=pathlib.Path, metavar='PARTIAL', help='go on from what a run that failed had measured')
    args = parser.parse_args()
    if args.resume and len(args.refs) > 1:
        parser.error('--resume goes with one REF')
    held = library.hold()
    try:
        device = about(args.device)
        if device['simulated'] and not args.trial:
            raise Unusable('a simulator says nothing about speed: --trial')
        # All that needs this computer's processor comes before the first measurement.
        apps = [(ref, *app(ref, device['simulated'])) for ref in args.refs]
        made = driver(device['simulated'])
        scratch = pathlib.Path(tempfile.mkdtemp(prefix='realbench-ios-'))
        print(f'logs in {scratch}', flush=True)
        folder = (scratch if args.trial else RESULTS) / datetime.date.today().isoformat() / slug(device['model'])
        passes = {'PASSES': '1'} if args.trial else {}
        host = '127.0.0.1' if device['simulated'] else subprocess.check_output(['ipconfig', 'getifaddr', 'en0'], text=True).strip()
        try:
            for number, (ref, commit, bundle) in enumerate(apps, 1):
                library.up()
                password = lock_accounts()
                logs = scratch / str(number)
                logs.mkdir()
                out = args.resume.with_suffix('.json') if args.resume else folder / f'{len(list(folder.glob("*.json"))) + 1}-{ref[:11]}.json'
                with door(host, DOOR_PORT, library.PORT) as port:
                    measure(args.device, device, ref, commit, bundle, made, out, logs, {
                        'URL': f'http://{host}:{port.number}', 'EMAIL': library.EMAIL, 'PASSWORD': password, **passes}, port.heard, args.resume)
        finally:
            library.testserver('down')
        print(folder)
    except (Unusable, subprocess.SubprocessError, urllib.error.URLError) as problem:
        sys.exit(f'not a result: {problem}')


if __name__ == '__main__':
    main()
