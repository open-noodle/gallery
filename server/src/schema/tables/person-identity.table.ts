import {
  AfterDeleteTrigger,
  AfterUpdateTrigger,
  BeforeUpdateTrigger,
  Column,
  ForeignKeyColumn,
  Index,
  Table,
  type Generated,
  type Timestamp,
} from '@immich/sql-tools';
import { UpdateIdColumn } from 'src/decorators.js';
import {
  gallery_bump_update_id,
  person_identity_delete_audit,
  person_identity_update_audit,
} from 'src/schema/functions.js';
import { FaceIdentityTable } from 'src/schema/tables/face-identity.table.js';
import { PersonGroupTable } from 'src/schema/tables/person-group.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';

// The face identity a person is linked to, kept beside upstream's person table so it stays
// upstream-shaped. Keyed by personGroupId: option M (person_personGroupId_key) makes a group hold
// exactly one person. ownerId mirrors person.ownerId so (ownerId, identityId) can stay unique.
// Readers join through person, so a row whose person was deleted ahead of its group is ignored.
@Table('person_identity')
// Space people sync (specs/2026-12-04-space-people-sync-design.md): updateId moves on every write, deletes are
// audited, and a key rewritten in place audits the old key.
@BeforeUpdateTrigger({ name: 'person_identity_bump_update_id', scope: 'row', function: gallery_bump_update_id })
@AfterDeleteTrigger({
  name: 'person_identity_delete_audit',
  scope: 'statement',
  function: person_identity_delete_audit,
  referencingOldTableAs: 'old',
})
@AfterUpdateTrigger({ name: 'person_identity_update_audit', scope: 'row', function: person_identity_update_audit })
@Index({ name: 'person_identity_ownerId_identityId_key', columns: ['ownerId', 'identityId'], unique: true })
export class PersonIdentityTable {
  @ForeignKeyColumn(() => PersonGroupTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: false })
  personGroupId!: string;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', index: false })
  ownerId!: string;

  @ForeignKeyColumn(() => FaceIdentityTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE' })
  identityId!: string;

  // Set when a member linked this person to another scope by hand (#1317); the cross-owner repair keeps those links.
  @Column({ type: 'timestamp with time zone', nullable: true })
  manualLinkAt!: Timestamp | null;

  @UpdateIdColumn({ index: true })
  updateId!: Generated<string>;
}
