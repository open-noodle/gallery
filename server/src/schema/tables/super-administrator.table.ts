import {
  Column,
  CreateDateColumn,
  ForeignKeyColumn,
  PrimaryColumn,
  PrimaryGeneratedColumn,
  Table,
  type Generated,
  type Timestamp,
} from '@immich/sql-tools';
import { UserTable } from 'src/schema/tables/user.table.js';

@Table('super_administrator')
export class SuperAdministratorTable {
  @PrimaryColumn({ type: 'uuid' })
  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', nullable: false })
  userId!: string;

  // The super-administrator who granted the role, or null for a server-local operator grant. No foreign key, so the
  // attribution stays after the grantor's account is removed.
  @Column({ type: 'uuid', nullable: true })
  grantedById!: string | null;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}

@Table('super_administrator_context')
export class SuperAdministratorContextTable {
  @PrimaryColumn({ type: 'uuid' })
  sessionId!: string;

  @Column({ type: 'uuid' })
  actorId!: string;

  @Column({ type: 'text' })
  tokenHash!: string;

  @Column({ type: 'timestamp with time zone' })
  expiresAt!: Timestamp;
}

@Table('super_administrator_audit')
export class SuperAdministratorAuditTable {
  @PrimaryGeneratedColumn()
  id!: Generated<string>;

  // Keep the attribution even after the associated users or photo are deleted.
  @Column({ type: 'uuid' })
  actorId!: string;

  // The subject account: the asset owner for content changes, the affected account for role changes.
  @Column({ type: 'uuid', nullable: true })
  ownerId!: string | null;

  @Column({ type: 'uuid', nullable: true })
  assetId!: string | null;

  @Column({ type: 'text' })
  operation!:
    | 'context.enter'
    | 'context.exit'
    | 'role.grant'
    | 'role.revoke'
    | 'role.grant.operator'
    | 'role.revoke.operator'
    | 'asset.date.update';

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}
