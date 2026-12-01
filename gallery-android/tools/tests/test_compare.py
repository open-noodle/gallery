import contextlib
import io
import pathlib
import random
import subprocess
import tempfile
import unittest

import samples
import compare

BUDGETS = '''
[gate]
baseline = "base"
[ci]
watch = ["ui/timeline/src/main/**", "core/db/src/main/**"]
[kinds.grid]
gap = 50
over33 = 1.0
stalls = 0
objects = 0
[kinds.transition]
gap = 33
over33 = 1.0
stalls = 0
objects = 0
[phone]
pss = 600
[tablet]
pss = 800
[phone.scenes."fling years"]
over33 = 5.1
[floors]
gap = 8.4
over33 = 0.5
total = 1.0
ui = 0.5
issue = 0.5
pss = 25
wait = 100
'''
NOISE = '''
tag = "noise"
[phone."fling days"]
gap = 10.0
'''


class Base(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.bench = pathlib.Path(self.dir.name)
        self.results = self.bench / 'results'
        (self.bench / 'budgets.toml').write_text(BUDGETS)
        (self.bench / 'noise.toml').write_text(NOISE)
        samples.both(self.results, 'base')

    def check(self, *args):
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
            code = compare.main(['--bench', str(self.bench), 'check', *args])
        return code, out.getvalue()

    def edit(self, name, number=None, **values):
        def change(s):
            if s['name'] == name and (number is None or s['pass'] == number):
                s.update(values)
        return change


class CheckTest(Base):
    def test_the_same_numbers_pass(self):
        samples.both(self.results, 'new')
        code, text = self.check('new')
        self.assertEqual(0, code, text)
        self.assertIn('fling days', text)
        self.assertIn('PASS', text)

    def test_a_slowed_sample_fails_and_says_where(self):
        samples.both(self.results, 'new', change=self.edit('fling days', ui=[0.7, 12.6, 15.0]))
        code, text = self.check('new')
        self.assertEqual(1, code, text)
        self.assertRegex(text, r'FAIL.*fling days.*ui')

    def test_a_scene_that_is_gone_fails(self):
        samples.both(self.results, 'new', scenes={'fling days': 'grid'})
        code, text = self.check('new')
        self.assertEqual(1, code)
        self.assertRegex(text, r'FAIL.*open and back.*missing')

    def test_a_scene_gone_from_one_run_fails(self):
        samples.both(self.results, 'new')
        samples.write(self.results, 'new', 'sm-a526u1', [
            samples.run(), samples.run(), samples.run(scenes={'fling days': 'grid'})])
        code, text = self.check('new')
        self.assertEqual(1, code)
        self.assertRegex(text, r'FAIL.*open and back.*missing')

    def test_a_device_without_results_fails(self):
        samples.write(self.results, 'new', 'sm-a526u1', [samples.run()] * 3)
        code, text = self.check('new')
        self.assertEqual(1, code)
        self.assertRegex(text, r'FAIL.*tablet')

    def test_one_device_can_be_looked_at_alone(self):
        samples.write(self.results, 'new', 'sm-a526u1', [samples.run()] * 3)
        self.assertEqual(0, self.check('new', '--only', 'phone')[0])
        self.assertEqual(1, self.check('new', '--only', 'tablet')[0])

    def test_two_runs_are_not_three(self):
        samples.both(self.results, 'new', n=2)
        code, text = self.check('new')
        self.assertEqual(1, code)
        self.assertRegex(text, r'FAIL.*2 runs')

    def test_the_median_of_three_forgives_one_bad_run(self):
        samples.both(self.results, 'new')
        bad = samples.run(change=self.edit('fling days', gap=300.0, over33=100))
        samples.write(self.results, 'new', 'sm-a526u1', [samples.run(), bad, samples.run()])
        self.assertEqual(0, self.check('new')[0])
        samples.write(self.results, 'new', 'sm-a526u1', [bad, bad, samples.run()])
        self.assertEqual(1, self.check('new')[0])

    def test_the_worse_pass_counts(self):
        samples.both(self.results, 'new', change=self.edit('fling days', 2, gap=60.0))
        code, text = self.check('new')
        self.assertEqual(1, code)
        self.assertRegex(text, r'FAIL.*fling days.*gap')

    def test_the_counting_pass_says_nothing_about_time(self):
        samples.both(self.results, 'new', change=self.edit('fling days', 3, gap=600.0, over33=400, stalls=[{'ms': 200}]))
        self.assertEqual(0, self.check('new')[0])

    def test_a_missed_budget_fails_even_when_the_baseline_missed_it_too(self):
        samples.both(self.results, 'base', change=self.edit('open and back', gap=42.0))
        samples.both(self.results, 'new', change=self.edit('open and back', gap=42.0))
        code, text = self.check('new')
        self.assertEqual(1, code)
        self.assertRegex(text, r'FAIL.*open and back.*gap.*budget')

    def test_a_budget_is_a_limit_not_a_target(self):
        samples.both(self.results, 'base', change=self.edit('fling days', gap=50.0, over33=4))
        samples.both(self.results, 'new', change=self.edit('fling days', gap=50.0, over33=4))
        self.assertEqual(0, self.check('new')[0])
        samples.both(self.results, 'new', change=self.edit('fling days', over33=5))
        self.assertEqual(1, self.check('new')[0], 'under 1%, so 1% is a miss')

    def test_four_frames_at_120_hz_are_33_ms(self):
        for gap, code in ((33.36, 0), (41.7, 1)):
            samples.both(self.results, 'base', change=self.edit('open and back', gap=gap))
            samples.both(self.results, 'new', change=self.edit('open and back', gap=gap))
            self.assertEqual(code, self.check('new')[0], gap)

    def test_a_scene_budget_replaces_that_number_of_its_kind(self):
        scenes = {**samples.SCENES, 'fling years': 'grid'}
        change = self.edit('fling years', over33=20, total=[9.0, 12.0, 20.0])
        samples.write(self.results, 'base', 'sm-a526u1', [samples.run(scenes=scenes, change=change)] * 3)
        samples.write(self.results, 'base', '25099rp13g', [samples.run('25099rp13g', scenes=scenes, change=change)] * 3)
        samples.both(self.results, 'new', scenes=scenes, change=change)
        code, text = self.check('new')
        self.assertEqual(1, code)
        self.assertRegex(text, r'FAIL tablet.*fling years.*over33.*budget')
        self.assertNotRegex(text, r'FAIL phone')

    def test_a_kind_without_a_budget_is_refused(self):
        samples.both(self.results, 'new', scenes={'fling days': 'grid', 'open and back': 'surprise'})
        code, text = self.check('new')
        self.assertEqual(2, code, text)
        self.assertIn('surprise', text)

    def test_worse_within_the_noise_passes_and_beyond_it_fails(self):
        for gap, code in ((26.0, 0), (28.0, 1)):
            samples.both(self.results, 'new', change=self.edit('fling days', gap=gap))
            # The phone's noise is 10 ms, the tablet has only the floor of 8.4.
            samples.write(self.results, 'new', '25099rp13g', [samples.run('25099rp13g')] * 3)
            self.assertEqual(code, self.check('new')[0], gap)

    def test_without_measured_noise_the_floor_decides(self):
        for gap, code in ((25.0, 0), (25.5, 1)):
            samples.both(self.results, 'new')
            samples.write(self.results, 'new', '25099rp13g', [
                samples.run('25099rp13g', change=self.edit('fling days', gap=gap))] * 3)
            self.assertEqual(code, self.check('new')[0], gap)

    def test_stalls_and_allocations(self):
        samples.both(self.results, 'new', change=self.edit('fling days', 1, stalls=[{'ms': 150, 'stack': 'x'}]))
        code, text = self.check('new')
        self.assertEqual(1, code)
        self.assertRegex(text, r'FAIL.*fling days.*stalls')
        samples.both(self.results, 'new', change=self.edit(
            'fling days', 3, drawing={'frames': 400, 'objects': 400, 'bytes': 1, 'worst': 1}))
        code, text = self.check('new')
        self.assertEqual(1, code)
        self.assertRegex(text, r'FAIL.*fling days.*objects')

    def test_a_known_miss_is_shown_every_time_and_still_may_not_get_worse(self):
        known = BUDGETS + '[phone.known."fling days"]\nuntil = "slice 13"\ngap = 70\n'
        (self.bench / 'budgets.toml').write_text(known)
        for slug in samples.DEVICES:
            samples.write(self.results, 'base', slug, [samples.run(slug, change=self.edit('fling days', gap=60.0))] * 3)
        for gap, code in ((60.0, 0), (72.0, 1)):
            samples.both(self.results, 'new')
            samples.write(self.results, 'new', 'sm-a526u1', [samples.run(change=self.edit('fling days', gap=gap))] * 3)
            got, text = self.check('new')
            self.assertEqual(code, got, text)
            self.assertRegex(text, r'FAIL phone' if code else r'KNOWN MISS phone.*fling days.*gap.*budget 50.*slice 13')
        # The noise of 10 ms allows 70, and the tablet knows no miss.
        samples.both(self.results, 'new', change=self.edit('fling days', gap=60.0))
        code, text = self.check('new')
        self.assertEqual(1, code)
        self.assertRegex(text, r'FAIL tablet.*fling days.*budget')

    def test_a_known_miss_of_one_number_excuses_no_other(self):
        (self.bench / 'budgets.toml').write_text(BUDGETS + '[phone.known."fling days"]\nuntil = "slice 13"\ngap = 70\n')
        samples.both(self.results, 'new', change=self.edit('fling days', 1, stalls=[{'ms': 150, 'stack': 'x'}]))
        self.assertEqual(1, self.check('new')[0])

    def test_memory(self):
        samples.both(self.results, 'base', pss=590)
        samples.both(self.results, 'new', pss=610)
        code, text = self.check('new')
        self.assertEqual(1, code)
        self.assertRegex(text, r'FAIL phone.*pss.*budget')
        self.assertNotRegex(text, r'FAIL tablet')

    def test_a_wait_that_gave_up_fails(self):
        samples.both(self.results, 'new')
        bad = samples.run()
        for r in bad:
            if r['type'] == 'wait':
                r.update(ms=8000, timedOut=True)
        samples.write(self.results, 'new', 'sm-a526u1', [bad] * 3)
        code, text = self.check('new')
        self.assertEqual(1, code)
        self.assertRegex(text, r'FAIL.*screen full.*gave up')

    def test_a_run_that_did_not_finish_is_not_compared(self):
        samples.both(self.results, 'new')
        bad = [r for r in samples.run() if r['type'] != 'result']
        samples.write(self.results, 'new', 'sm-a526u1', [samples.run(), samples.run(), bad])
        code, text = self.check('new')
        self.assertEqual(1, code)
        self.assertIn('run-3', text)

    def test_another_screen_cannot_be_compared(self):
        samples.both(self.results, 'new')
        other = samples.run()
        other[1]['facts']['window'] = '2400x1080'
        samples.write(self.results, 'new', 'sm-a526u1', [other] * 3)
        code, text = self.check('new')
        self.assertEqual(1, code)
        self.assertIn('2400x1080', text)

    def test_a_debuggable_build_is_not_a_measurement(self):
        samples.both(self.results, 'new')
        other = samples.run()
        other[1]['facts']['debuggable'] = 'true'
        samples.write(self.results, 'new', 'sm-a526u1', [other] * 3)
        self.assertEqual(1, self.check('new')[0])

    def test_a_new_scene_has_only_its_budget(self):
        samples.both(self.results, 'new', scenes={**samples.SCENES, 'zoom': 'grid'})
        code, text = self.check('new')
        self.assertEqual(0, code, text)
        self.assertRegex(text, r'zoom.*new')

    def test_a_tag_nobody_measured(self):
        self.assertEqual(2, self.check('nothing')[0])

    def test_a_baseline_without_results_is_an_error_not_a_pass(self):
        samples.both(self.results, 'new')
        self.assertEqual(2, self.check('new', '--baseline', 'gone')[0])


class NoiseTest(Base):
    def make(self, spread):
        rng = random.Random(1)
        for slug in samples.DEVICES:
            runs = []
            for _ in range(10):
                gap = 17 + rng.random() * spread
                runs.append(samples.run(slug, change=self.edit('fling days', gap=gap)))
            samples.write(self.results, 'ten', slug, runs)
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
            self.assertEqual(0, compare.main(['--bench', str(self.bench), 'noise', 'ten']), out.getvalue())
        return compare.load_toml(self.bench / 'noise.toml'), out.getvalue()

    def test_a_steady_metric_has_no_noise_and_a_restless_one_has_its_spread(self):
        noise, text = self.make(20)
        self.assertEqual(0, noise['phone']['open and back']['gap'])
        self.assertTrue(4 < noise['phone']['fling days']['gap'] < 20, noise['phone']['fling days'])
        self.assertEqual('ten', noise['tag'])
        self.assertEqual(10, noise['runs'])
        self.assertIn('fling days', text)

    def test_any_three_of_the_ten_runs_pass_against_all_ten(self):
        self.make(20)
        for slug in samples.DEVICES:
            d = self.results / 'ten' / slug
            files = sorted(d.iterdir())
            e = self.results / 'three' / slug
            e.mkdir(parents=True)
            for k, f in enumerate(files[4:7], 1):
                (e / f'run-{k}.jsonl').write_text(f.read_text())
        code, text = self.check('three', '--baseline', 'ten')
        self.assertEqual(0, code, text)

    def test_three_runs_are_too_few_to_know_the_noise(self):
        samples.both(self.results, 'few', n=3)
        with contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(2, compare.main(['--bench', str(self.bench), 'noise', 'few']))


class CiTest(Base):
    """A branch in a real repository."""

    def setUp(self):
        super().setUp()
        self.repo = pathlib.Path(self.dir.name)
        self.git('init', '-q', '-b', 'main')
        self.put('gallery-android/ui/timeline/src/main/Grid.kt', '1')
        self.put('gallery-android/README.md', 'x')
        self.bench = self.repo / 'gallery-android/bench'
        self.results = self.bench / 'results'
        self.bench.mkdir(parents=True, exist_ok=True)
        (self.bench / 'budgets.toml').write_text(BUDGETS)
        (self.bench / 'noise.toml').write_text(NOISE)
        samples.both(self.results, 'base', sources='old')
        self.commit()
        self.git('checkout', '-q', '-b', 'work')

    def git(self, *args):
        return subprocess.run(
            ['git', '-c', 'user.name=t', '-c', 'user.email=t@t', '-c', 'commit.gpgsign=false', *args], cwd=self.repo, check=True,
            capture_output=True, text=True).stdout.strip()

    def put(self, path, text):
        p = self.repo / path
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(text)

    def commit(self):
        self.git('add', '-A')
        self.git('commit', '-q', '-m', 'x')

    def digest(self):
        return compare.sources_digest(self.repo, 'HEAD', ['ui/timeline/src/main/**', 'core/db/src/main/**'])

    def ci(self):
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
            code = compare.main(['--bench', str(self.bench), 'ci', '--base', 'main'])
        return code, out.getvalue()

    def slow(self):
        self.put('gallery-android/ui/timeline/src/main/Grid.kt', '2')
        self.commit()

    def measure(self, tag='new', **kw):
        samples.both(self.results, tag, sources=kw.pop('sources', self.digest()), **kw)
        self.commit()

    def test_a_branch_that_draws_nothing_needs_no_results(self):
        self.put('gallery-android/README.md', 'y')
        self.put('gallery-android/ui/timeline/src/test/T.kt', 'y')
        self.commit()
        code, text = self.ci()
        self.assertEqual(0, code, text)

    def test_drawing_without_results_fails(self):
        self.slow()
        code, text = self.ci()
        self.assertEqual(1, code)
        self.assertIn('ui/timeline/src/main/Grid.kt', text)

    def test_drawing_with_results_passes(self):
        self.slow()
        self.measure()
        code, text = self.ci()
        self.assertEqual(0, code, text)

    def test_results_that_do_not_pass_fail(self):
        self.slow()
        self.measure(change=self.edit('fling days', gap=70.0))
        self.assertEqual(1, self.ci()[0])

    def test_one_device_is_not_both(self):
        self.slow()
        samples.write(self.results, 'new', 'sm-a526u1', [samples.run(sources=self.digest())] * 3)
        self.commit()
        code, text = self.ci()
        self.assertEqual(1, code)
        self.assertIn('tablet', text)

    def test_results_of_an_older_state_of_the_branch_do_not_count(self):
        self.slow()
        self.measure()
        self.put('gallery-android/ui/timeline/src/main/Grid.kt', '3')
        self.commit()
        code, text = self.ci()
        self.assertEqual(1, code)
        self.assertIn('other sources', text)

    def test_results_the_base_already_had_do_not_count(self):
        code, _ = self.ci()
        self.assertEqual(0, code)
        self.slow()
        self.git('checkout', '-q', 'main')
        self.measure(tag='early', sources=self.digest())
        self.git('checkout', '-q', 'work')
        self.git('rebase', '-q', 'main')
        self.assertEqual(1, self.ci()[0])

    def test_a_rebase_that_brings_no_drawing_changes_keeps_the_results(self):
        self.slow()
        self.measure()
        self.git('checkout', '-q', 'main')
        self.put('gallery-android/README.md', 'z')
        self.commit()
        self.git('checkout', '-q', 'work')
        self.git('rebase', '-q', 'main')
        code, text = self.ci()
        self.assertEqual(0, code, text)

    def test_results_from_uncommitted_or_handed_over_builds_do_not_count(self):
        self.slow()
        for bad in ({'dirty': True}, {'built': False}, {'extras': {'slow': 'none'}}, {'only': 'fling'}):
            with self.subTest(bad):
                self.measure(tag='bad', **bad)
                code, text = self.ci()
                self.assertEqual(1, code, text)
                self.assertIn('does not count', text)

    def test_a_handed_over_apk_counts_when_a_build_of_these_sources_made_the_same_bytes(self):
        self.slow()
        for tablet, code in (({'apk': 'same'}, 0), ({'apk': 'other'}, 1)):
            with self.subTest(tablet):
                samples.write(self.results, 'new', 'sm-a526u1', [samples.run(sources=self.digest(), apk='same')] * 3)
                samples.write(self.results, 'new', '25099rp13g', [
                    samples.run('25099rp13g', sources=self.digest(), built=False, **tablet)] * 3)
                self.commit()
                got, text = self.ci()
                self.assertEqual(code, got, text)

    def test_a_dirty_build_vouches_for_nobody(self):
        self.slow()
        samples.write(self.results, 'new', 'sm-a526u1', [samples.run(sources=self.digest(), apk='same', dirty=True)] * 3)
        samples.write(self.results, 'new', '25099rp13g', [samples.run('25099rp13g', sources=self.digest(), built=False, apk='same')] * 3)
        self.commit()
        self.assertEqual(1, self.ci()[0])

    def test_the_baseline_cannot_be_edited(self):
        self.slow()
        slower = self.edit('fling days', ui=[0.7, 9.0, 15.0])
        samples.both(self.results, 'base', change=slower, sources='old')
        self.measure(change=slower)
        code, text = self.ci()
        self.assertEqual(1, code)
        self.assertIn('was edited', text)

    def test_a_branch_cannot_lower_the_bar_by_naming_a_new_baseline(self):
        self.put('gallery-android/ui/timeline/src/main/Grid.kt', '4')
        self.put('gallery-android/bench/budgets.toml', BUDGETS.replace('"base"', '"new"'))
        self.commit()
        self.measure(change=self.edit('fling days', ui=[0.7, 9.0, 15.0]))
        code, text = self.ci()
        self.assertEqual(1, code, text)

    def test_the_first_branch_has_no_baseline_to_meet_but_still_the_budgets(self):
        self.git('checkout', '-q', 'main')
        self.git('rm', '-rq', 'gallery-android/bench')
        self.git('commit', '-qm', 'none')
        self.git('checkout', '-q', 'work')
        self.git('reset', '-q', '--hard', 'main')
        self.bench.mkdir(parents=True)
        (self.bench / 'budgets.toml').write_text(BUDGETS.replace('"base"', '"new"'))
        (self.bench / 'noise.toml').write_text(NOISE)
        self.slow()
        self.measure()
        self.assertEqual(0, self.ci()[0], self.ci()[1])
        self.measure(change=self.edit('fling days', gap=70.0))
        self.assertEqual(1, self.ci()[0])

    def test_a_base_git_does_not_know_is_an_error(self):
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
            self.assertEqual(2, compare.main(['--bench', str(self.bench), 'ci', '--base', 'nope']))


if __name__ == '__main__':
    unittest.main()
