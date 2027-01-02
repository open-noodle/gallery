import { Kysely, sql } from 'kysely';
import { FileMigrationProvider, MigrationResult, MigrationResultSet, Migrator } from 'kysely/migration';
import { readdir } from 'node:fs/promises';
import { join } from 'node:path';
import { immichVersion, serverVersion } from 'src/constants.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';

// Fork migrations are recorded in their own ledger so `kysely_migrations` only ever holds upstream
// names, which is what a stock Immich server expects to find there.
const GALLERY_MIGRATION_TABLE = 'gallery_migrations';

// Names recorded by earlier builds that have no file any more, mapped to the current name of the same
// migration, or to null when the row is simply dropped. Applied to `kysely_migrations` rows, since every rename
// here predates `gallery_migrations`. Fork migrations renamed after the split go in renamedGalleryMigrations.
const renamedMigrations: Record<string, string | null> = {
  // Upstream re-timestamped this migration (immich-28191) after Gallery databases had recorded it.
  // The migration file also keeps a fork no-op guard for an already-integer column, as a fallback.
  '1776735180298-ChangeDurationToInteger': '1777667825574-ChangeDurationToInteger',
  // Fork migrations renumbered off timestamp collisions after RC/staging databases had recorded them.
  '1772810000000-AddThumbnailCropYToSharedSpace': '1772815000000-AddThumbnailCropYToSharedSpace',
  '1782000000000-AddFaceRepairScanFlaggedFace': '1781500000000-AddFaceRepairScanFlaggedFace',
  '1783000000000-AddFaceRepairScanInFlightIndex': '1783050000000-AddFaceRepairScanInFlightIndex',
  '1793000000000-ClearPreOptionMFaceRepairScans': '1793300000000-ClearPreOptionMFaceRepairScans',
  // Empty stub left behind when upstream's 1775165531374-AddPersonNameTrigramIndex replaced it.
  '1773846750001-AddPersonNameTrigramIndex': null,
};

// The same, for fork migrations renamed after the ledger split: applied to `gallery_migrations` rows, keeping their
// timestamp, which is when the migration ran.
const renamedGalleryMigrations: Record<string, string | null> = {
  // Shipped in the pr-1195 RC images, then renumbered above the fork migrations main had shipped meanwhile, so a
  // rollback reverts it first on fresh installs too.
  '1799400000000-ScopeJitOffToDatabase': '1799800000000-ScopeJitOffToDatabase',
  // Both shipped in the pr-1080 RC images: renumbered first off main's 1800000000000-AddAssetFaceVideoFrameTable, then
  // above the fork migrations main had shipped meanwhile.
  '1800000000000-AddFaceDissolveTables': '1802100000000-AddFaceDissolveTables',
  '1800200000000-AddFaceDissolveTables': '1802100000000-AddFaceDissolveTables',
};

const createGalleryMigrator = (db: Kysely<any>) =>
  new Migrator({
    db,
    migrationLockTableName: 'gallery_migrations_lock',
    // Fork migrations have been renumbered and back-dated, so their execution order is not name order.
    allowUnorderedMigrations: true,
    migrationTableName: GALLERY_MIGRATION_TABLE,
    provider: new FileMigrationProvider({
      fs: { readdir },
      path: { join },
      import: (filePath) => import(filePath),
      migrationFolder: join(import.meta.dirname, 'migrations-gallery'),
    }),
  });

/**
The recorded migrations this build has no file for, sorted: `upstream` ones came with a newer Immich, `gallery` ones
with a newer Gallery. Names an earlier build recorded and this one renames or drops are known.
*/
export const findUnknownMigrations = (options: {
  recorded: { upstream: string[]; gallery: string[] };
  shipped: { upstream: string[]; gallery: string[] };
}) => {
  const { recorded, shipped } = options;
  const galleryNames = new Set([...shipped.gallery, ...Object.keys(renamedGalleryMigrations)]);
  // Builds before the ledger split recorded fork rows in `kysely_migrations` too.
  const upstreamNames = new Set([...shipped.upstream, ...shipped.gallery, ...Object.keys(renamedMigrations)]);
  return {
    upstream: recorded.upstream.filter((name) => !upstreamNames.has(name)).toSorted(),
    gallery: recorded.gallery.filter((name) => !galleryNames.has(name)).toSorted(),
  };
};

