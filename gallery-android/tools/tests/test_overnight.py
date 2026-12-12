import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent))

import overnight
from device import Factory, sha1


def asset(at):
    return {"createdAt": at}


class Evaluate(unittest.TestCase):
    expected = {"a.jpg": "aa", "b.jpg": "bb"}
    states = [(0, {"bucket": "10", "deep": "ACTIVE"}), (100, {"bucket": "40", "deep": "IDLE"})]

    def evaluate(self, made, assets):
        return overnight.evaluate(self.expected, made, self.states, assets, [])

    def test_all_there_once(self):
        lines, good = self.evaluate({"a.jpg": 10, "b.jpg": 200}, {"aa": [asset("1970-01-01T00:00:40Z")], "bb": [asset("1970-01-01T01:00:00Z")]})
        self.assertTrue(good)
        self.assertIn("| active, ACTIVE | 1 | 30 s | 30 s |", lines)
        self.assertIn("| rare, IDLE | 1 | 56 min | 56 min |", lines)

    def test_a_lost_one_is_named(self):
        lines, good = self.evaluate({"a.jpg": 10, "b.jpg": 20}, {"aa": [asset("1970-01-01T00:00:40Z")]})
        self.assertFalse(good)
        self.assertIn("PROBLEM not on the server: b.jpg", lines)

    def test_what_was_not_made_is_not_lost(self):
        _, good = self.evaluate({"a.jpg": 10}, {"aa": [asset("1970-01-01T00:00:40Z")]})
        self.assertTrue(good)

    def test_twice_is_a_problem(self):
        _, good = self.evaluate({"a.jpg": 10}, {"aa": [asset("1970-01-01T00:00:40Z")] * 2})
        self.assertFalse(good)

    def test_a_file_of_the_owners_is_a_problem(self):
        lines, good = self.evaluate({"a.jpg": 10}, {"aa": [asset("1970-01-01T00:00:40Z")], "cc": [asset("1970-01-01T00:00:40Z")]})
        self.assertFalse(good)
        self.assertIn("PROBLEM 1 files that are not of this test are on the server", lines)


class Plan(unittest.TestCase):
    def test_every_name_is_made_once_and_in_time(self):
        when = overnight.plan(300, 8, 1_000)
        self.assertEqual([n for _, n in when], overnight.names(300)[100:])
        self.assertEqual(sorted(at for at, _ in when), [at for at, _ in when])
        self.assertLess(when[-1][0], 1_000 + 8 * 3600 + 120)

    def test_the_device_makes_what_the_mac_expects(self):
        # printf '\\n%s\\n' of the maker and Factory.tail are the same bytes.
        self.assertIn("printf '\\n%s\\n' \"$1\"", overnight.maker([(0, "x.jpg")]))
        self.assertEqual(sha1(b"base\nx.jpg\n"), sha1(b"base" + Factory.tail("x.jpg")))

    def test_the_log_is_read(self):
        made, states = overnight.device_log("5 started\n6 made a.jpg\n7 state bucket=10 deep=ACTIVE light=ACTIVE level=81 plugged=0 screen=Asleep\nnoise\n")
        self.assertEqual({"a.jpg": 6}, made)
        self.assertEqual("81", states[0][1]["level"])

    def test_battery(self):
        states = [(0, {"plugged": "1", "level": "100"}), (3600, {"plugged": "0", "level": "99"}), (7200, {"plugged": "0", "level": "97"})]
        lines = overnight.battery(states, "  UID u0a213: 12.3 fg: 1\n", "userId=10213")
        self.assertEqual("battery: 99% to 97% in 1.0 h unplugged", lines[0])
        self.assertIn("12.3", lines[1])


if __name__ == "__main__":
    unittest.main()
