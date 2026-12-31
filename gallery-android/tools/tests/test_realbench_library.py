import pathlib
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).parents[1] / 'realbench'))

import library

try:
    import piexif
    import PIL  # noqa: F401
    import pictures
except ImportError:
    pictures = None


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


class DatesTest(unittest.TestCase):
    def test_the_photos_span_twenty_years(self):
        self.assertEqual(2026, library.taken(0).year)
        self.assertEqual(2007, library.taken(library.PHOTOS - 1).year)


@unittest.skipIf(pictures is None, 'needs Pillow and piexif')
class PicturesTest(unittest.TestCase):
    def test_the_same_seed_makes_the_same_pictures(self):
        with tempfile.TemporaryDirectory() as folder:
            a, b = (pictures.make(pathlib.Path(folder) / name, 4) for name in 'ab')
            self.assertEqual([p.read_bytes() for p in a], [p.read_bytes() for p in b])
            self.assertEqual(4, len({p.read_bytes() for p in a}))

    def test_a_picture_has_the_facts_the_details_show(self):
        with tempfile.TemporaryDirectory() as folder:
            facts = piexif.load(str(pictures.make(pathlib.Path(folder), 1)[0]))
        self.assertTrue(facts['0th'][piexif.ImageIFD.Model])
        self.assertTrue(facts['Exif'][piexif.ExifIFD.LensModel])
        self.assertTrue(facts['Exif'][piexif.ExifIFD.DateTimeOriginal])
        self.assertTrue(facts['GPS'][piexif.GPSIFD.GPSLatitude])


if __name__ == '__main__':
    unittest.main()
