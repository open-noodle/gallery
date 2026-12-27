import { Check, CreateDateColumn, ForeignKeyColumn, Table, Timestamp, type Generated } from '@immich/sql-tools';
import { UserTable } from 'src/schema/tables/user.table.js';

// A login that works in another account's library (specs/2026-12-27-library-logins-design.md). The primary key gives a
// login one library at most; no row means the account works in its own, as in Immich.
@Table('library_login')
@Check({ name: 'library_login_not_own_check', expression: `"userId" <> "ownerId"` })
export class LibraryLoginTable {
  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: false })
  userId!: string;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', index: true })
  ownerId!: string;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}
