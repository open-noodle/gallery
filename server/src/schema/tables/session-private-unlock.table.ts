import { Column, CreateDateColumn, ForeignKeyColumn, Table, Timestamp, type Generated } from '@immich/sql-tools';
import { SessionTable } from 'src/schema/tables/session.table.js';

// gallery-fork: a session whose private photos are shown. Its own unlock, not the Locked Folder's session.pinExpiresAt:
// fixed at unlock, no top-up. `expiresAt` null means until locked. Logout, session cleanup and user deletion remove it
// through the cascade; a PIN change removes it through user_pin_code_private_lock.
@Table('session_private_unlock')
export class SessionPrivateUnlockTable {
  @ForeignKeyColumn(() => SessionTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: false })
  sessionId!: string;

  @Column({ type: 'timestamp with time zone', nullable: true })
  expiresAt!: Timestamp | null;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}
