import {
  Column,
  ForeignKeyColumn,
  ForeignKeyConstraint,
  Table,
} from '@immich/sql-tools';
import { FamilyMemberTable } from 'src/schema/tables/family-member.table.js';
import { FamilyTreeTable } from 'src/schema/tables/family-tree.table.js';

// The member whose line a tree opens on. A table of its own because PostgreSQL 14 cannot SET NULL one column of a
// composite key.
@Table('family_tree_opening')
@ForeignKeyConstraint({
  columns: ['treeId', 'memberId'],
  referenceTable: () => FamilyMemberTable,
  referenceColumns: ['treeId', 'id'],
  onDelete: 'CASCADE',
})
export class FamilyTreeOpeningTable {
  @ForeignKeyColumn(() => FamilyTreeTable, { onDelete: 'CASCADE', primary: true, index: false })
  treeId!: string;

  @Column({ type: 'uuid' })
  memberId!: string;
}
