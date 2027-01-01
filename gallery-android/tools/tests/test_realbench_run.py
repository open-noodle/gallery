import contextlib
import io
import json
import pathlib
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, str(pathlib.Path(__file__).parents[1] / 'realbench'))

import samples  # noqa: F401 (puts tools/ on the path)
import bench
import builds
import run
from test_bench import AWAKE, UNLOCKED

PASSED = 'INSTRUMENTATION_STATUS_CODE: 0\n\nOK (1 test)\n'


def benchmark_json(name):
    return json.dumps({'benchmarks': [{'name': name, 'metrics': {'timeMs': {'runs': [3.0, 1.0, 2.0]}}, 'sampledMetrics': {
        'frameDurationCpuMs': {'runs': [[-5.0, 10.0], [-4.0, -3.0], [-2.0, -1.0]]}}}]})


class FakeDevice:
    """Answers like adb, and remembers what it was asked."""

    forward = f'UsbFfs tcp:{run.library.PORT} tcp:{run.library.PORT}\n'

    def __init__(self, sha='built', **answers):
        self.sha, self.answers, self.calls = sha, answers, []

    def shell(self, *args):
        text = ' '.join(args)
        self.calls.append(f'shell {text}')
        for key, value in {
            'dumpsys power': AWAKE, 'dumpsys thermalservice': 'Thermal Status: 0\n', 'low_power': '0',
            'sha256sum': f'{self.sha}  /data/app/x/base.apk', 'pm path': 'package:/data/app/x/base.apk', 'am instrument': PASSED,
            'dumpsys package dexopt': f'  [{run.APP}]\n    path: x\n      arm64: [status=speed-profile] [reason=cmdline]\n',
            'first-sync.json': '{"syncMs": 40000, "peakPssMb": 300}', 'getprop': 'x', 'toybox nc': '{"res":"pong"}', **self.answers,
        }.items():
            if key in text:
                return value
        if 'dumpsys deviceidle' in text:
            return UNLOCKED
        if 'benchmarkData.json' in text:
            return benchmark_json('it')
        return ''

    def install(self, apk):
        self.calls.append(f'install {apk}')

    def adb(self, *args):
        self.calls.append(' '.join(args))
        return self.forward if args == ('reverse', '--list') else ''


