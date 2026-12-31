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


if __name__ == '__main__':
    unittest.main()
