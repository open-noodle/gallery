import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).parents[1] / 'realbench'))

import report


def result(ref, cold, first=99.0):
    return {'ref': ref, 'commit': ref, 'device': {'model': 'M'}, 'image': 'i', 'seed': 1, 'journeys': {
        'coldStart': {'timeToFullDisplayMs': [first, cold, cold]}}}


class VerdictTest(unittest.TestCase):
    def test_a_difference_within_the_repeat_is_called_noise(self):
        self.assertEqual('within noise', report.verdict([10, 12], 11.5))

    def test_a_difference_beyond_the_repeat_is_named(self):
        self.assertEqual('slower', report.verdict([10, 10.5], 14))
        self.assertEqual('faster', report.verdict([10, 10.5], 7))

    def test_a_lucky_repeat_does_not_make_a_difference_of_nothing(self):
        self.assertEqual('within noise', report.verdict([100, 100], 102))

    def test_without_a_repeat_nothing_is_said(self):
        self.assertEqual('no repeat', report.verdict([10], 14))


class TableTest(unittest.TestCase):
    def test_the_repeated_build_is_what_the_others_are_compared_with(self):
        text = report.table([result('a', 100), result('b', 140), result('a', 104)])
        row = next(line for line in text.splitlines() if 'first photos' in line)
        self.assertIn('| 100 | 140 | 104 | slower |', row)

    def test_the_first_pass_is_not_mixed_with_the_later_ones(self):
        text = report.table([result('a', 100, first=500), result('a', 100, first=510)])
        self.assertIn('| 100 | 100 |', text)
        self.assertIn('| 500 | 510 |', next(line for line in text.splitlines() if 'first pass' in line))


class IosTest(unittest.TestCase):
    PREVIEW = 'de.opennoodle.gallery.preview'
    RESULT = {'ref': 'v6.1.0', 'commit': 'a', 'journeys': {
        'ColdStart': {'com.apple.dt.XCTMetric_ApplicationLaunch-AppLaunch.duration': {'unit': 's', 'values': [.09, .1, .11]}},
        'Map': {
            'mapMs': {'unit': 'ms', 'values': [500, 700, 600], 'first': 900}, 'lateMsPerS': {'unit': 'ms per s', 'values': [1, 3, 2]},
            f'com.apple.dt.XCTMetric_Memory-{PREVIEW}.physical_peak': {'unit': 'kB', 'values': [512_000, 512_000, 614_400]}}}}

    def test_an_ios_result_is_shown_in_the_same_table(self):
        lines = report.table([self.RESULT]).splitlines()
        self.assertIn('| Cold start, first frame, ms | 100 |', lines)
        self.assertIn('| Map, open, ms | 600 |', lines)
        self.assertIn('| Map, open, ms, first pass | 900 |', lines)
        self.assertIn('| Map, late, ms per s | 2 |', lines)
        self.assertIn('| Map, memory, MB | 500 |', lines)

    def test_what_has_no_first_pass_of_its_own_has_no_row_for_it(self):
        self.assertNotIn('Cold start, first frame, ms, first pass', report.table([self.RESULT]))


class NewJourneysTest(unittest.TestCase):
    def test_every_time_a_journey_takes_has_a_row(self):
        text = report.table([{'ref': 'a', 'commit': 'a', 'journeys': {'libraryPages': {'realbench:trashSumMs': [900, 300, 400]}}}])
        self.assertIn('| Trash, open, ms | 350 |', text)


if __name__ == '__main__':
    unittest.main()
