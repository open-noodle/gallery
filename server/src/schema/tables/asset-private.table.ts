import {
  AfterDeleteTrigger,
  CreateDateColumn,
  ForeignKeyColumn,
  Table,
  Timestamp,
  type Generated,
} from '@immich/sql-tools';
import { CreateIdColumn } from 'src/decorators.js';
import { asset_private_delete_audit } from 'src/schema/functions.js';
import { AssetTable } from 'src/schema/tables/asset.table.js';

// gallery-fork: a photo its owner marked private (specs/2026-12-27-private-mode-design.md). Keyed by asset alone, like
// asset_image_adjust: privacy is the owner's fact about the photo. Read only through src/gallery/utils/asset-private.ts.
@Table('asset_private')
@AfterDeleteTrigger({
  scope: 'statement',
  function: asset_private_delete_audit,
  referencingOldTableAs: 'old',
  when: 'pg_trigger_depth() = 0',
})
export class AssetPrivateTable {
  @ForeignKeyColumn(() => AssetTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: false })
  assetId!: string;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;

  @CreateIdColumn({ index: true })
  createId!: Generated<string>;
}
