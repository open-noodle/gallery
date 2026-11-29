import {
  Column,
  ForeignKeyColumn,
  Table,
} from '@immich/sql-tools';
import { FaceIdentityTable } from 'src/schema/tables/face-identity.table.js';
import { FamilyMemberTable } from 'src/schema/tables/family-member.table.js';
import { SharedSpaceTable } from 'src/schema/tables/shared-space.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';

// Which recognised person a member is. Every reader resolves the identity with their own access.
@Table('family_member_photo')
export class FamilyMemberPhotoTable {
  @ForeignKeyColumn(() => FamilyMemberTable, { onDelete: 'CASCADE', primary: true, index: false })
  memberId!: string;

  @ForeignKeyColumn(() => FaceIdentityTable, { onDelete: 'SET NULL', nullable: true })
  identityId!: string | null;

  // The scope it was linked through: that space, or linkedById's own person. viaSpace stays true when the space is
  // deleted, so the link is never mistaken for a personal one.
  @ForeignKeyColumn(() => UserTable, { onDelete: 'SET NULL', nullable: true, index: false })
  linkedById!: string | null;

  @Column({ type: 'boolean' })
  viaSpace!: boolean;

  @ForeignKeyColumn(() => SharedSpaceTable, { onDelete: 'SET NULL', nullable: true, index: false })
  spaceId!: string | null;
}
