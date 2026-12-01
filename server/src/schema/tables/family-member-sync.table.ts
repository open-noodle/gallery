import {
  Check,
  CreateDateColumn,
  ForeignKeyColumn,
  PrimaryGeneratedColumn,
  Table,
  Timestamp,
  Unique,
  type Generated,
} from '@immich/sql-tools';
import { FamilyMemberTable } from 'src/schema/tables/family-member.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';

// Two members in different trees kept in step. It holds only while its maker can edit both trees, checked on every
// write that would cross it; nothing is cached and losing a role needs no hook.
@Table('family_member_sync')
@Unique({ columns: ['memberAId', 'memberBId'] })
@Check({ name: 'family_member_sync_order_chk', expression: `"memberAId" < "memberBId"` })
export class FamilyMemberSyncTable {
  @PrimaryGeneratedColumn()
  id!: Generated<string>;

  @ForeignKeyColumn(() => FamilyMemberTable, { onDelete: 'CASCADE', index: false })
  memberAId!: string;

  @ForeignKeyColumn(() => FamilyMemberTable, { onDelete: 'CASCADE' })
  memberBId!: string;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE' })
  linkedById!: string;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}
