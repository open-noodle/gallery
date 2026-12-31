import {
  Column,
  CreateDateColumn,
  ForeignKeyColumn,
  PrimaryGeneratedColumn,
  Table,
  Timestamp,
  type Generated,
} from '@immich/sql-tools';
import { SharedSpaceTable } from 'src/schema/tables/shared-space.table.js';

// A space's custom role: a named set of SpaceCapability values (src/gallery/utils/space-roles.ts).
@Table('shared_space_role')
export class SharedSpaceRoleTable {
  @PrimaryGeneratedColumn()
  id!: Generated<string>;

  @ForeignKeyColumn(() => SharedSpaceTable, { onDelete: 'CASCADE' })
  spaceId!: string;

  @Column({ type: 'text' })
  name!: string;

  @Column({ type: 'text', array: true, default: '{}' })
  capabilities!: Generated<string[]>;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}
