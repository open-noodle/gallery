import { Column, ForeignKeyColumn, Table, type Generated, type Timestamp } from '@immich/sql-tools';
import { UserTable } from 'src/schema/tables/user.table.js';

/**
A user's setting for one notification kind (specs/2026-12-14-mobile-notifications-design.md, "Server storage"). A row
exists only while the value differs from the kind's default in src/gallery/utils/notification-kinds.ts, so a new kind
needs no migration and no row reads as the default.
*/
@Table('notification_preference')
export class NotificationPreferenceTable {
  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: false })
  userId!: string;

  @Column({ type: 'character varying', primary: true })
  kind!: string;

  @Column({ type: 'character varying' })
  value!: string;

  @Column({ type: 'timestamp with time zone', default: () => 'now()' })
  updatedAt!: Generated<Timestamp>;
}
