import { Column, ForeignKeyColumn, Table, type Generated } from '@immich/sql-tools';
import { UserTable } from 'src/schema/tables/user.table.js';

// gallery-fork: a user's private mode setting. A fork table rather than user preferences: a stock server drops a
// preference key it does not know on the next save, and the table costs no upstream line. `unlockMinutes` null means
// "until I lock". The check never reads this; it gates only the controls and the mark and unlock endpoints.
@Table('user_private_mode')
export class UserPrivateModeTable {
  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: false })
  userId!: string;

  @Column({ type: 'boolean', default: false })
  enabled!: Generated<boolean>;

  @Column({ type: 'integer', nullable: true, default: 15 })
  unlockMinutes!: Generated<number | null>;
}
