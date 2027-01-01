import { CreateDateColumn, ForeignKeyColumn, Table, Timestamp, type Generated } from '@immich/sql-tools';
import { AssetTable } from 'src/schema/tables/asset.table.js';

// A photo a model picked as one of the best (specs/2026-12-27-ai-stars-design.md). One row per photo, for everyone who
// sees it: never a person's favorite, which is `asset_favorite`.
@Table('asset_ai_star')
export class AssetAiStarTable {
  @ForeignKeyColumn(() => AssetTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: false })
  assetId!: string;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}
