import argparse
import contextlib
import io
import json
import pathlib
import subprocess
import tempfile
import unittest
from unittest import mock

import samples
import bench

AWAKE = 'mWakefulness=Awake'
UNLOCKED = 'mScreenOn=true\n  mScreenLocked=false'


def log(records, run='r'):
    lines = []
    for k, r in enumerate(x for x in records if x['type'] in ('start', 'scene', 'wait', 'memory', 'end', 'interrupted', 'failed')):
        lines.append('I/gallery-bench( 77): J ' + json.dumps({**r, 'run': run, 'seq': k}))
    lines.insert(1, 'I/gallery-bench( 77): 1 fling days z2 120 fps')
    return lines


class ParsingTest(unittest.TestCase):
    def test_thermal_status_and_skin(self):
        text = ('Thermal Status: 2\nCached temperatures:\n\tTemperature{mValue=31.6, mType=3, mName=SKIN, mStatus=0}\n'
                '\tTemperature{mValue=46.0, mType=8, mName=socd, mStatus=6}\n')
        self.assertEqual((2, 31.6), bench.thermal(text))

    def test_the_temperature_now_not_the_one_remembered(self):
        text = ('Thermal Status: 0\nCached temperatures:\n\tTemperature{mValue=47.2, mType=3, mName=skin, mStatus=0}\n'
                'Current temperatures from HAL:\n\tTemperature{mValue=31.0, mType=3, mName=skin, mStatus=0}\n'
                'Temperature static thresholds from HAL:\n\tx{mValue=99.0, mType=3}\n')
        self.assertEqual((0, 31.0), bench.thermal(text))

    def test_thermal_output_nobody_understands_is_not_cool(self):
        with self.assertRaises(bench.Unusable):
            bench.thermal('Cannot find service thermalservice')

    def test_screen(self):
        self.assertIsNone(bench.screen_problem(AWAKE, UNLOCKED))
        self.assertIn('locked', bench.screen_problem(AWAKE, 'mScreenOn=true\nmScreenLocked=true'))
        self.assertIn('off', bench.screen_problem('mWakefulness=Dozing', UNLOCKED))
        self.assertIsNotNone(bench.screen_problem('', ''), 'output nobody understands is not unlocked')

    def test_meminfo_of_both_devices(self):
        samsung = '        TOTAL PSS:   646144            TOTAL RSS:   700000\n'
        xiaomi = samsung + '         Bitmap (nonmalloced):   903168 KB\n   Bitmap (nonmalloced):  12 903168\n'
        self.assertEqual(631, bench.meminfo(samsung)['pssMb'])
        self.assertEqual(631, bench.meminfo(xiaomi)['pssMb'])
        self.assertIsNone(bench.meminfo('No process found for: x'))


class ConditionsTest(unittest.TestCase):
    TABLET = {
        'dumpsys battery': 'AC powered: true\n  level: 71\n  temperature: 330\n',
        'dumpsys thermalservice': 'Thermal Status: 0\n\tTemperature{mValue=27.668, mType=3, mName=skin, mStatus=0}\n'
                                  '\tTemperature{mValue=47.2, mType=0, mName=CPU0, mStatus=0}\n\tTemperature{mValue=46.0, mType=0, mName=CPU1, mStatus=0}\n',
        'dumpsys display': 'x renderFrameRate 60.0\n    mActiveRenderFrameRate=120.00001\n',
        'settings get system screen_brightness': '227\n', 'settings get system screen_brightness_mode': '1\n',
        'cat /proc/loadavg': '3.88 5.88 6.20 2/6173 12529\n', 'cat /proc/meminfo': 'MemTotal: 5783912 kB\nMemAvailable:    2003116 kB\n',
    }

    def read(self, answers):
        device = FakeDevice([])
        device.shell = lambda *args: answers.get(' '.join(args), '')
        return bench.conditions(device, 'start')

    def test_what_could_explain_a_slower_session(self):
        self.assertEqual({
            'type': 'conditions', 'at': 'start', 'battery': 71, 'batteryC': 33.0, 'status': 0, 'skinC': 27.668, 'cpuC': 47.2, 'hz': 120.0,
            'brightness': 227, 'brightnessAuto': True, 'load': 3.88, 'memAvailableMb': 1956}, self.read(self.TABLET))

    def test_what_a_device_does_not_say_is_unknown_and_not_zero(self):
        self.assertEqual({'type', 'at'}, {k for k, v in self.read({}).items() if v is not None})


