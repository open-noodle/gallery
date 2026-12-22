import { Column, CreateDateColumn, ForeignKeyColumn, Table, Timestamp, type Generated } from '@immich/sql-tools';
import { UserTable } from 'src/schema/tables/user.table.js';

// gallery-fork: supporter keys redeemed on this Gallery (specs/2026-12-21-supporter-program-design.md).
// userId is the member who redeemed it; null for keys restored from the key file after a database wipe.
@Table('supporter_key')
export class SupporterKeyTable {
  @Column({ type: 'text', primary: true })
  keyId!: string;

  @Column({ type: 'text' })
  key!: string;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'SET NULL', onUpdate: 'CASCADE', nullable: true })
  userId!: string | null;

  @CreateDateColumn()
  redeemedAt!: Generated<Timestamp>;
}
