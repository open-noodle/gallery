import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { readFileSync, rmSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { it } from 'node:test';

// The shared key module and everything else must bundle for a fetch-style host: no Node built-ins, no Buffer.
it('bundles with esbuild for a neutral platform', () => {
  const root = fileURLToPath(new URL('..', import.meta.url));
  const esbuild = fileURLToPath(
    new URL('../node_modules/.bin/esbuild', import.meta.url),
  );
  const out = `${root}dist/test-worker.js`;
  execFileSync(
    esbuild,
    [
      'src/worker.ts',
      '--bundle',
      '--format=esm',
      '--platform=neutral',
      `--outfile=${out}`,
    ],
    {
      cwd: root,
      stdio: 'pipe',
    },
  );
  const code = readFileSync(out, 'utf8');
  rmSync(out);
  assert.doesNotMatch(code, /\bBuffer\b|from "node:|require\(/);
});