class VerifyTest(unittest.TestCase):
    def verify(self, records, **kw):
        return bench.problems(bench.records(log(records), 'r'), **kw)

    def test_a_whole_run_is_fine(self):
        self.assertEqual([], self.verify(samples.run()))

    def test_lines_of_another_run_are_not_ours(self):
        self.assertEqual([], bench.records(log(samples.run(), run='older'), 'r'))

    def test_nothing_at_all(self):
        self.assertIn('zero scenes', ' '.join(self.verify([])))

    def test_done_without_scenes_is_a_locked_screen(self):
        bare = [r for r in samples.run() if r['type'] != 'scene']
        self.assertIn('zero scenes', ' '.join(self.verify(bare)))

    def test_a_scene_without_frames(self):
        def change(s):
            if s['name'] == 'fling days' and s['pass'] == 2:
                s['frames'] = 0
        self.assertIn('2 fling days rendered nothing', ' '.join(self.verify(samples.run(change=change))))

    def test_a_planned_scene_that_never_ran(self):
        records = [r for r in samples.run() if not (r['type'] == 'scene' and r['name'] == 'open and back' and r['pass'] == 3)]
        self.assertIn('3 open and back did not run', ' '.join(self.verify(records)))

    def test_a_run_without_an_end(self):
        self.assertIn('did not finish', ' '.join(self.verify([r for r in samples.run() if r['type'] != 'end'])))

    def test_a_lost_line(self):
        lines = log(samples.run())
        del lines[4]
        self.assertIn('lost', ' '.join(bench.problems(bench.records(lines, 'r'))))

    def test_an_interruption(self):
        records = samples.run()
        records.insert(3, {'type': 'interrupted', 'why': 'a person touched the screen', 'scene': '1 fling days'})
        self.assertIn('a person touched the screen', ' '.join(self.verify(records)))

    def test_a_scene_that_threw(self):
        records = samples.run()
        records.insert(3, {'type': 'failed', 'error': 'boom', 'scene': '1 fling days'})
        self.assertIn('boom', ' '.join(self.verify(records)))

    def test_frames_the_platform_could_not_deliver(self):
        def change(s):
            s['dropped'] = 30
        self.assertIn('dropped', ' '.join(self.verify(samples.run(change=change))))


class FakeDevice:
    """Answers like adb. `script` are the log lines, handed out as the run polls."""

    def __init__(self, lines, **answers):
        self.lines, self.answers, self.calls = list(lines), answers, []
        self.serial = 'S'

    def shell(self, *args):
        text = ' '.join(args)
        self.calls.append(text)
        for key, value in self.answers.items():
            if key.replace('_', ' ') in text:
                return value(self) if callable(value) else value
        return {
            'dumpsys power': AWAKE, 'dumpsys deviceidle': UNLOCKED, 'dumpsys thermalservice': 'Thermal Status: 0\n',
            'dumpsys battery': 'level: 90\n', 'settings get global low_power': '0', 'pidof': '77',
            'dumpsys meminfo': 'TOTAL PSS: 512000 x', 'getprop': 'x',
        }.get(next((k for k in (
            'dumpsys power', 'dumpsys deviceidle', 'dumpsys thermalservice', 'dumpsys battery', 'settings get global low_power',
            'pidof', 'dumpsys meminfo', 'getprop') if text.startswith(k)), ''), '')

    def install(self, apk):
        self.calls.append(f'install {apk}')

    def log(self):
        return _Log(self)


class _Log:
    def __init__(self, device):
        self.device = device

    def __enter__(self):
        return self

    def __exit__(self, *_):
        pass

    def take(self):
        out, self.device.lines = self.device.lines[:5], self.device.lines[5:]
        return out


