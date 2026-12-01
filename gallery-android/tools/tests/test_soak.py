import importlib.machinery
import importlib.util
import pathlib
import unittest

path = str(pathlib.Path(__file__).resolve().parent.parent / "soak-report")
loader = importlib.machinery.SourceFileLoader("soak_report", path)
soak = importlib.util.module_from_spec(importlib.util.spec_from_loader("soak_report", loader))
loader.exec_module(soak)


def entry(day, verify="{BackedUp=10}", waiting=0, version="a", **more):
    return {"at": day * soak.DAY, "verify": verify, "waiting": waiting, "version": version, "runs": [], "failing": "{}", "crashes": [], **more}


class Judge(unittest.TestCase):
    def test_two_quiet_weeks_pass(self):
        _, problems, passed = soak.judge([entry(d) for d in range(15)])
        self.assertEqual([], problems)
        self.assertTrue(passed)

    def test_thirteen_days_are_not_two_weeks(self):
        self.assertFalse(soak.judge([entry(d) for d in range(14)])[2])

    def test_one_missing_photo_fails(self):
        entries = [entry(d) for d in range(15)]
        entries[7]["verify"] = "{BackedUp=9, Missing=1}"
        _, problems, passed = soak.judge(entries)
        self.assertFalse(passed)
        self.assertIn("Verify found {'Missing': 1}", problems[0])

    def test_what_waits_is_not_missing_but_may_not_be_left_at_the_end(self):
        entries = [entry(d) for d in range(15)]
        entries[7].update(verify="{BackedUp=9, Missing=1}", waiting=1)
        self.assertTrue(soak.judge(entries)[2])
        entries[14].update(verify="{BackedUp=9, Missing=1}", waiting=1)
        self.assertFalse(soak.judge(entries)[2])

    def test_another_build_begins_anew(self):
        entries = [entry(d, version="a") for d in range(10)] + [entry(d, version="b") for d in range(10, 20)]
        self.assertFalse(soak.judge(entries)[2])
        self.assertTrue(soak.judge(entries + [entry(d, version="b") for d in range(20, 25)])[2])

    def test_a_crash_a_gap_and_a_verify_that_was_not_possible_fail(self):
        for change in (lambda e: e[3].update(crashes=["reason=4 (CRASH)"]), lambda e: e.__delitem__(slice(3, 8)), lambda e: e[3].update(verify="not possible")):
            entries = [entry(d) for d in range(15)]
            change(entries)
            self.assertFalse(soak.judge(entries)[2])

    def test_runs_are_counted_once(self):
        run = {"id": 1, "kind": "Upload", "why": "Done", "detail": None, "uploaded": 3}
        facts, _, _ = soak.judge([entry(0, runs=[run]), entry(1, runs=[run])])
        self.assertIn("uploaded in the background: 3", facts)


if __name__ == "__main__":
    unittest.main()
