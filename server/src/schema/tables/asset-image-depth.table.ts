import { Column, ForeignKeyColumn, Table } from '@immich/sql-tools';
import { AssetTable } from 'src/schema/tables/asset.table.js';

// The depth map of a photo as it was taken, a PNG of some 50 KB, for the editor's Portrait tools. asset_spatial_scene
// has one of the photo as it is shown, which every crop replaces. Kept in the database, so it is deleted, backed up and
// moved between disk and S3 with the adjustment that is drawn by it.
@Table('asset_image_depth')
export class AssetImageDepthTable {
  @ForeignKeyColumn(() => AssetTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: false })
  assetId!: string;

  @Column({ type: 'bytea' })
  depth!: Buffer;
}
