import pathlib
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, str(pathlib.Path(__file__).parents[1] / 'realbench'))

import builds


class BuildsTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.cache = pathlib.Path(folder.name)
        self.gradle_runs = 0
        self.gradle_fails = False
        for patch in (
            mock.patch.object(builds, 'CACHE', self.cache),
            mock.patch.object(builds, 'commit_of', lambda ref: 'c0ffee'),
            mock.patch.object(builds, 'export', lambda commit, folder: (folder / 'gallery-android').mkdir(parents=True)),
            mock.patch.object(builds, 'gradle', self.gradle),
        ):
            patch.start()
            self.addCleanup(patch.stop)

    def gradle(self, project, task, env):
        self.gradle_runs += 1
        if self.gradle_fails:
            raise subprocess.CalledProcessError(1, 'gradlew')
        out = project / builds.APP_APK
        out.parent.mkdir(parents=True)
        out.write_bytes(b'an apk')

    def test_a_build_is_found_again_by_its_commit(self):
        first, second = builds.app('v1.2.3'), builds.app('v1.2.3')
        self.assertEqual(1, self.gradle_runs)
        self.assertEqual(first.sha256, second.sha256)
        self.assertEqual(b'an apk', second.apk.read_bytes())

    def test_a_failed_build_leaves_nothing_in_the_cache(self):
        self.gradle_fails = True
        with self.assertRaises(subprocess.CalledProcessError):
            builds.app('v1.2.3')
        self.assertEqual([], list(self.cache.rglob('*.apk')))
        self.gradle_fails = False
        builds.app('v1.2.3')
        self.assertEqual(2, self.gradle_runs)

    def test_a_tag_names_the_version(self):
        self.assertEqual('6.0.1', builds.version_name('v6.0.1'))
        self.assertEqual('6.1.0', builds.version_name('b770df8124a'))


if __name__ == '__main__':
    unittest.main()
