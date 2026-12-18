import {
  AfterDeleteTrigger,
  AfterUpdateTrigger,
  BeforeUpdateTrigger,
  CreateDateColumn,
  ForeignKeyColumn,
  Table,
  Timestamp,
  type Generated,
} from '@immich/sql-tools';
import { UpdateIdColumn } from 'src/decorators.js';
import {
  face_identity_favorite_delete_audit,
  face_identity_favorite_update_audit,
  gallery_bump_update_id,
} from 'src/schema/functions.js';
import { FaceIdentityTable } from 'src/schema/tables/face-identity.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';

// A user's favorite for a face identity they hold no person of: the fallback behind person."isFavorite", which wins
// whenever the user owns a person linked to the identity (specs/2026-11-20-favorite-space-people-design.md).
// Keyed by (userId, identityId), the same key as person_identity's unique index.
@Table('face_identity_favorite')
// Space people sync (specs/2026-12-04-space-people-sync-design.md): updateId moves on every write, deletes are
// audited, and a key rewritten in place audits the old key.
@BeforeUpdateTrigger({ name: 'face_identity_favorite_bump_update_id', scope: 'row', function: gallery_bump_update_id })
@AfterDeleteTrigger({
  name: 'face_identity_favorite_delete_audit',
  scope: 'statement',
  function: face_identity_favorite_delete_audit,
  referencingOldTableAs: 'old',
})
@AfterUpdateTrigger({
  name: 'face_identity_favorite_update_audit',
  scope: 'row',
  function: face_identity_favorite_update_audit,
})
export class FaceIdentityFavoriteTable {
  // index: false, userId leads the composite PK, so its btree already serves "my favorites".
  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: false })
  userId!: string;

  @ForeignKeyColumn(() => FaceIdentityTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true })
  identityId!: string;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;

  @UpdateIdColumn({ index: true })
  updateId!: Generated<string>;
}
