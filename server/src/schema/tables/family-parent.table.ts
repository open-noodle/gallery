import {
  Check,
  Column,
  ForeignKeyColumn,
  ForeignKeyConstraint,
  PrimaryColumn,
  Table,
  type Generated,
} from '@immich/sql-tools';
import { FamilyParentKind } from 'src/gallery/enum.js';
import { FamilyMemberTable } from 'src/schema/tables/family-member.table.js';
import { FamilyTreeTable } from 'src/schema/tables/family-tree.table.js';

// Parents belong to the child, not to a couple, so any number is possible. At most two are main (drawn solid).
@Table('family_parent')
@ForeignKeyConstraint({
  columns: ['treeId', 'childId'],
  referenceTable: () => FamilyMemberTable,
  referenceColumns: ['treeId', 'id'],
  onDelete: 'CASCADE',
})
@ForeignKeyConstraint({
  columns: ['treeId', 'parentId'],
  referenceTable: () => FamilyMemberTable,
  referenceColumns: ['treeId', 'id'],
  onDelete: 'CASCADE',
})
@Check({ name: 'family_parent_members_chk', expression: `"childId" != "parentId"` })
export class FamilyParentTable {
  @ForeignKeyColumn(() => FamilyTreeTable, { onDelete: 'CASCADE', index: false })
  treeId!: string;

  @PrimaryColumn({ type: 'uuid' })
  childId!: string;

  @PrimaryColumn({ type: 'uuid' })
  parentId!: string;

  @Column({ type: 'character varying', nullable: true })
  kind!: FamilyParentKind | null;

  @Column({ type: 'boolean' })
  isMain!: boolean;

  @Column({ type: 'integer', default: 0 })
  sortOrder!: Generated<number>;

  @Column({ type: 'integer', default: 0 })
  version!: Generated<number>;
}
