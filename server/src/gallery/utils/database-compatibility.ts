import { Kysely, sql } from 'kysely';
import { readdir } from 'node:fs/promises';
import { join } from 'node:path';
import { SemVer, gt, parse } from 'semver';
import { immichVersion } from 'src/constants.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { findUnknownMigrations } from 'src/schema/gallery-migration-ledger.js';
import { getKyselyConfig } from 'src/utils/database.js';

export type DatabaseBlock = {
  /** Which product migrated the database further than this build can follow. */
  reason: 'newer-immich' | 'newer-gallery';
  /** The first migration this build does not know, for support. */
  migration: string;
  /** Whether Gallery has run on this database before. */
  hasGalleryData: boolean;
  /** The Immich release that last ran on the database, when it is certain. */
  lastImmichVersion?: string;
};

// The names kysely's FileMigrationProvider gives, without importing the files: only the last extension goes, because
// upstream ships a migration called `1774548649115-AddChecksumAlgorithm.ts.ts`.
const migrationNames = async (folder: string) => {
  const files = await readdir(join(import.meta.dirname, '../../schema', folder));
  return files
    .filter((file) => file.endsWith('.js') || (file.endsWith('.ts') && !file.endsWith('.d.ts')))
    .map((file) => file.slice(0, file.lastIndexOf('.')));
};

export const getShippedMigrations = async () => {
  const [upstream, gallery] = await Promise.all([migrationNames('migrations'), migrationNames('migrations-gallery')]);
  return { upstream: upstream.toSorted(), gallery: gallery.toSorted() };
};

export const getRecordedMigrations = async (db: Kysely<any>) => {
  const read = async (table: 'kysely_migrations' | 'gallery_migrations') => {
    const { rows } = await sql<{ exists: boolean }>`SELECT to_regclass(${table}) IS NOT NULL AS "exists"`.execute(db);
    return rows[0].exists ? await db.selectFrom(table).select(['name', 'timestamp']).execute() : [];
  };
  const upstream = await read('kysely_migrations');
  const gallery = await read('gallery_migrations');
  return { upstream: upstream.map(({ name }) => name as string), gallery: gallery.map(({ name }) => name as string) };
};

const getLastImmichVersion = async (db: Kysely<any>, hasGalleryData: boolean): Promise<string | undefined> => {
  const { rows } = await sql<{ exists: boolean }>`
    SELECT to_regclass('version_history') IS NOT NULL AS "exists"
  `.execute(db);
  if (!rows[0].exists) {
    return;
  }
  const latest = await db
    .selectFrom('version_history')
    .select('version')
    .orderBy('createdAt', 'desc')
    .limit(1)
    .executeTakeFirst();
  const version: SemVer | null = parse(latest?.version);
  // Gallery writes its own versions here too, from 5 up (see client-version.ts). A version this build is based on, or an
  // older one, cannot be the release that ran the unknown migration: that one stopped before recording itself.
  if (!version || !gt(version, immichVersion) || (hasGalleryData && version.major >= 5)) {
    return;
  }
  return version.toString();
};

/** Whether this build can open the database. Only reads, so a database it cannot open stays as it was. */
export const findDatabaseBlock = async (db: Kysely<any>): Promise<DatabaseBlock | undefined> => {
  const shipped = await getShippedMigrations();
  const recorded = await getRecordedMigrations(db);
  const unknown = findUnknownMigrations({ recorded, shipped });
  if (unknown.gallery.length > 0) {
    return { reason: 'newer-gallery', migration: unknown.gallery[0], hasGalleryData: true };
  }
  if (unknown.upstream.length === 0) {
    return;
  }

  const galleryNames = new Set(shipped.gallery);
  const hasGalleryData = recorded.gallery.length > 0 || recorded.upstream.some((name) => galleryNames.has(name));
  const lastImmichVersion = await getLastImmichVersion(db, hasGalleryData);
  return { reason: 'newer-immich', migration: unknown.upstream[0], hasGalleryData, lastImmichVersion };
};

export const checkDatabaseCompatibility = async (): Promise<DatabaseBlock | undefined> => {
  const { database } = new ConfigRepository().getEnv();
  if (database.skipMigrations) {
    return;
  }
  const db = new Kysely<any>(getKyselyConfig(database.config));
  try {
    return await findDatabaseBlock(db);
  } finally {
    await db.destroy();
  }
};
