import collections
import os
import pathlib
import subprocess
import sys
import tempfile
import unittest
import unittest.mock

sys.path.insert(0, str(pathlib.Path(__file__).parents[1] / 'realbench'))

import library

try:
    import piexif
    import PIL  # noqa: F401
    import pictures
except ImportError:
    pictures = None


class ServerTest(unittest.TestCase):
    def of(self, **env):
        say = 'import library; print(library.SET, library.PORT, library.PROJECT, library.COPY)'
        return subprocess.check_output(
            [sys.executable, '-c', say], cwd=pathlib.Path(library.__file__).parent, env={**os.environ, **env}, text=True).split()

    def test_two_devices_at_once_have_a_server_each_from_the_same_copy(self):
        one, two = self.of(REALBENCH_SERVER='1'), self.of(REALBENCH_SERVER='2')
        self.assertEqual(['realbench', '28811', 'gna-testserver-realbench-gallery'], one[:3])
        self.assertEqual(['realbench2', '28911', 'gna-testserver-realbench2-gallery'], two[:3])
        self.assertEqual(one[3], two[3])


class HoldTest(unittest.TestCase):
    def test_a_server_in_use_is_not_taken_by_a_second_run(self):
        with tempfile.TemporaryDirectory() as folder, unittest.mock.patch.object(library, 'CACHE', pathlib.Path(folder)):
            first = library.hold()
            with self.assertRaisesRegex(SystemExit, 'REALBENCH_SERVER'):
                library.hold()
            first.close()
            library.hold().close()


class CopyTest(unittest.TestCase):
    COLUMNS = [('id', False), ('ownerId', False), ('made', True), ('updateId', False)]

    def test_a_copy_keeps_every_column_but_the_overridden_the_left_out_and_the_generated(self):
        sql = library.copy_sql('asset', 'id', self.COLUMNS, {'id': 'c.id', 'updateId': None})
        self.assertIn('("id", "ownerId")', sql)
        self.assertIn('SELECT c.id, t."ownerId"', sql)
        self.assertIn('c.template = t."id"', sql)
        self.assertNotIn('made', sql)
        self.assertNotIn('updateId', sql)

    def test_a_row_of_a_face_is_copied_with_the_photo_of_its_face(self):
        sql = library.copy_sql('of_a_face', 'faceId', [('faceId', False)], {'faceId': 'new'}, of_face=True)
        self.assertIn('JOIN asset_face f ON f.id = t."faceId" JOIN copies c ON c.template = f."assetId"', sql)

    def test_an_override_of_a_column_the_table_has_not_is_an_error(self):
        with self.assertRaises(KeyError):
            library.copy_sql('asset', 'id', self.COLUMNS, {'chekcsum': '1'})

    def test_a_table_seeding_does_not_know_stops_it(self):
        library.require_known(['asset_exif', 'asset_file'])
        with self.assertRaisesRegex(SystemExit, 'asset_new'):
            library.require_known(['asset_exif', 'asset_new'])


class PhotoFactsTest(unittest.TestCase):
    FACTS = [library.facts_of(number) for number in range(0, library.ALL, 7)]

    def test_a_photo_has_the_same_facts_every_time(self):
        self.assertEqual(library.facts_of(12_345), library.facts_of(12_345))

    def test_half_of_the_photos_are_from_home_and_the_rest_from_all_over(self):
        home = sum(facts.place == 0 for facts in self.FACTS) / len(self.FACTS)
        self.assertTrue(.4 < home < .6, home)
        self.assertGreater(len({facts.place for facts in self.FACTS}), 200)

    def test_photos_of_a_place_lie_spread_over_it(self):
        self.assertGreater(len({(facts.north, facts.east) for facts in self.FACTS}), len(self.FACTS) * .99)
        self.assertTrue(all(abs(facts.north) < .2 and abs(facts.east) < .2 for facts in self.FACTS))

    def test_photos_of_one_trip_are_from_one_place(self):
        self.assertEqual(1, len({library.facts_of(number).place for number in range(2 * library.TRIP, 3 * library.TRIP)}))

    def test_everybody_is_on_photos_and_some_on_many_more(self):
        shown = collections.Counter(facts.person for facts in self.FACTS)
        self.assertEqual(library.PEOPLE, len(shown))
        self.assertGreater(max(shown.values()), 20 * min(shown.values()))


class DatesTest(unittest.TestCase):
    def test_the_photos_span_twenty_years(self):
        self.assertEqual(2026, library.taken(0).year)
        self.assertEqual(2007, library.taken(library.PHOTOS - 1).year)

    def test_the_photos_in_the_trash_are_older_than_all_others(self):
        self.assertEqual(library.PHOTOS + library.TRASHED, library.ALL)
        self.assertGreater(library.taken(library.PHOTOS - 1), library.taken(library.PHOTOS))


@unittest.skipIf(pictures is None, 'needs Pillow and piexif')
class PicturesTest(unittest.TestCase):
    def test_the_same_seed_makes_the_same_pictures(self):
        with tempfile.TemporaryDirectory() as folder:
            a, b = (pictures.make(pathlib.Path(folder) / name, [(52.5, 13.4)] * 4) for name in 'ab')
            self.assertEqual([p.read_bytes() for p in a], [p.read_bytes() for p in b])
            self.assertEqual(4, len({p.read_bytes() for p in a}))

    def test_a_picture_has_the_facts_the_details_show(self):
        with tempfile.TemporaryDirectory() as folder:
            facts = piexif.load(str(pictures.make(pathlib.Path(folder), [(-33.9, 18.4)])[0]))
        self.assertTrue(facts['0th'][piexif.ImageIFD.Model])
        self.assertTrue(facts['Exif'][piexif.ExifIFD.LensModel])
        self.assertTrue(facts['Exif'][piexif.ExifIFD.DateTimeOriginal])
        self.assertTrue(facts['GPS'][piexif.GPSIFD.GPSLatitude])


if __name__ == '__main__':
    unittest.main()
