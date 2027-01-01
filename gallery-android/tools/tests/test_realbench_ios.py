import asyncio
import pathlib
import sys
import unittest
from unittest import mock

sys.path.insert(0, str(pathlib.Path(__file__).parents[1] / 'realbench'))

import ios


class SummaryTest(unittest.TestCase):
    def metric(self, identifier, *values):
        return {'displayName': identifier, 'identifier': identifier, 'unitOfMeasurement': 'ms', 'measurements': list(values)}

    def test_every_metric_keeps_its_passes_and_unit(self):
        kept = ios.summary([{'testRuns': [{'metrics': [self.metric('hitch', 1.5, 2.5)]}]}], {})
        self.assertEqual({'hitch': {'unit': 'ms', 'values': [1.5, 2.5]}}, kept)

    def test_the_first_pass_of_what_the_driver_timed_is_left_out_as_xctest_leaves_out_its_own(self):
        kept = ios.summary([], {'resultsMs': [900, 500, 600]})
        self.assertEqual({'resultsMs': {'unit': 'ms', 'values': [500, 600], 'first': 900}}, kept)

    def test_a_single_time_is_kept_as_it_is(self):
        self.assertEqual({'syncMs': {'unit': 'ms', 'values': [9000]}}, ios.summary([], {'syncMs': 9000}))

    def test_nothing_measured_is_no_result(self):
        with self.assertRaisesRegex(ios.Unusable, 'nothing was measured'):
            ios.summary([], {})


class HitchesTest(unittest.TestCase):
    # As xctrace exports them: a value is written out once and named by its id afterwards, and a hitch has a row for the system, one
    # for the app and one for SpringBoard.
    TABLE = """<trace-query-result><node><schema name="hitches"/>
      <row><start-time id="1" fmt="x">1500000000</start-time><duration id="2" fmt="x">16666000</duration><sentinel/></row>
      <row><start-time ref="1"/><duration ref="2"/><process id="3" fmt="GalleryPreview (31)"><pid id="4" fmt="31">31</pid></process></row>
      <row><start-time ref="1"/><duration ref="2"/><process id="5" fmt="SpringBoard (3)"><pid id="6" fmt="3">3</pid></process></row>
      <row><start-time id="7" fmt="x">4000000000</start-time><duration id="8" fmt="x">33333000</duration><process ref="3"/></row>
      <row><start-time id="9" fmt="x">9000000000</start-time><duration ref="8"/><process ref="3"/></row>
      </node></trace-query-result>"""

    def test_the_hitches_of_the_app_are_told_from_the_same_ones_of_others(self):
        self.assertEqual([(101.5, 16.666), (104.0, 33.333), (109.0, 33.333)], ios.hitches(self.TABLE, 100.0))

    def test_every_counted_pass_has_its_own(self):
        found = ios.hitches(self.TABLE, 100.0)
        self.assertEqual(
            {'lateFrames': {'unit': 'frames', 'values': [2, 0]}, 'lateMsPerS': {'unit': 'ms per s', 'values': [12.5, 0]},
             'latestFrameMs': {'unit': 'ms', 'values': [33.333, 0]}},
            ios.late([[50, 60], [101, 105], [105, 108]], found, 100.0, 120.0))

    def test_a_pass_that_was_not_recorded_whole_is_no_result(self):
        with self.assertRaisesRegex(ios.Unusable, 'recorded'):
            ios.late([[50, 60], [101, 105]], [], 100.0, 104.0)


class DoorTest(unittest.TestCase):
    def test_the_server_is_reachable_only_after_every_known_password_is_changed(self):
        done = []
        with mock.patch.object(ios, 'change_password', lambda email, new: done.append((email, new))), \
             mock.patch.object(ios, 'refused', lambda email: True):
            password = ios.lock_accounts()
        self.assertEqual(['alice@test.local', 'bob@test.local', 'carol@test.local'], [email for email, _ in done])
        self.assertEqual({password}, {new for _, new in done})
        self.assertGreaterEqual(len(password), 20)

    def test_a_known_password_that_still_works_stops_the_run(self):
        with mock.patch.object(ios, 'change_password'), mock.patch.object(ios, 'refused', lambda email: email != 'bob@test.local'):
            with self.assertRaisesRegex(ios.Unusable, 'bob@test.local'):
                ios.lock_accounts()

    def test_a_pass_in_which_the_server_heard_nothing_is_no_result(self):
        ios.require_heard([[10, 20], [25, 35]], [5, 21], 0)
        with self.assertRaisesRegex(ios.Unusable, 'did not reach the server'):
            ios.require_heard([[10, 20], [25, 35]], [5, 9], 0)
        with self.assertRaisesRegex(ios.Unusable, 'did not reach the server'):
            ios.require_heard([], [5], 6)

    def test_two_runs_have_two_passwords(self):
        with mock.patch.object(ios, 'change_password'), mock.patch.object(ios, 'refused', lambda email: True):
            self.assertNotEqual(ios.lock_accounts(), ios.lock_accounts())

    def test_the_door_passes_bytes_both_ways_and_is_shut_afterwards(self):
        async def echo(reader, writer):
            writer.write(b'back ' + await reader.read(100))
            await writer.drain()
            writer.close()

        async def scene():
            server = await asyncio.start_server(echo, '127.0.0.1', 0)
            to = server.sockets[0].getsockname()[1]
            with ios.door('127.0.0.1', 0, to) as port:
                reader, writer = await asyncio.open_connection('127.0.0.1', port.number)
                writer.write(b'hello')
                self.assertEqual(b'back hello', await reader.read(100))
                self.assertTrue(port.heard)
                writer.close()
            with self.assertRaises(OSError):
                await asyncio.open_connection('127.0.0.1', port.number)
            server.close()

        asyncio.run(scene())


class BlindTest(unittest.TestCase):
    def test_a_recording_without_the_table_is_not_a_smooth_journey(self):
        with self.assertRaisesRegex(ios.Unusable, 'no table of hitches'):
            ios.hitches('<trace-query-result/>', 0)

    def test_a_run_in_which_instruments_saw_nothing_at_all_is_no_result(self):
        none, one = {'lateFrames': {'values': [0, 0]}}, {'lateFrames': {'values': [0, 1]}}
        ios.require_seen({'Map': none, 'Place': one})
        with self.assertRaisesRegex(ios.Unusable, 'not one late frame'):
            ios.require_seen({'Map': none, 'Place': none})

    def test_the_build_says_which_commit_it_is(self):
        self.assertEqual('15', ios.build_number('000000eabc'))


if __name__ == '__main__':
    unittest.main()
