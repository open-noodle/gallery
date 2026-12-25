import { Column, ForeignKeyColumn, Table } from '@immich/sql-tools';
import type { MarkupMark } from 'src/gallery/dtos/markup.dto.js';
import { AssetTable } from 'src/schema/tables/asset.table.js';

// What the editor's Markup tools drew on a photo, beside the asset like its colour adjustment (asset_image_adjust) and
// for the same reason. The marks are what an editor changes later; the two PNG files are what the client drew from them
// with its own fonts, and what the server puts on the photo. Kept in the database, so they are deleted, backed up and
// moved between disk and S3 with the marks they show.
@Table('asset_markup')
export class AssetMarkupTable {
  @ForeignKeyColumn(() => AssetTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: false })
  assetId!: string;

  @Column({ type: 'jsonb' })
  marks!: MarkupMark[];

  /** The stickers of people that are on it, by their id, as base64: a photo keeps its own when one is deleted. */
  @Column({ type: 'jsonb', nullable: true })
  pictures!: Record<string, string> | null;

  @Column({ type: 'bytea', nullable: true })
  highlight!: Buffer | null;

  @Column({ type: 'bytea', nullable: true })
  ink!: Buffer | null;
}
