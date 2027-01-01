#!/usr/bin/env python3
"""Builds the app that the real-app benchmark measures, at any commit, and its driver.

  builds.py REF [REF...]     prints each APK, built once per commit and kept in ~/.cache/gallery-realbench/builds

The app is `benchmarkRelease`: what ships, and profileable. An older commit is built from an export of it.
"""
import dataclasses
import hashlib
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile

ANDROID = pathlib.Path(__file__).resolve().parents[2]
CACHE = pathlib.Path.home() / '.cache' / 'gallery-realbench' / 'builds'
APP_APK = 'app/build/outputs/apk/benchmarkRelease/app-benchmarkRelease.apk'
DRIVER_APK = 'bench/build/outputs/apk/benchmarkRelease/bench-benchmarkRelease.apk'
VERSION_CODE = '30000000'  # the same for every build, so that they install over each other
UNRELEASED = '6.1.0'


@dataclasses.dataclass(frozen=True)
class Build:
    ref: str
    commit: str
    apk: pathlib.Path
    sha256: str


def commit_of(ref):
    return subprocess.check_output(['git', 'rev-parse', '--verify', f'{ref}^{{commit}}'], cwd=ANDROID, text=True).strip()


def version_name(ref):
    tag = re.fullmatch(r'v(\d+\.\d+\.\d+)', ref)
    return tag[1] if tag else UNRELEASED


def export(commit, folder):
    top = subprocess.check_output(['git', 'rev-parse', '--show-toplevel'], cwd=ANDROID, text=True).strip()
    archive = subprocess.Popen(['git', 'archive', commit], cwd=top, stdout=subprocess.PIPE)
    subprocess.run(['tar', '-x', '-C', folder], stdin=archive.stdout, check=True)
    archive.stdout.close()
    if archive.wait():
        raise SystemExit(f'git archive {commit} failed')


def gradle(project, task, env):
    subprocess.run(['./gradlew', '--no-daemon', '--quiet', task], cwd=project, env={**os.environ, **env}, check=True, stdout=sys.stderr)


def app(ref: str) -> Build:
    commit = commit_of(ref)
    apk = CACHE / f'{commit}.apk'
    if not apk.exists():
        with tempfile.TemporaryDirectory() as folder:
            folder = pathlib.Path(folder)
            export(commit, folder)
            project = folder / 'gallery-android'
            gradle(project, ':app:assembleBenchmarkRelease', {
                'GALLERY_ANDROID_VERSION_CODE': VERSION_CODE, 'GALLERY_ANDROID_VERSION_NAME': version_name(ref)})
            CACHE.mkdir(parents=True, exist_ok=True)
            partial = apk.with_suffix('.partial')
            shutil.copyfile(project / APP_APK, partial)
            partial.rename(apk)
    return Build(ref, commit, apk, hashlib.sha256(apk.read_bytes()).hexdigest())


def driver() -> pathlib.Path:
    """The driver of this working tree, built every time: Gradle knows what changed."""
    gradle(ANDROID, ':bench:assembleBenchmarkRelease', {
        'GALLERY_ANDROID_VERSION_CODE': VERSION_CODE, 'GALLERY_ANDROID_VERSION_NAME': UNRELEASED})
    return ANDROID / DRIVER_APK


if __name__ == '__main__':
    for ref in sys.argv[1:]:
        built = app(ref)
        print(built.ref, built.commit[:11], built.apk, built.sha256)
