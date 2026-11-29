import {
  Check,
  Column,
  ForeignKeyColumn,
  ForeignKeyConstraint,
  PrimaryGeneratedColumn,
  Table,
  type Generated,
} from '@immich/sql-tools';
import { FamilyPartnershipStatus } from 'src/gallery/enum.js';
import { FamilyMemberTable } from 'src/schema/tables/family-member.table.js';
import { FamilyTreeTable } from 'src/schema/tables/family-tree.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';

@Table('family_partnership')
@ForeignKeyConstraint({
  columns: ['treeId', 'memberAId'],
  referenceTable: () => FamilyMemberTable,
  referenceColumns: ['treeId', 'id'],
  onDelete: 'CASCADE',
})
@ForeignKeyConstraint({
  columns: ['treeId', 'memberBId'],
  referenceTable: () => FamilyMemberTable,
  referenceColumns: ['treeId', 'id'],
  onDelete: 'CASCADE',
})
@Check({ name: 'family_partnership_members_chk', expression: `"memberAId" != "memberBId"` })
export class FamilyPartnershipTable {
  @PrimaryGeneratedColumn()
  id!: Generated<string>;

  @ForeignKeyColumn(() => FamilyTreeTable, { onDelete: 'CASCADE', index: false })
  treeId!: string;

  @Column({ type: 'uuid' })
  memberAId!: string;

  @Column({ type: 'uuid' })
  memberBId!: string;

  @Column({ type: 'character varying', default: 'partnered' })
  status!: Generated<FamilyPartnershipStatus>;

  @Column({ type: 'character varying', nullable: true })
  startDate!: string | null;

  @Column({ type: 'character varying', nullable: true })
  endDate!: string | null;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'SET NULL', nullable: true, index: false })
  createdById!: string | null;

  @Column({ type: 'integer', default: 0 })
  version!: Generated<number>;
}
