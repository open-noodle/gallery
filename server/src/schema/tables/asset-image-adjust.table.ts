import { Column, ForeignKeyColumn, Table } from '@immich/sql-tools';
import { AssetTable } from 'src/schema/tables/asset.table.js';

// An image's colour adjustment (the editor's Adjust panel), kept beside the asset so asset_edit stays upstream-shaped:
// Immich's edit actions are crop, rotate and mirror, and a stock Immich client cannot decode any other action. The
// adjustment is applied after those edits when Gallery renders the edited thumbnails; only straighten comes before them.
// Values are -100..100 (0 = none), and fade is 0..100.
@Table('asset_image_adjust')
export class AssetImageAdjustTable {
  @ForeignKeyColumn(() => AssetTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: false })
  assetId!: string;

  @Column({ type: 'double precision', default: 0 })
  exposure!: number;

  @Column({ type: 'double precision', default: 0 })
  contrast!: number;

  @Column({ type: 'double precision', default: 0 })
  saturation!: number;

  @Column({ type: 'boolean', default: false })
  invert!: boolean;

  @Column({ type: 'double precision', default: 0 })
  highlights!: number;

  @Column({ type: 'double precision', default: 0 })
  shadows!: number;

  @Column({ type: 'double precision', default: 0 })
  warmth!: number;

  @Column({ type: 'double precision', default: 0 })
  tint!: number;

  @Column({ type: 'double precision', default: 0 })
  vibrance!: number;

  @Column({ type: 'double precision', default: 0 })
  fade!: number;

  @Column({ type: 'double precision', default: 0 })
  vignette!: number;

  // Degrees, -45..45, applied before the crop (src/gallery/utils/straighten.ts).
  @Column({ type: 'double precision', default: 0 })
  straighten!: number;
}