/**
Brings a database written by any earlier build to the split layout: fork rows in
`gallery_migrations`, upstream rows in `kysely_migrations`, no row without a file. Idempotent.
*/
const bootstrapGalleryLedger = async (db: Kysely<any>, galleryNames: string[], upstreamNames: string[]) => {
  const counts = { renamed: 0, deleted: 0, moved: 0 };
  const { rows } = await sql<{ exists: boolean }>`
    SELECT to_regclass('kysely_migrations') IS NOT NULL AS "exists"
  `.execute(db);
  if (!rows[0].exists) {
    return counts;
  }

  await db.schema
    .createTable(GALLERY_MIGRATION_TABLE)
    .ifNotExists()
    .addColumn('name', 'varchar(255)', (col) => col.notNull().primaryKey())
    .addColumn('timestamp', 'varchar(255)', (col) => col.notNull())
    .execute();

  const recordedRows = await db.selectFrom('kysely_migrations').select('name').execute();
  const recorded = new Set(recordedRows.map(({ name }) => name as string));
  for (const [from, to] of Object.entries(renamedMigrations)) {
    if (!recorded.has(from)) {
      continue;
    }
    if (to && !recorded.has(to)) {
      await db.updateTable('kysely_migrations').set({ name: to }).where('name', '=', from).execute();
      recorded.add(to);
      counts.renamed++;
    } else {
      await db.deleteFrom('kysely_migrations').where('name', '=', from).execute();
      counts.deleted++;
    }
  }

  const forkRows = db.selectFrom('kysely_migrations').select(['name', 'timestamp']).where('name', 'in', galleryNames);
  await db
    .insertInto(GALLERY_MIGRATION_TABLE)
    .columns(['name', 'timestamp'])
    .expression(forkRows)
    .onConflict((oc) => oc.column('name').doNothing())
    .execute();
  const [moved] = await db.deleteFrom('kysely_migrations').where('name', 'in', galleryNames).execute();
  counts.moved = Number(moved.numDeletedRows);

  const forkRecordedRows = await db.selectFrom(GALLERY_MIGRATION_TABLE).select('name').execute();
  const forkRecorded = new Set(forkRecordedRows.map(({ name }) => name as string));
  for (const [from, to] of Object.entries(renamedGalleryMigrations)) {
    if (!forkRecorded.has(from)) {
      continue;
    }
    forkRecorded.delete(from);
    if (to && !forkRecorded.has(to)) {
      await db.updateTable(GALLERY_MIGRATION_TABLE).set({ name: to }).where('name', '=', from).execute();
      forkRecorded.add(to);
      counts.renamed++;
    } else {
      await db.deleteFrom(GALLERY_MIGRATION_TABLE).where('name', '=', from).execute();
      counts.deleted++;
    }
  }

  // Kysely would refuse these too, but only with upstream's "migrated by a newer version" text. The server's own start
  // already stopped on them (src/gallery/utils/database-compatibility.ts); restoring a backup gets here without it.
  const unknown = findUnknownMigrations({
    recorded: { upstream: recordedRows.map(({ name }) => name as string), gallery: [...forkRecorded] },
    shipped: { upstream: upstreamNames, gallery: galleryNames },
  });
  if (unknown.gallery.length > 0) {
    throw new Error(
      `Gallery migration "${unknown.gallery.at(-1)}" was recorded by a newer Gallery release than ${serverVersion}. ` +
        `Undo it with that release first: https://docs.opennoodle.de/install/upgrading#rolling-back-to-an-earlier-release. ` +
        `Nothing was changed.`,
    );
  }

  // A fork row of a newer build copied back into kysely_migrations for a pre-ledger target also lands here.
  if (unknown.upstream.length > 0) {
    throw new Error(
      `This database was migrated by a newer Immich release than Gallery ${serverVersion} is based on: ` +
        `migration "${unknown.upstream[0]}" is not part of it (or was renamed since). ` +
        `Gallery ${serverVersion} supports Immich databases up to migration "${upstreamNames.at(-1)}" (Immich ${immichVersion}). ` +
        `Use that Immich release again, or wait for a Gallery release based on it. Nothing was changed.`,
    );
  }

  return counts;
};

