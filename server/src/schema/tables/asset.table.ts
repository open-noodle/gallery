import {
  AfterDeleteTrigger,
  AfterUpdateTrigger,
  Column,
  CreateDateColumn,
  DeleteDateColumn,
  ForeignKeyColumn,
  Index,
  PrimaryGeneratedColumn,
  Table,
  TriggerFunction,
  UpdateDateColumn,
  type Generated,
  type Timestamp,
} from '@immich/sql-tools';
import { UpdateIdColumn, UpdatedAtTrigger } from 'src/decorators.js';
import { AssetStatus, AssetType, AssetVisibility, ChecksumAlgorithm } from 'src/enum.js';
import { ASPECT_CLASS_SQL } from 'src/gallery/utils/aspect-class-sql.js';
import { CLEANUP_MONTH_DAY_INDEX_WHERE, MONTH_DAY_SQL } from 'src/gallery/utils/cleanup-sql.js';
import { asset_checksum_algorithm_enum, asset_visibility_enum, assets_status_enum } from 'src/schema/enums.js';
import {
  asset_delete_audit,
  asset_face_update_asset_state,
  asset_is_favorite_after_write,
  asset_library_delete_audit,
  asset_live_photo_private,
  asset_private_stand_in_deleted,
  asset_private_stand_in_touch,
} from 'src/schema/functions.js';
import { LibraryTable } from 'src/schema/tables/library.table.js';
import { StackTable } from 'src/schema/tables/stack.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';
import { ASSET_CHECKSUM_CONSTRAINT } from 'src/utils/database.js';

@Table('asset')
@UpdatedAtTrigger('asset_updatedAt')
@AfterDeleteTrigger({
  scope: 'statement',
  function: asset_delete_audit,
  referencingOldTableAs: 'old',
  when: 'pg_trigger_depth() = 0',
})
@AfterUpdateTrigger({
  scope: 'row',
  function: asset_face_update_asset_state,
  when: '(OLD."ownerId", OLD."visibility", OLD."deletedAt") IS DISTINCT FROM (NEW."ownerId", NEW."visibility", NEW."deletedAt")',
})
// Gallery-fork: emits per-asset library audit rows for deleted library assets
// (deleted directly or via cascade from a `library` DELETE). Depth guard keeps
// emission to a single statement-level pass per cascade chain.
@AfterDeleteTrigger({
  name: 'asset_library_delete_audit',
  scope: 'statement',
  function: asset_library_delete_audit,
  referencingOldTableAs: 'old',
  when: 'pg_trigger_depth() <= 1',
})
// Gallery-fork: a write to "isFavorite" from outside the fork's triggers (a stock Immich server)
// becomes the owner's asset_favorite row. Row level: transition tables rule out a column list, and a
// statement trigger would materialise every asset UPDATE.
@TriggerFunction({
  name: 'asset_is_favorite_after_write',
  timing: 'after',
  actions: ['insert', 'update'],
  scope: 'row',
  function: asset_is_favorite_after_write,
  when: 'pg_trigger_depth() = 0',
})
// Gallery-fork: a video half linked to a private still becomes private too (specs/2026-12-27-private-mode-design.md).
@TriggerFunction({
  name: 'asset_live_photo_private',
  timing: 'after',
  actions: ['update'],
  scope: 'row',
  function: asset_live_photo_private,
  when: 'NEW."livePhotoVideoId" IS NOT NULL AND OLD."livePhotoVideoId" IS DISTINCT FROM NEW."livePhotoVideoId"',
})
// Gallery-fork: the stacks, albums and Spaces a photo may stand in for are sent again when its trash state, visibility,
// date, stack, library, offline state or thumbnail changes, or when it is deleted (specs/2026-12-27-private-mode-design.md).
// Before delete for albums and Spaces, so the photo's links are still there to follow; after the statement for stacks.
@TriggerFunction({
  name: 'asset_private_stand_in_update',
  timing: 'after',
  actions: ['update'],
  scope: 'row',
  function: asset_private_stand_in_touch,
  when: 'pg_trigger_depth() = 0 AND ((OLD."deletedAt", OLD."status", OLD."visibility", OLD."fileCreatedAt", OLD."stackId", OLD."libraryId", OLD."isOffline") IS DISTINCT FROM (NEW."deletedAt", NEW."status", NEW."visibility", NEW."fileCreatedAt", NEW."stackId", NEW."libraryId", NEW."isOffline") OR (OLD."thumbhash" IS NULL) <> (NEW."thumbhash" IS NULL))',
})
@TriggerFunction({
  name: 'asset_private_stand_in_delete',
  timing: 'before',
  actions: ['delete'],
  scope: 'row',
  function: asset_private_stand_in_touch,
  when: 'pg_trigger_depth() = 0',
})
@TriggerFunction({
  name: 'asset_private_stand_in_deleted',
  timing: 'after',
  actions: ['delete'],
  scope: 'statement',
  function: asset_private_stand_in_deleted,
  referencingOldTableAs: 'old',
  when: 'pg_trigger_depth() = 0',
})
// Checksums must be unique per user and library
@Index({
  name: ASSET_CHECKSUM_CONSTRAINT,
  columns: ['ownerId', 'checksum'],
  unique: true,
  where: '"libraryId" IS NULL',
})
@Index({
  columns: ['ownerId', 'libraryId', 'checksum'],
  unique: true,
  where: '"libraryId" IS NOT NULL',
})
@Index({
  name: 'asset_localDateTime_idx',
  expression: `("localDateTime" at time zone 'UTC')::date`,
})
@Index({
  name: 'asset_localDateTime_month_idx',
  expression: `date_trunc('MONTH'::text, ("localDateTime" AT TIME ZONE 'UTC'::text)) AT TIME ZONE 'UTC'::text`,
})
// Gallery-fork: backs the filter panel's taken range (src/utils/asset-filter.ts).
@Index({ name: 'asset_localDateTime_range_idx', columns: ['localDateTime'] })
@Index({
  name: 'asset_libraryId_originalPath_idx',
  columns: ['libraryId', 'originalPath', 'id', 'isOffline', 'isExternal', 'status', 'fileModifiedAt'],
})
@Index({ columns: ['id', 'stackId'] })
@Index({ columns: ['ownerId', 'updateId'] })
@Index({
  name: 'asset_originalFilename_trigram_idx',
  using: 'gin',
  expression: 'f_unaccent("originalFileName") gin_trgm_ops',
})
@Index({
  name: 'asset_id_timeline_notDeleted_idx',
  columns: ['id'],
  where: `visibility = 'timeline' AND "deletedAt" IS NULL`,
})
// gallery-fork: Library Cleanup calendar/rewind — see specs/2026-09-23-library-cleanup-design.md
// The trailing "localDateTime" key lets the calendar count run as an index-only scan that reads the
// stored month-day value instead of evaluating the expression per row (p95 279 ms -> 25 ms at 500k assets).
@Index({
  name: 'asset_localMonthDay_idx',
  expression: `"ownerId", ${MONTH_DAY_SQL}, "localDateTime"`,
  where: CLEANUP_MONTH_DAY_INDEX_WHERE,
})
// gallery-fork: Library Cleanup keyset paging (bursts windows, screenshots, blurry). Same partial condition
// as asset_localMonthDay_idx, so only Cleanup queries (which repeat it as literals) can use it.
@Index({
  name: 'asset_cleanup_localDateTime_idx',
  columns: ['ownerId', 'localDateTime', 'id'],
  where: CLEANUP_MONTH_DAY_INDEX_WHERE,
})
@Index({ name: 'asset_aspectClass_idx', expression: ASPECT_CLASS_SQL })
// For all assets, each originalpath must be unique per user and library
export class AssetTable {
  @PrimaryGeneratedColumn()
  id!: Generated<string>;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', nullable: false })
  ownerId!: string;

