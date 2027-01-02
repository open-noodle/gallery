import { Injectable } from '@nestjs/common';
import { readFile } from 'node:fs/promises';
import { join } from 'node:path';
import { Readable, Writable } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { immichVersion } from 'src/constants.js';
import { StorageCore } from 'src/cores/storage.core.js';
import { QueueMaintenanceRepository } from 'src/gallery/repositories/queue-maintenance.repository.js';
import { GalleryDataCounts, SwitchToImmichRepository } from 'src/gallery/repositories/switch-to-immich.repository.js';
import { BACKUP_PREFIX } from 'src/gallery/utils/backup-store.js';
import { getShippedMigrations } from 'src/gallery/utils/database-compatibility.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { ProcessRepository } from 'src/repositories/process.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { findUnknownMigrations } from 'src/schema/gallery-migration-ledger.js';
import { DatabaseBackupService } from 'src/services/database-backup.service.js';
import { detectMediaLocation } from 'src/utils/storage.js';

const SCRIPT_PATH = join(import.meta.dirname, '../../../../scripts/revert-to-immich.sql');

const isSame = (a: string[], b: string[]) => a.toSorted().join(',') === b.toSorted().join(',');

/** A reason not to switch, worded for the person running the command. Nothing was changed. */
export class SwitchRefusedError extends Error {}

/** privateAsOrdinary: leave private photos as ordinary ones instead of moving them to the Locked Folder. */
export type SwitchOptions = { keepSpaces: boolean; keepFavorites: boolean; privateAsOrdinary?: boolean };

/** Turns a Gallery database into one stock Immich opens, for `immich-admin switch-to-immich`. */
@Injectable()
export class SwitchToImmichService {
  constructor(
    private repository: SwitchToImmichRepository,
    private queueMaintenanceRepository: QueueMaintenanceRepository,
    private configRepository: ConfigRepository,
    private processRepository: ProcessRepository,
    private storageRepository: StorageRepository,
    private databaseBackupService: DatabaseBackupService,
  ) {}

  /** The Immich release this build is based on: the oldest one that opens the database afterwards. */
  readonly immichVersion = immichVersion.toString();

  /** Checks that the switch can go ahead and counts what it removes. Only reads. */
  async check(): Promise<GalleryDataCounts> {
    const connections = await this.repository.countOtherConnections();
    if (connections > 0) {
      throw new SwitchRefusedError(
        `Something is still using the database (${connections} open connections). ` +
          'Stop Gallery first: docker compose stop immich-server immich-machine-learning. ' +
          'If it is stopped, close any other database tool.',
      );
    }

    const recorded = await this.repository.getRecordedMigrations();
    const shipped = await getShippedMigrations();
    if (findUnknownMigrations({ recorded, shipped }).upstream.length > 0) {
      throw new SwitchRefusedError(
        'A newer Immich has used this database since, and this Gallery release does not know its changes. ' +
          'Keep using that Immich, or run this command from the Gallery release that supports it.',
      );
    }
    if (!isSame(recorded.gallery, shipped.gallery) || !isSame(recorded.upstream, shipped.upstream)) {
      throw new SwitchRefusedError(
        'This database was last used by another Gallery version. ' +
          'Start this version once, wait until the web app opens, stop it, then run this command again.',
      );
    }

    const s3Files = await this.repository.countS3Files();
    if (s3Files > 0) {
      throw new SwitchRefusedError(
        `${s3Files} files are stored in S3, which Immich cannot read. Start Gallery and move them to disk first: ` +
          'Administration > Storage Migration, direction S3 to Disk.',
      );
    }

    return this.repository.countGalleryData();
  }

  /** Returns the path of the backup. Its name keeps it out of the routine cleanup of old backups. */
  async backup(): Promise<string> {
    const { storage } = this.configRepository.getEnv();
    const mediaLocation = detectMediaLocation(storage.mediaLocation, (path) => this.storageRepository.existsSync(path));
    StorageCore.setMediaLocation(mediaLocation);
    const filename = await this.databaseBackupService.createDatabaseBackup('restore-point-');
    return join(mediaLocation, BACKUP_PREFIX, filename);
  }

  /** Runs the cleanup script. It is one transaction, so a failure leaves the database as it was. */
  async removeGalleryData({ keepSpaces, keepFavorites, privateAsOrdinary = false }: SwitchOptions): Promise<void> {
    const script = await readFile(SCRIPT_PATH, 'utf8');
    const { upstream } = await getShippedMigrations();
    // The script takes out migrations that the Immich release does not ship, so it names them.
    const expected = upstream.filter((name) => !script.includes(`'${name}'`));
    const input = [
      String.raw`\set ON_ERROR_STOP on`,
      // The script drops much that a given database never had; without this those notices bury a real error.
      'SET client_min_messages = warning;',
      "SET gallery.revert_token = 'i_accept_data_loss';",
      `SET gallery.expected_migrations = '${expected.join(',')}';`,
      ...(keepSpaces ? ["SET gallery.convert_spaces = 'on';"] : []),
      ...(keepFavorites ? ["SET gallery.convert_favorites = 'on';"] : []),
      // Section 0b moves private photos to the Locked Folder unless told otherwise.
      ...(privateAsOrdinary ? ["SET gallery.private_photos = 'ordinary';"] : []),
      script,
    ].join('\n');

    const { bin, args, databasePassword } = await this.databaseBackupService.buildPostgresLaunchArguments('psql');
    const psql = this.processRepository.spawnDuplexStream(bin, args, {
      env: { PATH: process.env.PATH, PGPASSWORD: databasePassword },
    });
    const discard = new Writable({ write: (_chunk, _encoding, callback) => callback() });
    await pipeline(Readable.from([input]), psql, discard);
  }

  clearJobs(): Promise<void> {
    return this.queueMaintenanceRepository.removeAllJobs();
  }
}
