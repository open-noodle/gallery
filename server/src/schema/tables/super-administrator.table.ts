import {
  Column,
  CreateDateColumn,
  ForeignKeyColumn,
  PrimaryGeneratedColumn,
  Table,
  type Generated,
  type Timestamp,
} from '@immich/sql-tools';
import { UserTable } from 'src/schema/tables/user.table.js';

@Table('super_administrator')
export class SuperAdministratorTable {
  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', primary: true, index: false })
  userId!: string;

  // The super-administrator who granted the role, or null for a server-local operator grant. No foreign key, so the
  // attribution stays after the grantor's account is removed.
  @Column({ type: 'uuid', nullable: true })
  grantedById!: string | null;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}

@Table('super_administrator_audit')
export class SuperAdministratorAuditTable {
  @PrimaryGeneratedColumn()
  id!: Generated<string>;

  // Keep the attribution even after the associated users or photo are deleted.
  @Column({ type: 'uuid' })
  actorId!: string;

  // The subject account: the content owner for content changes, the affected account for role changes.
  @Column({ type: 'uuid', nullable: true })
  ownerId!: string | null;

  // The asset, album, Space or account acted on.
  @Column({ type: 'uuid', nullable: true })
  targetId!: string | null;

  // A role change (role.grant, role.revoke and their .operator forms from the CLI), or the Permission a
  // super-administrator grant allowed on another user's content.
  @Column({ type: 'text' })
  operation!: string;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}
