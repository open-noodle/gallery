import {
  Column,
  ForeignKeyColumn,
  Table,
  Timestamp,
  UpdateDateColumn,
  type Generated,
} from '@immich/sql-tools';
import { FamilyMemberTable } from 'src/schema/tables/family-member.table.js';

// Uploaded portraits live in the database: they outlive any one user's storage folder, work the same on disk and S3,
// and are in database backups. No updated_at trigger, since the table has no updateId.
@Table('family_member_portrait')
export class FamilyMemberPortraitTable {
  @ForeignKeyColumn(() => FamilyMemberTable, { onDelete: 'CASCADE', primary: true, index: false })
  memberId!: string;

  @Column({ type: 'bytea' })
  data!: Buffer;

  @Column({ type: 'character varying' })
  contentType!: string;

  @Column({ type: 'character varying' })
  checksum!: string;

  @UpdateDateColumn()
  updatedAt!: Generated<Timestamp>;
}
