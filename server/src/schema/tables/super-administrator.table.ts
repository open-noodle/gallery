import {
  Column,
  CreateDateColumn,
  ForeignKeyColumn,
  Index,
  PrimaryGeneratedColumn,
  Table,
  type Generated,
  type Timestamp,
} from '@immich/sql-tools';
import { UserTable } from 'src/schema/tables/user.table.js';

/** A value before and after a change. A date is an ISO string; an absent value is null. */
export type SuperAdministratorAuditChange = {
  from: string | number | boolean | null;
  to: string | number | boolean | null;
};

// What a log entry adds to its operation: the fields an edit set, with their values before and after where the server
// knows them, the member and role a membership change affected, the number of photos added or removed, the album a
// Space link concerned, or the name of something since deleted.
export type SuperAdministratorAuditDetails = {
  fields?: string[];
  changes?: Record<string, SuperAdministratorAuditChange>;
  userId?: string;
  role?: string;
  previousRole?: string;
  count?: number;
  albumId?: string;
  personId?: string;
  libraryId?: string;
  name?: string;
};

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

@Table('super_administrator_activity')
@Index({ columns: ['createdAt'] })
export class SuperAdministratorActivityTable {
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

  // What changed, where the operation alone does not say (SuperAdministratorAuditDetails).
  @Column({ type: 'jsonb', nullable: true })
  details!: SuperAdministratorAuditDetails | null;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}
