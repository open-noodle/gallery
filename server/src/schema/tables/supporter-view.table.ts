import { Column, ForeignKeyColumn, Table, type Generated, type Timestamp } from '@immich/sql-tools';
import { UserTable } from 'src/schema/tables/user.table.js';

// gallery-fork: each member's own side of the supporter corner (specs/2026-12-21-supporter-program-design.md):
// when they first saw Gallery, "Not now", the design they see today and the last nudge.
@Table('supporter_view')
export class SupporterViewTable {
  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: false })
  userId!: string;

  @Column({ type: 'timestamp with time zone' })
  firstSeenAt!: Timestamp;

  @Column({ type: 'timestamp with time zone', nullable: true })
  notNowAt!: Timestamp | null;

  @Column({ type: 'character varying' })
  design!: string;

  @Column({ type: 'smallint' })
  flower!: number;

  @Column({ type: 'date', nullable: true })
  lastOpenedDay!: string | null;

  @Column({ type: 'timestamp with time zone', nullable: true })
  lastNudgeAt!: Timestamp | null;

  @Column({ type: 'boolean', default: false })
  gaveSmall!: Generated<boolean>;
}
