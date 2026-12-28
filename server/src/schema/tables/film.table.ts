import {
  Column,
  CreateDateColumn,
  ForeignKeyColumn,
  PrimaryGeneratedColumn,
  Table,
  type Generated,
  type Timestamp,
} from '@immich/sql-tools';
import type { FilmStatus } from 'src/enum.js';
import { AssetTable } from 'src/schema/tables/asset.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';

/**
How far a film is. The film itself is an ordinary video in the library (`assetId`), and what it is made of travels with
the job. After a few days the row is no longer listed. It stays as long as the film does: that is how the rules of the
creations know a film.
*/
@Table('film')
export class FilmTable {
  @PrimaryGeneratedColumn()
  id!: Generated<string>;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE' })
  ownerId!: string;

  @Column({ type: 'character varying', default: '' })
  title!: Generated<string>;

  @Column({ type: 'character varying', default: 'making' })
  status!: Generated<FilmStatus>;

  @ForeignKeyColumn(() => AssetTable, { onDelete: 'SET NULL', onUpdate: 'CASCADE', nullable: true })
  assetId!: string | null;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}
