import {
  AfterDeleteTrigger,
  AfterInsertTrigger,
  Column,
  CreateDateColumn,
  ForeignKeyColumn,
  Table,
  Timestamp,
  UpdateDateColumn,
  type Generated,
} from '@immich/sql-tools';
import { CreateIdColumn, UpdateIdColumn, UpdatedAtTrigger } from 'src/decorators.js';
import { SharedSpaceRole } from 'src/enum.js';
import {
  shared_space_member_after_insert,
  shared_space_member_after_insert_album,
  shared_space_member_after_insert_library,
  shared_space_member_delete_album_audit,
  shared_space_member_delete_audit,
  shared_space_member_delete_library_audit,
} from 'src/schema/functions.js';
import { SharedSpaceRoleTable } from 'src/schema/tables/shared-space-role.table.js';
import { SharedSpaceTable } from 'src/schema/tables/shared-space.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';

@Table('shared_space_member')
@UpdatedAtTrigger('shared_space_member_updatedAt')
// Bumps the parent shared_space row's updateId so members joining a space cause
// the space row to re-emit on next sync.
@AfterInsertTrigger({
  name: 'shared_space_member_after_insert',
  scope: 'statement',
  referencingNewTableAs: 'inserted_rows',
  function: shared_space_member_after_insert,
})
// Populates shared_space_album_user + bumps album.updateId for every album
// linked to the space the new member joined. Name-suffixed with `_album` so
// it sorts between shared_space_member_after_insert and _library in
// alphabetical trigger order. See
// specs/2026-06-15-space-albums-phase2a-server-sync-design.md.
@AfterInsertTrigger({
  name: 'shared_space_member_after_insert_album',
  scope: 'statement',
  referencingNewTableAs: 'inserted_rows',
  function: shared_space_member_after_insert_album,
})
// Populates library_user + bumps library.updateId for every library linked
// to the space the new member joined. Name-suffixed with `_library` so it
// sorts after shared_space_member_after_insert in alphabetical trigger order.
// See specs/2026-04-11-library-user-access-backfill-design.md.
@AfterInsertTrigger({
  name: 'shared_space_member_after_insert_library',
  scope: 'statement',
  referencingNewTableAs: 'inserted_rows',
  function: shared_space_member_after_insert_library,
})
// Always fires (no `when` clause). The function body distinguishes direct removal
// from cascade by checking whether the parent shared_space row still exists.
@AfterDeleteTrigger({
  scope: 'statement',
  function: shared_space_member_delete_audit,
  referencingOldTableAs: 'old',
})
// Second fan-out trigger: for each library linked to the space the member is
// leaving, emit a library_audit row iff the user has no other access path.
// Separate trigger (not merged into shared_space_member_delete_audit) so the
// two audit streams stay independent and the function bodies can be registered
// individually in migration_overrides.
@AfterDeleteTrigger({
  name: 'shared_space_member_delete_library_audit',
  scope: 'statement',
  function: shared_space_member_delete_library_audit,
  referencingOldTableAs: 'old',
})
// Third fan-out trigger: for each album linked to the space the member is
// leaving, emit a shared_space_album_user_audit row iff the user has no other
// access path. Mirrors shared_space_member_delete_library_audit for albums.
@AfterDeleteTrigger({
  name: 'shared_space_member_delete_album_audit',
  scope: 'statement',
  function: shared_space_member_delete_album_audit,
  referencingOldTableAs: 'old',
})
export class SharedSpaceMemberTable {
  @ForeignKeyColumn(() => SharedSpaceTable, { onDelete: 'CASCADE', primary: true, index: false })
  spaceId!: string;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', primary: true })
  userId!: string;

  @Column({ type: 'character varying', default: SharedSpaceRole.Viewer })
  role!: Generated<string>;

  // A custom role. While it is set, `role` holds the closest built-in role (projectRole in space-roles.ts).
  @ForeignKeyColumn(() => SharedSpaceRoleTable, { onDelete: 'SET NULL', nullable: true })
  roleId!: string | null;

  // What this member lets the space's roles do to the member's own photos (delegableCapabilities).
  @Column({ type: 'text', array: true, default: '{asset.edit}' })
  delegates!: Generated<string[]>;

  @CreateDateColumn()
  joinedAt!: Generated<Timestamp>;

  @Column({ type: 'boolean', default: true })
  showInTimeline!: Generated<boolean>;

  @Column({ type: 'boolean', default: true })
  sharePersonMetadata!: Generated<boolean>;

  // Shared favorites: this member's hearts on the Space's photos are visible to the other members. Off by default.
  @Column({ type: 'boolean', default: false })
  shareFavorites!: Generated<boolean>;

  @Column({ type: 'timestamp with time zone', nullable: true })
  lastViewedAt!: Timestamp | null;

  @CreateIdColumn({ index: true })
  createId!: Generated<string>;

  // NOTE: createdAt is functionally a duplicate of joinedAt. Both are populated by
  // `now()` defaults at insert time and should always be equal. The duplicate
  // exists because BaseSync's upsert/backfill helpers expect a `createdAt` column
  // by name, while `joinedAt` is the user-facing semantic name we don't want to
  // rename. A cleanup pass could unify these in a follow-up; out of scope for now.
  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;

  @UpdateIdColumn({ index: true })
  updateId!: Generated<string>;

  @UpdateDateColumn()
  updatedAt!: Generated<Timestamp>;
}