/**
A stock Immich migrator requires the recorded rows, sorted by time, to be in name order. Renamed migrations and
rolling-branch builds recorded some out of order, so each such row takes the time of the row named before it.
Returns how many rows changed.
*/
const restoreUpstreamOrder = async (db: Kysely<any>) => {
  const rows = await db.selectFrom('kysely_migrations').select(['name', 'timestamp']).execute();
  let latest = { time: 0, timestamp: '' };
  let reordered = 0;
  for (const { name, timestamp } of rows.toSorted((a, b) => a.name.localeCompare(b.name))) {
    const time = new Date(timestamp).getTime();
    if (time >= latest.time) {
      latest = { time, timestamp };
      continue;
    }
    await db.updateTable('kysely_migrations').set({ timestamp: latest.timestamp }).where('name', '=', name).execute();
    reordered++;
  }
  return reordered;
};

const pendingNames = async (migrator: Migrator) => {
  const migrations = await migrator.getMigrations();
  return migrations.filter(({ executedAt }) => !executedAt).map(({ name }) => name);
};

const migrationNames = async (migrator: Migrator) => {
  const migrations = await migrator.getMigrations();
  return migrations.map(({ name }) => name);
};

/**
Bootstraps the ledgers, then runs every pending migration of both folders in one name order, each
recorded in its own ledger. A single order is load-bearing: an older Gallery database must drop its
fork foreign keys (1787100000000) before upstream's ClusterGroups (1787148183729) runs. Everything
runs in one transaction, so a failed boot leaves the database as it found it. Inside that transaction
the 1 h `lock_timeout` kysely sets for its migration lock also bounds every migration statement.
*/
export const migrateGalleryToLatest = async (
  db: Kysely<any>,
  createUpstreamMigrator: (db: Kysely<any>) => Migrator,
  logger: LoggingRepository,
): Promise<MigrationResultSet> => {
  const results: MigrationResult[] = [];
  let ledger = { renamed: 0, deleted: 0, moved: 0 };
  let reordered = 0;
  const collect = async (resultSet: Promise<MigrationResultSet>) => {
    const { error, results: step = [] } = await resultSet;
    results.push(...step);
    if (error) {
      throw error;
    }
  };

  try {
    await db.transaction().execute(async (trx) => {
      const upstream = createUpstreamMigrator(trx);
      const gallery = createGalleryMigrator(trx);
      ledger = await bootstrapGalleryLedger(trx, await migrationNames(gallery), await migrationNames(upstream));

      const owners = new Map<string, Migrator>();
      for (const migrator of [upstream, gallery]) {
        for (const name of await pendingNames(migrator)) {
          owners.set(name, migrator);
        }
      }
      // Each migrateUp runs that migrator's first pending migration, which is this name.
      for (const name of owners.keys().toArray().toSorted()) {
        await collect(owners.get(name)!.migrateUp());
      }
      // Nothing is left to run; these keep kysely's check that every recorded migration still has a file.
      await collect(upstream.migrateToLatest());
      await collect(gallery.migrateToLatest());
      reordered = await restoreUpstreamOrder(trx);
    });
  } catch (error) {
    return { error, results };
  }

  const { renamed, deleted, moved } = ledger;
  const message = `Migration ledgers: ${renamed} renamed, ${deleted} deleted, ${moved} moved to gallery_migrations, ${reordered} reordered`;
  // Non-zero only on the first boot of a database an earlier build recorded differently.
  if (renamed + deleted + moved + reordered > 0) {
    logger.log(message);
  } else {
    logger.debug(message);
  }
  return { results };
};

/** Reverts the newest fork migration, or the newest upstream one once no fork migration is left. */
export const revertLastGalleryMigration = async (
  db: Kysely<any>,
  createUpstreamMigrator: (db: Kysely<any>) => Migrator,
): Promise<MigrationResultSet> => {
  const gallery = createGalleryMigrator(db);
  const galleryNames = await migrationNames(gallery);
  const upstreamNames = await migrationNames(createUpstreamMigrator(db));
  await db.transaction().execute((trx) => bootstrapGalleryLedger(trx, galleryNames, upstreamNames));
  const migrations = await gallery.getMigrations();
  const hasForkMigrations = migrations.some(({ executedAt }) => executedAt);
  return (hasForkMigrations ? gallery : createUpstreamMigrator(db)).migrateDown();
};
