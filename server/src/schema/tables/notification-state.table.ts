import { Column, ForeignKeyColumn, Table, type Timestamp } from '@immich/sql-tools';
import { UserTable } from 'src/schema/tables/user.table.js';

/**
Where a notification producer left off for one user and kind (specs/2026-12-14-mobile-notifications-design.md,
"Producers"): the memory producer's watermark, the cleanup producer's last queue counts.
*/
@Table('notification_state')
export class NotificationStateTable {
  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: false })
  userId!: string;

  @Column({ type: 'character varying', primary: true })
  kind!: string;

  @Column({ type: 'timestamp with time zone', nullable: true })
  watermark!: Timestamp | null;

  @Column({ type: 'jsonb', nullable: true })
  data!: Record<string, unknown> | null;
}
