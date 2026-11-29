import {
  CreateDateColumn,
  ForeignKeyColumn,
  Table,
  Timestamp,
  type Generated,
} from '@immich/sql-tools';
import { FamilyTreeTable } from 'src/schema/tables/family-tree.table.js';
import { SharedSpaceTable } from 'src/schema/tables/shared-space.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';

@Table('family_tree_space')
export class FamilyTreeSpaceTable {
  @ForeignKeyColumn(() => FamilyTreeTable, { onDelete: 'CASCADE', primary: true, index: false })
  treeId!: string;

  @ForeignKeyColumn(() => SharedSpaceTable, { onDelete: 'CASCADE', primary: true })
  spaceId!: string;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'SET NULL', nullable: true })
  addedById!: string | null;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}
