import {
  Column,
  ForeignKeyColumn,
  PrimaryColumn,
  Table,
} from '@immich/sql-tools';
import { FaceIdentityTable } from 'src/schema/tables/face-identity.table.js';
import { FamilyTreeChangeTable } from 'src/schema/tables/family-tree-change.table.js';
import { SharedSpaceTable } from 'src/schema/tables/shared-space.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';

@Table('family_tree_change_photo')
export class FamilyTreeChangePhotoTable {
  @ForeignKeyColumn(() => FamilyTreeChangeTable, { onDelete: 'CASCADE', primary: true, index: false })
  changeId!: string;

  @PrimaryColumn({ type: 'uuid' })
  memberId!: string;

  @ForeignKeyColumn(() => FaceIdentityTable, { onDelete: 'CASCADE' })
  identityId!: string;

  // The scope it was linked through: that space, or linkedById's own person. viaSpace stays true when the space is
  // deleted, so the link is never mistaken for a personal one.
  @ForeignKeyColumn(() => UserTable, { onDelete: 'SET NULL', nullable: true, index: false })
  linkedById!: string | null;

  @Column({ type: 'boolean' })
  viaSpace!: boolean;

  @ForeignKeyColumn(() => SharedSpaceTable, { onDelete: 'SET NULL', nullable: true, index: false })
  spaceId!: string | null;
}
