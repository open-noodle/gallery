import { ForeignKeyColumn, Table } from '@immich/sql-tools';
import { AssetTable } from 'src/schema/tables/asset.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';

// The login that uploaded an asset (specs/2026-12-27-library-logins-design.md). `asset.ownerId` keeps Immich's meaning,
// the library the asset is in. No row means unknown: uploaded before this table, through a shared link, or scanned from
// an external library.
@Table('asset_added_by')
export class AssetAddedByTable {
  @ForeignKeyColumn(() => AssetTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: false })
  assetId!: string;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', index: true })
  userId!: string;
}
