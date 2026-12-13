import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { infoPlist, PERMISSIONS } from './strings.mjs';

const here = dirname(fileURLToPath(import.meta.url));

/** The permissions the app's own target asks for: from its name to the next target. */
function asked() {
  const lines = readFileSync(join(here, '../project.yml'), 'utf8').split('\n');
  const start = lines.indexOf('  GalleryPreview:');
  const end = lines.findIndex((line, k) => k > start && /^ {2}[A-Za-z]+:$/.test(line));
  return lines
    .slice(start, end)
    .map((line) => line.match(/^\s+(NS\w+UsageDescription):/)?.[1])
    .filter(Boolean)
    .sort();
}

test('every permission the app asks for is translated', () => {
  assert.ok(asked().length >= 5, `read ${asked()}`);
  assert.deepEqual(Object.keys(PERMISSIONS).sort(), asked());
});

test('the system table quotes what it is given', () => {
  const values = Object.fromEntries(Object.values(PERMISSIONS).map((key) => [key, `a "b"\nc`]));
  const table = infoPlist(values);
  assert.equal(table.split('\n').filter(Boolean).length, Object.keys(PERMISSIONS).length);
  assert.ok(table.includes('= "a \\"b\\"\\nc";'));
});

test('a locale without a text leaves it to English', () => {
  assert.equal(infoPlist({}), '');
});