  @Column()
  type!: AssetType;

  @Column()
  originalPath!: string;

  @Column({ type: 'timestamp with time zone', index: true })
  fileCreatedAt!: Timestamp;

  @Column({ type: 'timestamp with time zone' })
  fileModifiedAt!: Timestamp;

  @Column({ type: 'boolean', default: false })
  isFavorite!: Generated<boolean>;

  @Column({ type: 'integer', nullable: true })
  duration!: number | null;

  @Column({ type: 'bytea', index: true })
  checksum!: Buffer; // sha1 checksum

  @Column({ enum: asset_checksum_algorithm_enum })
  checksumAlgorithm!: ChecksumAlgorithm;

  @ForeignKeyColumn(() => AssetTable, { nullable: true, onUpdate: 'CASCADE', onDelete: 'SET NULL' })
  livePhotoVideoId!: string | null;

  @UpdateDateColumn()
  updatedAt!: Generated<Timestamp>;

  @CreateDateColumn({ index: true })
  createdAt!: Generated<Timestamp>;

  @Column({ index: true })
  originalFileName!: string;

  @Column({ type: 'bytea', nullable: true })
  thumbhash!: Buffer | null;

  @Column({ type: 'boolean', default: false })
  isOffline!: Generated<boolean>;

  @ForeignKeyColumn(() => LibraryTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', nullable: true })
  libraryId!: string | null;

  @Column({ type: 'boolean', default: false })
  isExternal!: Generated<boolean>;

  @DeleteDateColumn()
  deletedAt!: Timestamp | null;

  @Column({ type: 'timestamp with time zone' })
  localDateTime!: Timestamp;

  @ForeignKeyColumn(() => StackTable, { nullable: true, onDelete: 'SET NULL', onUpdate: 'CASCADE' })
  stackId!: string | null;

  @Column({ type: 'uuid', nullable: true, index: true })
  duplicateId!: string | null;

  @Column({ enum: assets_status_enum, default: AssetStatus.Active })
  status!: Generated<AssetStatus>;

  @UpdateIdColumn({ index: true })
  updateId!: Generated<string>;

  @Column({ enum: asset_visibility_enum, default: AssetVisibility.Timeline })
  visibility!: Generated<AssetVisibility>;

  @Column({ type: 'integer', nullable: true })
  width!: number | null;

  @Column({ type: 'integer', nullable: true })
  height!: number | null;

  @Column({ type: 'boolean', default: false })
  isEdited!: Generated<boolean>;
}
