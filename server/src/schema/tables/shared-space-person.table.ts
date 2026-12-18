import {
  AfterDeleteTrigger,
  Check,
  Column,
  CreateDateColumn,
  ForeignKeyColumn,
  Index,
  PrimaryGeneratedColumn,
  Table,
  Timestamp,
  UpdateDateColumn,
  type Generated,
} from '@immich/sql-tools';
import { UpdateIdColumn, UpdatedAtTrigger } from 'src/decorators.js';
import { shared_space_person_delete_audit } from 'src/schema/functions.js';
import { AssetFaceTable } from 'src/schema/tables/asset-face.table.js';
import { FaceIdentityTable } from 'src/schema/tables/face-identity.table.js';
import { SharedSpaceTable } from 'src/schema/tables/shared-space.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';

@Table('shared_space_person')
@UpdatedAtTrigger('shared_space_person_updatedAt')
// Space people sync (specs/2026-12-04-space-people-sync-design.md): a person deleted while its space still exists is
// audited for the delete stream; a cascade from the space's own delete is not.
@AfterDeleteTrigger({
  name: 'shared_space_person_delete_audit',
  scope: 'statement',
  function: shared_space_person_delete_audit,
  referencingOldTableAs: 'old',
})
@Index({ name: 'shared_space_person_spaceId_idx', columns: ['spaceId'] })
@Index({
  name: 'shared_space_person_space_name_idx',
  expression: `"spaceId", "isHidden", NULLIF(BTRIM("name"), ''), (CASE WHEN NULLIF(BTRIM("name"), '') IS NULL THEN "assetCount" END) DESC, "id"`,
})
@Index({
  name: 'shared_space_person_spaceId_identityId_key',
  columns: ['spaceId', 'identityId'],
  unique: true,
  where: '"identityId" IS NOT NULL',
})
@Index({
  name: 'shared_space_person_identityId_spaceId_idx',
  columns: ['identityId', 'spaceId'],
  where: '"identityId" IS NOT NULL',
})
@Check({
  name: 'shared_space_person_representativeFaceSource_chk',
  expression: `"representativeFaceSource" IN ('auto', 'manual')`,
})
export class SharedSpacePersonTable {
  @PrimaryGeneratedColumn()
  id!: Generated<string>;

  @ForeignKeyColumn(() => SharedSpaceTable, { onDelete: 'CASCADE', index: false })
  spaceId!: string;

  @Column({ default: '', type: 'character varying' })
  name!: Generated<string>;

  @ForeignKeyColumn(() => AssetFaceTable, { onDelete: 'SET NULL', nullable: true })
  representativeFaceId!: string | null;

  @Column({ type: 'character varying', default: 'auto' })
  representativeFaceSource!: Generated<'auto' | 'manual'>;

  @Column({ type: 'boolean', default: false })
  isHidden!: Generated<boolean>;

  @Column({ type: 'character varying', default: 'person' })
  type!: Generated<string>;

  @Column({ type: 'date', nullable: true })
  birthDate!: string | null;

  @Column({ type: 'integer', default: 0 })
  faceCount!: Generated<number>;

  @Column({ type: 'integer', default: 0 })
  assetCount!: Generated<number>;

  @ForeignKeyColumn(() => FaceIdentityTable, { onDelete: 'SET NULL', nullable: true, index: false })
  identityId!: string | null;

  @Column({ type: 'character varying', default: 'none' })
  nameSource!: Generated<string>;

  @Column({ type: 'character varying', nullable: true })
  nameSourceProfileType!: string | null;

  @Column({ type: 'uuid', nullable: true })
  nameSourceProfileId!: string | null;

  @Column({ type: 'timestamp with time zone', nullable: true })
  nameSourceUpdatedAt!: Timestamp | null;

  // Who typed a manual name. A value crosses to another space only while this user is a member there (#1317).
  @ForeignKeyColumn(() => UserTable, { onDelete: 'SET NULL', nullable: true, index: false })
  nameSetById!: string | null;

  @Column({ type: 'character varying', default: 'none' })
  birthDateSource!: Generated<string>;

  @Column({ type: 'character varying', nullable: true })
  birthDateSourceProfileType!: string | null;

  @Column({ type: 'uuid', nullable: true })
  birthDateSourceProfileId!: string | null;

  @Column({ type: 'timestamp with time zone', nullable: true })
  birthDateSourceUpdatedAt!: Timestamp | null;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'SET NULL', nullable: true, index: false })
  birthDateSetById!: string | null;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;

  @UpdateDateColumn()
  updatedAt!: Generated<Timestamp>;

  @UpdateIdColumn({ index: true })
  updateId!: Generated<string>;
}
