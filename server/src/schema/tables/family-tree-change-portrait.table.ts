import {
  Column,
  ForeignKeyColumn,
  PrimaryColumn,
  Table,
} from '@immich/sql-tools';
import { FamilyTreeChangeTable } from 'src/schema/tables/family-tree-change.table.js';

@Table('family_tree_change_portrait')
export class FamilyTreeChangePortraitTable {
  @ForeignKeyColumn(() => FamilyTreeChangeTable, { onDelete: 'CASCADE', primary: true, index: false })
  changeId!: string;

  @PrimaryColumn({ type: 'uuid' })
  memberId!: string;

  @Column({ type: 'bytea' })
  data!: Buffer;

  @Column({ type: 'character varying' })
  contentType!: string;

  @Column({ type: 'character varying' })
  checksum!: string;
}
