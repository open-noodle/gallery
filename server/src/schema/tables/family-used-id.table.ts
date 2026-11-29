import { Column, PrimaryColumn, Table } from '@immich/sql-tools';

// Every id a tree has ever used for a person or partnership, kept after it is removed and after the tree is deleted.
// Ids come from clients, so without this an id once seen could be tried in another tree to learn whether it still exists.
@Table('family_used_id')
export class FamilyUsedIdTable {
  @PrimaryColumn({ type: 'uuid' })
  id!: string;

  @Column({ type: 'uuid' })
  treeId!: string;
}