class RunTest(unittest.TestCase):
    BUILD = builds.Build('v1', 'c0ffee', pathlib.Path('/builds/c0ffee.apk'), 'built')

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.out = pathlib.Path(folder.name) / '1-v1.json'
        patch = mock.patch.object(run.library, 'count', lambda: run.library.PHOTOS)
        patch.start()
        self.addCleanup(patch.stop)

    def measure(self, device, **more):
        with contextlib.redirect_stdout(io.StringIO()):
            run.measure(device, self.BUILD, self.out, traces=None, sleep=lambda s: None, **more)
        return json.loads(self.out.read_text())

    def test_every_journey_is_kept_with_what_was_measured(self):
        result = self.measure(FakeDevice())
        self.assertEqual('c0ffee', result['commit'])
        self.assertEqual(run.library.SEED, result['seed'])
        self.assertEqual({'firstSync', *run.JOURNEYS}, set(result['journeys']))
        self.assertEqual(40000, result['journeys']['firstSync']['syncMs'][0])

    def test_the_store_app_is_never_named(self):
        device = FakeDevice()
        self.measure(device)
        for call in device.calls:
            self.assertNotRegex(call, r'de\.opennoodle\.gallery(?!\.(preview|bench))')
        self.assertTrue(any('de.opennoodle.gallery.preview' in call for call in device.calls))

    def refused(self, device, why):
        with self.assertRaisesRegex(bench.Unusable, why):
            self.measure(device)
        self.assertFalse(self.out.exists())

    def test_another_apk_on_the_device_stops_the_run(self):
        device = FakeDevice(sha='another')
        self.refused(device, 'not the build')
        self.assertFalse([c for c in device.calls if 'am instrument' in c])

    def test_a_library_that_is_not_whole_is_refused(self):
        with mock.patch.object(run.library, 'count', lambda: 199_999):
            self.refused(FakeDevice(), '199999')

    def test_a_library_that_somebody_changed_during_the_run_is_no_result(self):
        counts = iter([run.library.PHOTOS])
        with mock.patch.object(run.library, 'count', lambda: next(counts, run.library.PHOTOS + 120)):
            self.refused(FakeDevice(), '200120')

    def test_what_is_installed_already_is_not_installed_again(self):
        device = FakeDevice()
        self.measure(device)
        self.assertFalse([call for call in device.calls if call.startswith('install')])

    def test_an_app_without_its_profile_is_not_measured(self):
        other = f'  [another]\n      arm64: [status=speed-profile]\n  [{run.APP}]\n    path: x\n      arm64: [status=verify]\n'
        self.refused(FakeDevice(**{'dumpsys package dexopt': other}), 'verify')

    def test_a_locked_screen_is_refused(self):
        self.refused(FakeDevice(**{'dumpsys deviceidle': 'mScreenOn=true\nmScreenLocked=true'}), 'locked')

    def test_a_journey_that_failed_is_no_result(self):
        self.refused(FakeDevice(**{'am instrument': 'java.lang.AssertionError: no viewer\nFAILURES!!!\nTests run: 1,  Failures: 1'}), 'no viewer')

    def test_a_run_that_failed_goes_on_from_what_it_had(self):
        with mock.patch.object(run, 'journey', side_effect=self.failing_at('place')):
            self.refused(FakeDevice(), 'place')
        partial = self.out.with_suffix('.partial')
        self.assertNotIn('place', json.loads(partial.read_text())['journeys'])
        ran, real = [], run.journey
        with mock.patch.object(run, 'journey', side_effect=lambda device, name, trial: (ran.append(name), real(device, name, trial))):
            result = self.measure(FakeDevice(), resume=partial)
        self.assertEqual(['firstSync', *run.JOURNEYS[run.JOURNEYS.index('place'):]], ran)
        self.assertEqual(['firstSync', *run.JOURNEYS], list(result['journeys']))
        self.assertEqual('place', result['resumedAt'])
        self.assertFalse(partial.exists())

    def test_only_the_same_build_and_library_go_on(self):
        partial = self.out.with_suffix('.partial')
        mine = {'commit': 'c0ffee', 'library': 2, 'image': 'i', 'driver': 'd', 'device': {'model': 'tablet'}}
        for other in ({'commit': 'another'}, {'library': 1}, {'image': 'j'}, {'driver': 'e'}, {'device': {'model': 'phone'}}, {'trial': True}):
            partial.write_text(json.dumps({**mine, **other, 'journeys': {}}))
            with self.subTest(other), self.assertRaisesRegex(SystemExit, next(iter(other))):
                run.library.earlier(partial, mine)
        partial.write_text(json.dumps({**mine, 'journeys': {}}))
        run.library.earlier(partial, mine)

    def test_a_device_that_lost_the_server_is_no_result(self):
        lost = FakeDevice()
        lost.forward = ''
        self.refused(lost, 'server')
        self.refused(FakeDevice(**{'toybox nc': ''}), 'server')

    def test_a_device_that_was_throttled_during_a_journey_is_no_result(self):
        said = iter(['Thermal Status: 0\n'] * 2)
        device, real = FakeDevice(), FakeDevice.shell
        with mock.patch.object(FakeDevice, 'shell', lambda self, *args: next(said, 'Thermal Status: 2\n') if 'thermalservice' in args else real(self, *args)):
            self.refused(device, 'throttled')

    def test_the_result_says_what_drove_the_app(self):
        self.assertRegex(self.measure(FakeDevice())['driver'], '^[0-9a-f]{12}$')

    def failing_at(self, broken):
        real = run.journey

        def journey(device, name, trial):
            if name == broken:
                raise bench.Unusable(name)
            real(device, name, trial)
        return journey

    def test_a_journey_that_was_skipped_is_no_result(self):
        self.refused(FakeDevice(**{'am instrument': 'INSTRUMENTATION_STATUS_CODE: -4\n\nOK (1 test)\n'}), 'skipped')


    def test_a_trial_takes_one_pass_and_says_so_in_its_result(self):
        device = FakeDevice()
        with contextlib.redirect_stdout(io.StringIO()):
            run.measure(device, self.BUILD, self.out, traces=None, trial=True, sleep=lambda s: None)
        self.assertTrue(json.loads(self.out.read_text())['trial'])
        self.assertTrue(all('iterations 1' in call for call in device.calls if 'am instrument' in call))
        self.assertNotIn('iterations', ' '.join(self.calls_of_a_full_run()))

    def calls_of_a_full_run(self):
        device = FakeDevice()
        self.measure(device)
        return device.calls


class SummaryTest(unittest.TestCase):
    def test_frames_are_told_for_each_pass(self):
        kept = run.summary(json.loads(benchmark_json('it')))
        self.assertEqual([3.0, 1.0, 2.0], kept['timeMs'])
        self.assertEqual([10.0, -3.0, -1.0], kept['frameDurationCpuMs:max'])


if __name__ == '__main__':
    unittest.main()
