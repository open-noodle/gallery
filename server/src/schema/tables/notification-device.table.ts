import { Column, ForeignKeyColumn, Table, type Generated, type Timestamp } from '@immich/sql-tools';
import { NotificationDevicePermission, NotificationDevicePlatform } from 'src/enum.js';
import { SessionTable } from 'src/schema/tables/session.table.js';

/**
A signed-in phone that can show notifications (specs/2026-12-14-mobile-notifications-design.md, "Server storage"),
keyed by its session so signing out removes it. Written by the app's check-in, which reports the OS permission; a user
with a device that allows notifications and checked in recently is the only one the producers write rows for.
*/
@Table('notification_device')
export class NotificationDeviceTable {
  @ForeignKeyColumn(() => SessionTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: false })
  sessionId!: string;

  @Column({ type: 'character varying' })
  platform!: NotificationDevicePlatform;

  @Column({ type: 'character varying' })
  permission!: NotificationDevicePermission;

  @Column({ type: 'timestamp with time zone', default: () => 'now()' })
  registeredAt!: Generated<Timestamp>;

  @Column({ type: 'timestamp with time zone', default: () => 'now()' })
  lastSeenAt!: Generated<Timestamp>;
}
