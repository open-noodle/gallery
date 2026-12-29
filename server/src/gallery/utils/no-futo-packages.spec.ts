// Gallery ships no FUTO Backups code. Its npm packages and the restic-proxy image are under the Source First License
// 1.1, which allows non-commercial use only and forbids hiding the licensor's payment functions, and Gallery is
// AGPL-3.0. Upstream Immich bundles them, so an upstream rebase tries to bring them back: this fails when one does.
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';

const ROOT = join(process.cwd(), '..');
const FUTO_PACKAGE = /@futo-org\/|ghcr\.io\/futo-org\//;

const packageManifests = () => {
  const folders = [
    '.',
    'server',
    'web',
    'e2e',
    'docs',
    ...readdirSync(join(ROOT, 'packages')).map((name) => join('packages', name)),
  ];
  return folders.map((folder) => join(folder, 'package.json')).filter((file) => existsSync(join(ROOT, file)));
};

const files = [
  ...packageManifests(),
  'pnpm-lock.yaml',
  ...readdirSync(join(ROOT, 'server'))
    .filter((name) => name.startsWith('Dockerfile'))
    .map((name) => join('server', name)),
  ...readdirSync(join(ROOT, 'docker'))
    .filter((name) => name.endsWith('.yml'))
    .map((name) => join('docker', name)),
];

describe('FUTO Backups packages', () => {
  it('checks the manifests, the lockfile and the image', () => {
    expect(files).toEqual(
      expect.arrayContaining([
        join('server', 'package.json'),
        join('web', 'package.json'),
        'pnpm-lock.yaml',
        join('server', 'Dockerfile'),
      ]),
    );
  });

  it.each(files)('%s names none', (file) => {
    const matches = readFileSync(join(ROOT, file), 'utf8')
      .split('\n')
      .filter((line) => FUTO_PACKAGE.test(line));
    expect(matches).toEqual([]);
  });
});
