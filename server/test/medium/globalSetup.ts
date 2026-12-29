import { Kysely } from 'kysely';
import { GenericContainer, Wait } from 'testcontainers';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { DB } from 'src/schema/index.js';
import { getKyselyConfig } from 'src/utils/database.js';

const globalSetup = async () => {
  const templateName = 'mich';
  const postgresContainer = await new GenericContainer(
    // gallery-fork: the Space sweep also runs on the Postgres of new installs
    process.env.MEDIUM_POSTGRES_IMAGE ||
      'ghcr.io/immich-app/postgres:14-vectorchord0.4.3@sha256:dbf18b3ffea4a81434c65b71e20d27203baf903a0275f4341e4c16dfd901fd67',
  )
    .withExposedPorts(5432)
    // gallery-fork: what docker-compose.yml gives the database, so the Space sweep fails when a read needs more (#1639)
    .withSharedMemorySize(128 * 1024 ** 2)
    .withEnvironment({
      POSTGRES_PASSWORD: 'postgres',
      POSTGRES_USER: 'postgres',
      POSTGRES_DB: templateName,
    })
    .withCommand([
      'postgres',
      '-c',
      'shared_preload_libraries=vchord.so',
      '-c',
      'max_wal_size=2GB',
      '-c',
      'shared_buffers=512MB',
      '-c',
      'fsync=off',
      '-c',
      'full_page_writes=off',
      '-c',
      'synchronous_commit=off',
      // Each medium spec opens its own pool of up to 10 connections via getKyselyDB(), and most
      // never destroy it, so pools accumulate for the lifetime of a file. At the image default of
      // 100 (97 usable after superuser_reserved_connections) the suite sits close enough to the
      // ceiling that crossing it depends on the runner rather than the code, surfacing as
      // PostgresError 53300 "sorry, too many clients already" in whichever specs happen to run last.
      '-c',
      'max_connections=200',
    ])
    .withWaitStrategy(Wait.forAll([Wait.forLogMessage('database system is ready to accept connections', 2)]))
    .start();

  const postgresPort = postgresContainer.getMappedPort(5432);
  const postgresUrl = `postgres://postgres:postgres@${postgresContainer.getHost()}:${postgresPort}/${templateName}`;

  process.env.IMMICH_TEST_POSTGRES_URL = postgresUrl;

  const db = new Kysely<DB>(getKyselyConfig({ connectionType: 'url', url: postgresUrl }));

  const configRepository = new ConfigRepository();
  const logger = LoggingRepository.create();
  await new DatabaseRepository(db, logger, configRepository).runMigrations();

  await db.destroy();
};

export default globalSetup;
