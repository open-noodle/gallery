import { schemaFromCode } from '@immich/sql-tools';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import 'src/schema/index.js';

// Companion to migration-override-parity.spec.ts, which pins FUNCTION DDL. A trigger has no
// `registerFunction(...).expression` to compare against — it is generated from a decorator
// (`@AfterDeleteTrigger` on AlbumSpaceAssetTable) by sql-tools' asTriggerCreate. sql-tools compares
// `migration_overrides` rows by exact string equality, so if the decorator's options ever stop
// reproducing the DDL its migration executed (scope, transition table, a stray `when`), every
// deployed DB drifts again — and nothing else in the suite would notice.
//
// This lives in its own file because migration-override-parity.spec.ts mocks `kysely`'s `sql` tag,
// under which importing `src/schema` throws.
//
// Same options as DatabaseRepository.getSchemaDrift so the generated text matches what actually
// runs against a database.
const overrides = schemaFromCode({ overrides: true, namingStrategy: 'default' }).overrides;

const overrideSql = (name: string): string => {
  const override = overrides.find((element) => element.name === name);
  if (!override) {
    throw new Error(`no override named ${name} was generated from the declarative schema`);
  }
  return (override.value as { sql: string }).sql;
};

const migrationSource = (filename: string): string =>
  readFileSync(join(process.cwd(), 'src/schema/migrations-gallery', filename), 'utf8');

describe('album_space_asset_delete_audit trigger parity (#764, migration 1783100000000)', () => {
  it('generates trigger DDL byte-identical to the statement the migration executed', () => {
    // Verbatim from 1783100000000-AddAlbumSpaceAssetSyncAndAudit.ts. Asserted against the migration
    // source below too, so this literal cannot silently rot away from it.
    const expected = `CREATE OR REPLACE TRIGGER "album_space_asset_delete_audit"
  AFTER DELETE ON "album_space_asset"
  REFERENCING OLD TABLE AS "old"
  FOR EACH STATEMENT
  EXECUTE FUNCTION album_space_asset_delete_audit();`;

    expect(overrideSql('trigger_album_space_asset_delete_audit')).toBe(expected);

    // The migration executes this as a plain (unescaped) template literal, so the source contains
    // the text verbatim — no template-literal unescaping to hand-simulate.
    expect(migrationSource('1783100000000-AddAlbumSpaceAssetSyncAndAudit.ts')).toContain(expected);
  });

  // The pre-existing updatedAt trigger on the same table, as a control: proves the assertion above
  // is exercising real generation rather than an accident of how this one trigger is declared.
  it('keeps the sibling updatedAt trigger on the same table in parity', () => {
    const expected = `CREATE OR REPLACE TRIGGER "album_space_asset_updatedAt"
  BEFORE UPDATE ON "album_space_asset"
  FOR EACH ROW
  EXECUTE FUNCTION updated_at();`;

    expect(overrideSql('trigger_album_space_asset_updatedAt')).toBe(expected);
    expect(migrationSource('1783100000000-AddAlbumSpaceAssetSyncAndAudit.ts')).toContain(expected);
  });
});

describe('shared_space_album_folder_delete_audit trigger parity (space album folders mobile Task 1, migration 1793200000000)', () => {
  it('generates trigger DDL byte-identical to the statement the migration executed', () => {
    // Verbatim from 1793200000000-SharedSpaceAlbumFolderAuditTable.ts. Asserted against the
    // migration source below too, so this literal cannot silently rot away from it.
    const expected = `CREATE OR REPLACE TRIGGER "shared_space_album_folder_delete_audit"
  AFTER DELETE ON "shared_space_album_folder"
  REFERENCING OLD TABLE AS "old"
  FOR EACH STATEMENT
  EXECUTE FUNCTION shared_space_album_folder_delete_audit();`;

    expect(overrideSql('trigger_shared_space_album_folder_delete_audit')).toBe(expected);

    // The migration executes this as a plain (unescaped) template literal, so the source contains
    // the text verbatim — no template-literal unescaping to hand-simulate.
    expect(migrationSource('1793200000000-SharedSpaceAlbumFolderAuditTable.ts')).toContain(expected);
  });

  // The pre-existing updatedAt trigger on the same table, as a control: proves the assertion above
  // is exercising real generation rather than an accident of how this one trigger is declared.
  it('keeps the sibling updatedAt trigger on the same table in parity', () => {
    const expected = `CREATE OR REPLACE TRIGGER "shared_space_album_folder_updatedAt"
  BEFORE UPDATE ON "shared_space_album_folder"
  FOR EACH ROW
  EXECUTE FUNCTION updated_at();`;

    expect(overrideSql('trigger_shared_space_album_folder_updatedAt')).toBe(expected);
  });
});

describe('asset_favorite_delete_audit trigger parity (#763, migration 1794000000000)', () => {
  it('generates trigger DDL byte-identical to the statement the migration executed', () => {
    // Verbatim from 1794000000000-AddAssetFavoriteTables.ts.
    const expected = `CREATE OR REPLACE TRIGGER "asset_favorite_delete_audit"
  AFTER DELETE ON "asset_favorite"
  REFERENCING OLD TABLE AS "old"
  FOR EACH STATEMENT
  EXECUTE FUNCTION asset_favorite_delete_audit();`;

    expect(overrideSql('trigger_asset_favorite_delete_audit')).toBe(expected);
    expect(migrationSource('1794000000000-AddAssetFavoriteTables.ts')).toContain(expected);
  });
});

describe('private mode trigger parity (migrations 1802400000000 and 1802410000000)', () => {
  it.each([
    ['asset_private_delete_audit', '1802400000000-AddPrivateMode.ts'],
    ['user_pin_code_private_lock', '1802400000000-AddPrivateMode.ts'],
    ['asset_live_photo_private', '1802400000000-AddPrivateMode.ts'],
    ['asset_private_stand_in_update', '1802410000000-AddPrivateStandInTouch.ts'],
    ['asset_private_stand_in_delete', '1802410000000-AddPrivateStandInTouch.ts'],
    ['asset_private_stand_in_deleted', '1802410000000-AddPrivateStandInTouch.ts'],
  ])('generates %s byte-identical to the statement %s executed', (name, migration) => {
    expect(migrationSource(migration)).toContain(overrideSql(`trigger_${name}`));
  });
});
