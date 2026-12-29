import { Kysely, sql } from 'kysely';
import { FutoBackupsRepository } from 'src/gallery/repositories/futo-backups.repository.js';
import { DB } from 'src/schema/index.js';
import { getKyselyDB } from 'test/utils.js';

describe(FutoBackupsRepository.name, () => {
  let db: Kysely<DB>;
  let sut: FutoBackupsRepository;

  beforeAll(async () => {
    db = await getKyselyDB();
    sut = new FutoBackupsRepository(db);
  });

  it('is false without the tables, false when they are empty, and true once a backup exists', async () => {
    await expect(sut.hasBackup()).resolves.toBe(false);

    await sql`CREATE TABLE "futo_backups_repositories" ("id" uuid PRIMARY KEY DEFAULT gen_random_uuid())`.execute(db);
    await expect(sut.hasBackup()).resolves.toBe(false);

    await sql`INSERT INTO "futo_backups_repositories" DEFAULT VALUES`.execute(db);
    await expect(sut.hasBackup()).resolves.toBe(true);
  });
});
