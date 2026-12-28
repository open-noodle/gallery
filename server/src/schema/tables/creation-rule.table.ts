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
import type { CreationLook, CreationMake, CreationOften, CreationWhen } from 'src/enum.js';
import { UserTable } from 'src/schema/tables/user.table.js';

/**
What Gallery may make for somebody (specs/2026-12-24-creations-design.md). A row with a `fixedKey` is the switch of a
rule everybody has: only `isEnabled` counts, the rest is in FIXED_RULES. One without is a rule its owner wrote.
*/
@Table('creation_rule')
@Unique({ name: 'creation_rule_ownerId_fixedKey_uq', columns: ['ownerId', 'fixedKey'] })
export class CreationRuleTable {
  @PrimaryGeneratedColumn()
  id!: Generated<string>;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', index: false })
  ownerId!: string;

  @Column({ type: 'character varying', nullable: true })
  fixedKey!: string | null;

  @Column({ type: 'character varying', default: '' })
  name!: Generated<string>;

  @Column({ type: 'character varying' })
  when!: CreationWhen;

  // No foreign key: a person that is gone, merged or hidden makes the rule find nothing until another one is chosen.
  @Column({ type: 'uuid', nullable: true })
  personId!: string | null;

  @Column({ type: 'character varying', nullable: true })
  words!: string | null;

  @Column({ type: 'character varying' })
  make!: CreationMake;

  @Column({ type: 'character varying' })
  look!: CreationLook;

  @Column({ type: 'character varying' })
  often!: CreationOften;

  @Column({ type: 'boolean', default: true })
  isEnabled!: Generated<boolean>;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}
