import {
  Column,
  ForeignKeyColumn,
  Table,
} from '@immich/sql-tools';
import { FaceIdentityTable } from 'src/schema/tables/face-identity.table.js';
import { SharedSpaceTable } from 'src/schema/tables/shared-space.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';

// Which recognised person a user said they are.
@Table('family_self')
export class FamilySelfTable {
  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', primary: true, index: false })
  userId!: string;

  @ForeignKeyColumn(() => FaceIdentityTable, { onDelete: 'CASCADE' })
  identityId!: string;

  @Column({ type: 'boolean' })
  viaSpace!: boolean;

  @ForeignKeyColumn(() => SharedSpaceTable, { onDelete: 'SET NULL', nullable: true, index: false })
  spaceId!: string | null;
}
