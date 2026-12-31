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
                reader, writer = await asyncio.open_connection('127.0.0.1', port)
                writer.write(b'hello')
                self.assertEqual(b'back hello', await reader.read(100))
                writer.close()
            with self.assertRaises(OSError):
                await asyncio.open_connection('127.0.0.1', port)
            server.close()

        asyncio.run(scene())


if __name__ == '__main__':
    unittest.main()
