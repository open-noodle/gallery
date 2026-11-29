import {
  Column,
  CreateDateColumn,
  ForeignKeyColumn,
  Table,
  Timestamp,
  type Generated,
} from '@immich/sql-tools';
import { FamilyTreeRole } from 'src/gallery/enum.js';
import { FamilyTreeTable } from 'src/schema/tables/family-tree.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';

@Table('family_tree_user')
export class FamilyTreeUserTable {
  @ForeignKeyColumn(() => FamilyTreeTable, { onDelete: 'CASCADE', primary: true, index: false })
  treeId!: string;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', primary: true })
  userId!: string;

  @Column({ type: 'character varying' })
  role!: FamilyTreeRole.Viewer | FamilyTreeRole.Editor;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}
