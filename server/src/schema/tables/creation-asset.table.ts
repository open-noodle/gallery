import { Column, ForeignKeyColumn, Table } from '@immich/sql-tools';
import { AssetTable } from 'src/schema/tables/asset.table.js';
import { CreationTable } from 'src/schema/tables/creation.table.js';

/** The photos of a creation, in their order. */
@Table('creation_asset')
export class CreationAssetTable {
  @ForeignKeyColumn(() => CreationTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: false })
  creationId!: string;

  @ForeignKeyColumn(() => AssetTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true })
  assetId!: string;

  @Column({ type: 'smallint' })
  position!: number;
}
