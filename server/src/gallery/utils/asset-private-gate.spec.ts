// Static guard for private mode (specs/2026-12-27-private-mode-design.md, "The check"). Whether a photo is private for
// a viewer is decided in one place, src/gallery/utils/asset-private.ts (`isPrivate`, `notPrivateFor`), so every read
// path asks the same question. Only the files below may name the `asset_private` table; any other read must go
// through those helpers, or it can drift from the rule (show a private photo to someone, or hide it from its unlocked
// owner). `asset_private_audit` (the unmark tombstones) is not matched.
import { readFileSync, readdirSync } from 'node:fs';
import { join, relative } from 'node:path';
import { describe, expect, it } from 'vitest';

const SERVER_ROOT = process.cwd();
const SRC_DIR = join(SERVER_ROOT, 'src');

const TABLE_REFERENCE = /\basset_private\b(?!_audit)/g;

const ALLOWED: Record<string, string> = {
  'src/gallery/utils/asset-private.ts': 'the check itself',
  'src/gallery/utils/private-sync.ts':
    'the sync gate (the same anti-join) and the delete arms, which read createId as a watermark',
  'src/gallery/repositories/private-mode.repository.ts': 'the writes (mark, unmark, release) and the owner counts',
  'src/gallery/repositories/switch-to-immich.repository.ts': "the switch's count of private photos",
  'src/schema/tables/asset-private.table.ts': 'the table',
  'src/schema/gallery-private-functions.ts': 'the trigger bodies (unmark tombstone, Live Photo pairing)',
  'src/schema/gallery.ts': 'the schema registration',
  'src/schema/migrations-gallery/1802400000000-AddPrivateMode.ts': 'the migration',
  'src/schema/migrations-gallery/1802410000000-AddPrivateStandInTouch.ts':
    'the stand-in triggers (stacks, albums and Spaces with something private chosen)',
};

const isSource = (name: string) => name.endsWith('.ts') && !name.endsWith('.spec.ts');

const walk = (dir: string): string[] =>
  readdirSync(dir, { withFileTypes: true })
    .filter((entry) => entry.isDirectory() || isSource(entry.name))
    .flatMap((entry) => (entry.isDirectory() ? walk(join(dir, entry.name)) : join(dir, entry.name)));

const offenders = () =>
  walk(SRC_DIR)
    .map((path) => relative(SERVER_ROOT, path))
    .filter((file) => (readFileSync(join(SERVER_ROOT, file), 'utf8').match(TABLE_REFERENCE) ?? []).length > 0);

describe('asset_private gate', () => {
  it('names the table only in the allowed files', () => {
    expect(offenders().filter((file) => !ALLOWED[file])).toEqual([]);
  });

  it('lists no file that no longer names the table', () => {
    const naming = new Set(offenders());
    expect(Object.keys(ALLOWED).filter((file) => !naming.has(file))).toEqual([]);
  });

  it('catches a stray reference', () => {
    const sample = `db.selectFrom('asset_private').select('assetId')`;
    expect(sample.match(TABLE_REFERENCE)).toHaveLength(1);
    expect(`'asset_private_audit'`.match(TABLE_REFERENCE)).toBeNull();
  });
});
