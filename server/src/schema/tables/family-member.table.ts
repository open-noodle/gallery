import {
  Column,
  ForeignKeyColumn,
  PrimaryGeneratedColumn,
  Table,
  Unique,
  type Generated,
} from '@immich/sql-tools';
import { FamilyTreeTable } from 'src/schema/tables/family-tree.table.js';

// A person in one tree. `version` is the tree revision of the last user edit; background work never touches it.
@Table('family_member')
// Target of the composite foreign keys that keep a relationship inside one tree.
@Unique({ columns: ['treeId', 'id'] })
export class FamilyMemberTable {
  @PrimaryGeneratedColumn()
  id!: Generated<string>;

  @ForeignKeyColumn(() => FamilyTreeTable, { onDelete: 'CASCADE', index: false })
  treeId!: string;

  @Column({ type: 'character varying', default: '' })
  name!: Generated<string>;

  // A place kept for somebody who has not been named yet, not merely a person without a name.
  @Column({ type: 'boolean', default: false })
  isPlaceholder!: Generated<boolean>;

  // YYYY, YYYY-MM or YYYY-MM-DD: a Postgres date cannot hold a bare year.
  @Column({ type: 'character varying', nullable: true })
  born!: string | null;

  @Column({ type: 'character varying', nullable: true })
  died!: string | null;

  @Column({ type: 'boolean', default: false })
  bornApprox!: Generated<boolean>;

  @Column({ type: 'boolean', default: false })
  diedApprox!: Generated<boolean>;

  @Column({ type: 'boolean', default: false })
  isDeceased!: Generated<boolean>;

  @Column({ type: 'text', default: '' })
  notes!: Generated<string>;

  @Column({ type: 'integer', default: 0 })
  version!: Generated<number>;
}
