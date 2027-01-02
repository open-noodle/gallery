// Static guard for private mode (specs/2026-12-27-private-mode-design.md, "The check"). Whether a photo is private for
// a viewer is decided in one place, src/gallery/utils/asset-private.ts (`isPrivate`, `notPrivateFor`), so every read
// path asks the same question. Only the files below may name the `asset_private` table, or `session_private_unlock`
// (whether the viewer's session is unlocked, the other half of the question); any other read must go through those
// helpers, or it can drift from the rule (show a private photo to someone, or hide it from its unlocked owner).
// `asset_private_audit` (the unmark tombstones) is not matched.
import { readFileSync, readdirSync } from 'node:fs';
import { join, relative } from 'node:path';
import { describe, expect, it } from 'vitest';

const SERVER_ROOT = process.cwd();
const SRC_DIR = join(SERVER_ROOT, 'src');

const TABLES: Record<string, { reference: RegExp; allowed: Record<string, string> }> = {
  asset_private: {
    reference: /\basset_private\b(?!_audit)/g,
    allowed: {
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
      'src/schema/migrations-gallery/1802420000000-SkipLockedPrivateStandInMembers.ts':
        'the stand-in triggers, skipping the stack members another transaction is writing',
    },
  },
  session_private_unlock: {
    reference: /\bsession_private_unlock\b/g,
    allowed: {
      'src/gallery/utils/asset-private.ts': 'the check itself (`privateUnlocked`)',
      'src/gallery/repositories/private-mode.repository.ts': 'the writes (unlock, lock, the time cap) and the status',
      'src/schema/tables/session-private-unlock.table.ts': 'the table',
      'src/schema/tables/user.table.ts': 'the PIN-change trigger, which locks every session',
      'src/schema/gallery-private-functions.ts': 'the trigger body (a PIN change locks every session)',
      'src/schema/gallery.ts': 'the schema registration',
      'src/schema/migrations-gallery/1802400000000-AddPrivateMode.ts': 'the migration',
    },
  },
};

const isSource = (name: string) => name.endsWith('.ts') && !name.endsWith('.spec.ts');

const walk = (dir: string): string[] =>
  readdirSync(dir, { withFileTypes: true })
    .filter((entry) => entry.isDirectory() || isSource(entry.name))
    .flatMap((entry) => (entry.isDirectory() ? walk(join(dir, entry.name)) : join(dir, entry.name)));

const offenders = (reference: RegExp) =>
  walk(SRC_DIR)
    .map((path) => relative(SERVER_ROOT, path))
    .filter((file) => (readFileSync(join(SERVER_ROOT, file), 'utf8').match(reference) ?? []).length > 0);

describe.each(Object.entries(TABLES))('%s gate', (table, { reference, allowed }) => {
  it('names the table only in the allowed files', () => {
    expect(offenders(reference).filter((file) => !allowed[file])).toEqual([]);
  });

  it('lists no file that no longer names the table', () => {
    const naming = new Set(offenders(reference));
    expect(Object.keys(allowed).filter((file) => !naming.has(file))).toEqual([]);
  });

  it('catches a stray reference', () => {
    expect(`db.selectFrom('${table}').selectAll()`.match(reference)).toHaveLength(1);
    expect(`'asset_private_audit'`.match(reference)).toBeNull();
  });
});
