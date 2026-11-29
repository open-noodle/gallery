import {
  Column,
  CreateDateColumn,
  ForeignKeyColumn,
  PrimaryGeneratedColumn,
  Table,
  Timestamp,
  UpdateDateColumn,
  type Generated,
} from '@immich/sql-tools';
import { UpdateIdColumn, UpdatedAtTrigger } from 'src/decorators.js';
import { UserTable } from 'src/schema/tables/user.table.js';

// Family trees (specs/2026-11-29-family-trees-design.md). A tree owns its members, partnerships and parent links.
@Table('family_tree')
@UpdatedAtTrigger('family_tree_updatedAt')
export class FamilyTreeTable {
  @PrimaryGeneratedColumn()
  id!: Generated<string>;

  @Column({ type: 'character varying' })
  name!: string;

  // SET NULL is a backstop: handleUserDelete hands the tree over first, and a direct SQL delete must not lose it.
  @ForeignKeyColumn(() => UserTable, { onDelete: 'SET NULL', nullable: true })
  ownerId!: string | null;

  // Bumped by every user edit and every write that crosses in from a linked tree.
  @Column({ type: 'integer', default: 0 })
  revision!: Generated<number>;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;

  @UpdateDateColumn()
  updatedAt!: Generated<Timestamp>;

  // The shared updated_at() trigger function writes it.
  @UpdateIdColumn({ index: true })
  updateId!: Generated<string>;
}
