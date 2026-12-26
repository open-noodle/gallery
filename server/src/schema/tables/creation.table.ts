import {
  Column,
  CreateDateColumn,
  ForeignKeyColumn,
  PrimaryGeneratedColumn,
  Table,
  type Generated,
  type Timestamp,
} from '@immich/sql-tools';
import type { CreationLook, CreationMake, CreationStatus, CreationWhen } from 'src/enum.js';
import { AssetTable } from 'src/schema/tables/asset.table.js';
import { CreationRuleTable } from 'src/schema/tables/creation-rule.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';

/**
Something a rule suggests: a recipe, not a picture. The client draws it from its photos (creation_asset), and only Save
makes a file, uploaded like any other photo. `savedAssetId` keeps that photo out of later creations.
*/
@Table('creation')
export class CreationTable {
  @PrimaryGeneratedColumn()
  id!: Generated<string>;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE' })
  ownerId!: string;

  @ForeignKeyColumn(() => CreationRuleTable, { onDelete: 'SET NULL', nullable: true })
  ruleId!: string | null;

  @Column({ type: 'character varying' })
  when!: CreationWhen;

  @Column({ type: 'character varying' })
  make!: CreationMake;

  @Column({ type: 'character varying' })
  look!: CreationLook;

  // The city or country, for a trip or a place.
  @Column({ type: 'character varying', nullable: true })
  place!: string | null;

  @Column({ type: 'character varying', default: 'open' })
  status!: Generated<CreationStatus>;

  @ForeignKeyColumn(() => AssetTable, { onDelete: 'SET NULL', onUpdate: 'CASCADE', nullable: true })
  savedAssetId!: string | null;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}
