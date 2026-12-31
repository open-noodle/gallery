import { Column, ForeignKeyColumn, Table, type Timestamp } from '@immich/sql-tools';
import { AssetTable } from 'src/schema/tables/asset.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';

// Who trashed a photo they do not own. A space member may restore only what a member trashed, never what the owner
// trashed themselves. A row counts only while `deletedAt` equals the asset's, so one left behind by an owner's
// restore and re-trash is ignored.
@Table('asset_delegated_trash')
export class AssetDelegatedTrashTable {
  @ForeignKeyColumn(() => AssetTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: false })
  assetId!: string;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE' })
  trashedById!: string;

  @Column({ type: 'timestamp with time zone' })
  deletedAt!: Timestamp;
}
