import {
  Column,
  CreateDateColumn,
  ForeignKeyColumn,
  PrimaryGeneratedColumn,
  Table,
  Unique,
  type Generated,
  type Timestamp,
} from '@immich/sql-tools';
import { UserTable } from 'src/schema/tables/user.table.js';

// The pictures someone uploaded to use as stickers in the photo editor and on collages. Small PNG files, kept in the
// database so that they are backed up and deleted with their owner.
@Table('user_sticker')
@Unique({ columns: ['ownerId', 'checksum'] })
export class UserStickerTable {
  @PrimaryGeneratedColumn()
  id!: Generated<string>;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', index: false })
  ownerId!: string;

  @Column({ type: 'bytea' })
  picture!: Buffer;

  /** The same picture uploaded twice, or again after a lost answer, is one sticker. */
  @Column({ type: 'bytea' })
  checksum!: Buffer;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}
