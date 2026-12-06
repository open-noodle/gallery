import {
  AfterDeleteTrigger,
  AfterUpdateTrigger,
  BeforeUpdateTrigger,
  ForeignKeyColumn,
  Index,
  Table,
  type Generated,
} from '@immich/sql-tools';
import { UpdateIdColumn } from 'src/decorators.js';
import {
  gallery_bump_update_id,
  shared_space_person_face_delete_audit,
  shared_space_person_face_update_audit,
} from 'src/schema/functions.js';
import { AssetFaceTable } from 'src/schema/tables/asset-face.table.js';
import { SharedSpacePersonTable } from 'src/schema/tables/shared-space-person.table.js';

@Table('shared_space_person_face')
// Space people sync (specs/2026-12-04-space-people-sync-design.md): updateId moves on every write, deletes are
// audited, and a key rewritten in place audits the old key.
@BeforeUpdateTrigger({
  name: 'shared_space_person_face_bump_update_id',
  scope: 'row',
  function: gallery_bump_update_id,
})
@AfterDeleteTrigger({
  name: 'shared_space_person_face_delete_audit',
  scope: 'statement',
  function: shared_space_person_face_delete_audit,
  referencingOldTableAs: 'old',
})
@AfterUpdateTrigger({
  name: 'shared_space_person_face_update_audit',
  scope: 'row',
  function: shared_space_person_face_update_audit,
})
@Index({ name: 'shared_space_person_face_assetFaceId_idx', columns: ['assetFaceId'] })
export class SharedSpacePersonFaceTable {
  @ForeignKeyColumn(() => SharedSpacePersonTable, { onDelete: 'CASCADE', primary: true, index: false })
  personId!: string;

  @ForeignKeyColumn(() => AssetFaceTable, { onDelete: 'CASCADE', primary: true })
  assetFaceId!: string;

  @UpdateIdColumn({ index: true })
  updateId!: Generated<string>;
}
