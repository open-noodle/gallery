import {
  Column,
  CreateDateColumn,
  ForeignKeyColumn,
  PrimaryGeneratedColumn,
  Table,
  Timestamp,
  type Generated,
} from '@immich/sql-tools';
import type { FamilyChangeInverse, FamilyChangeTouched } from 'src/gallery/utils/family-change.js';
import { FamilyTreeTable } from 'src/schema/tables/family-tree.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';

// Undo, kept 24 hours. Identity ids and portrait bytes are in the two tables beside it, so a merge can move them.
@Table('family_tree_change')
export class FamilyTreeChangeTable {
  @PrimaryGeneratedColumn()
  id!: Generated<string>;

  @ForeignKeyColumn(() => FamilyTreeTable, { onDelete: 'CASCADE' })
  treeId!: string;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', index: false })
  actorId!: string;

  @Column({ type: 'integer' })
  revision!: number;

  @Column({ type: 'jsonb' })
  inverse!: FamilyChangeInverse;

  @Column({ type: 'jsonb' })
  touched!: FamilyChangeTouched;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}
