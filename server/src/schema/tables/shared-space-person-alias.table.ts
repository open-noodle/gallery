import {
  AfterDeleteTrigger,
  BeforeUpdateTrigger,
  Column,
  ForeignKeyColumn,
  Table,
  type Generated,
} from '@immich/sql-tools';
import { UpdateIdColumn } from 'src/decorators.js';
import { gallery_bump_update_id, shared_space_person_alias_delete_audit } from 'src/schema/functions.js';
import { SharedSpacePersonTable } from 'src/schema/tables/shared-space-person.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';

@Table('shared_space_person_alias')
// Space people sync (specs/2026-12-04-space-people-sync-design.md): updateId moves on every write, deletes are
// audited.
@BeforeUpdateTrigger({
  name: 'shared_space_person_alias_bump_update_id',
  scope: 'row',
  function: gallery_bump_update_id,
})
@AfterDeleteTrigger({
  name: 'shared_space_person_alias_delete_audit',
  scope: 'statement',
  function: shared_space_person_alias_delete_audit,
  referencingOldTableAs: 'old',
})
export class SharedSpacePersonAliasTable {
  @ForeignKeyColumn(() => SharedSpacePersonTable, { onDelete: 'CASCADE', primary: true, index: false })
  personId!: string;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', primary: true })
  userId!: string;

  @Column({ type: 'character varying' })
  alias!: string;

  @UpdateIdColumn({ index: true })
  updateId!: Generated<string>;
}
