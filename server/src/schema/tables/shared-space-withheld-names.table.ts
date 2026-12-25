import { CreateDateColumn, ForeignKeyColumn, Table, type Generated, type Timestamp } from '@immich/sql-tools';
import { SharedSpaceTable } from 'src/schema/tables/shared-space.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';

// gallery-fork (#917): who had **Share person names** off when they left a space, or were removed from it. Their photos
// can stay in the space, and the choice went with shared_space_member. A row exists only while they are not a member:
// joining again takes it back into the membership.
@Table('shared_space_withheld_names')
export class SharedSpaceWithheldNamesTable {
  @ForeignKeyColumn(() => SharedSpaceTable, { onDelete: 'CASCADE', primary: true, index: false })
  spaceId!: string;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', primary: true })
  userId!: string;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}
