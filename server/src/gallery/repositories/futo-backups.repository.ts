import { Injectable } from '@nestjs/common';
import { Kysely, sql } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { DB } from 'src/schema/index.js';

/** Reads what the FUTO Backups module of Gallery v5.11.0 to v6.0.1 left in the database. It is not in our schema. */
@Injectable()
export class FutoBackupsRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  /**
  Whether a backup was ever set up. The module created its tables and a recovery key on every server that ran it, so
  only a row in the list of backups shows that somebody used it.
  */
  async hasBackup(): Promise<boolean> {
    const { rows: tables } = await sql<{ exists: boolean }>`
      SELECT to_regclass('futo_backups_repositories') IS NOT NULL AS "exists"
    `.execute(this.db);
    if (!tables[0].exists) {
      return false;
    }

    const { rows } = await sql<{ exists: boolean }>`
      SELECT EXISTS (SELECT 1 FROM "futo_backups_repositories") AS "exists"
    `.execute(this.db);
    return rows[0].exists;
  }
}