class RunTest(unittest.TestCase):
    def setUp(self):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.out = pathlib.Path(d.name)
        self.clock = 0.0

    def sleep(self, s):
        self.clock += s

    def run_once(self, device, number=1):
        return bench.run_once(
            device, bench.App('pkg', '.A'), self.out, number, {'type': 'device'}, extras={}, only='', run_id='r',
            sleep=self.sleep, now=lambda: self.clock, timeout=300)

    def test_a_good_run_is_written_whole(self):
        path = self.run_once(FakeDevice(log(samples.run())))
        records = [json.loads(x) for x in path.read_text().splitlines()]
        self.assertEqual('run-1.jsonl', path.name)
        self.assertEqual('device', records[0]['type'])
        self.assertEqual({'type': 'result', 'ok': True}, records[-1])
        self.assertEqual(6, sum(r['type'] == 'scene' for r in records))
        self.assertTrue(any(r['type'] == 'meminfo' and r['pssMb'] == 500 for r in records))
        self.assertEqual(['start', 'end'], [r['at'] for r in records if r['type'] == 'conditions'])
        self.assertTrue((self.out / 'run-1.txt').read_text().startswith('1 fling days'))

    def test_the_log_of_another_run_is_never_cleared(self):
        device = FakeDevice(log(samples.run()))
        self.run_once(device)
        self.assertFalse(any('logcat -c' in c for c in device.calls))

    def test_memory_is_only_asked_for_while_nothing_is_timed(self):
        timed = [r for r in samples.run() if r.get('pass') != 3 and r['type'] != 'end']
        device = FakeDevice(log(timed) + [''] * 100, pidof='')
        with self.assertRaises(bench.Unusable):
            self.run_once(device)
        self.assertFalse(any('dumpsys meminfo' in c for c in device.calls))

    def assertUnusable(self, device, text):
        with self.assertRaises(bench.Unusable) as e:
            self.run_once(device)
        self.assertIn(text, str(e.exception))
        self.assertFalse((self.out / 'run-1.jsonl').exists(), 'a bad run must not look like a result')
        self.assertTrue((self.out / 'run-1.failed.txt').exists())

    def test_a_locked_screen_before_the_run(self):
        device = FakeDevice(log(samples.run()), dumpsys_deviceidle='mScreenOn=true\nmScreenLocked=true')
        self.assertUnusable(device, 'locked')
        self.assertFalse(any('am start' in c for c in device.calls))

    def test_a_screen_that_locks_during_the_run(self):
        seen = []

        def idle(_):
            seen.append(1)
            return UNLOCKED if len(seen) < 2 else 'mScreenOn=true\nmScreenLocked=true'
        self.assertUnusable(FakeDevice(log(samples.run()), dumpsys_deviceidle=idle), 'locked')

    def test_zero_scenes(self):
        bare = [r for r in samples.run() if r['type'] in ('start', 'end')]
        self.assertUnusable(FakeDevice(log(bare)), 'zero scenes')

    def test_a_crash(self):
        lines = log(samples.run())[:4] + ['E/AndroidRuntime( 77): FATAL EXCEPTION: main', 'E/AndroidRuntime( 77): boom'] + [''] * 50
        self.assertUnusable(FakeDevice(lines), 'boom')

    def test_the_crash_of_another_app_is_not_ours(self):
        lines = log(samples.run())
        lines.insert(3, 'E/AndroidRuntime( 99): FATAL EXCEPTION: main')
        self.run_once(FakeDevice(lines))

    def test_a_process_that_is_gone(self):
        self.assertUnusable(FakeDevice(log(samples.run())[:4], pidof=''), 'gone')

    def test_throttling_during_the_run(self):
        seen = []

        def thermal(_):
            seen.append(1)
            return f'Thermal Status: {0 if len(seen) < 3 else 2}\n'
        self.assertUnusable(FakeDevice(log(samples.run()), dumpsys_thermalservice=thermal), 'thermal')

    def test_a_warm_device_is_waited_for_and_given_up_on(self):
        self.assertUnusable(FakeDevice(log(samples.run()), dumpsys_thermalservice='Thermal Status: 1\n'), 'cool')
        self.assertGreater(self.clock, 60)

    def test_battery_saver(self):
        self.assertUnusable(FakeDevice(log(samples.run()), settings_get='1'), 'battery saver')

    def test_a_hang_ends(self):
        self.assertUnusable(FakeDevice(log(samples.run())[:4]), 'in time')

    def test_failed_runs_are_not_overwritten_by_numbering(self):
        self.run_once(FakeDevice(log(samples.run())))
        self.assertEqual(2, bench.next_number(self.out))


class MeasureTest(unittest.TestCase):
    def measure(self, error, retries=0):
        failures = []
        args = argparse.Namespace(tag='t', runs=2, retries=retries, apk='x', extra=[], only='')
        with tempfile.TemporaryDirectory() as d, \
                mock.patch.object(bench, 'RESULTS', pathlib.Path(d)), mock.patch.object(bench, 'prepare', side_effect=error), \
                mock.patch.object(bench, 'device_info', return_value={'model': 'M'}), \
                mock.patch.object(bench, 'size_class', return_value='phone'), contextlib.redirect_stdout(io.StringIO()):
            bench.measure('S', args, {}, failures)
        return failures

    def test_nothing_is_installed_on_a_locked_device(self):
        device = FakeDevice([], dumpsys_deviceidle='mScreenOn=true\nmScreenLocked=true')
        with self.assertRaises(bench.Unusable):
            bench.prepare(device, 'x.apk', bench.HOST)
        self.assertFalse(any('install' in c for c in device.calls))

    def test_whatever_goes_wrong_on_a_device_is_a_failure(self):
        for error in (bench.Unusable('no'), subprocess.TimeoutExpired('adb', 3), KeyError('x')):
            self.assertEqual(1, len(self.measure(error)), error)


if __name__ == '__main__':
    unittest.main()
