import type { BackendMediaServer } from 'src/gallery/utils/backend-media-server.js';
import { lockStorageTemplate } from 'src/gallery/utils/locks.js';
import type { AssetRepository } from 'src/repositories/asset.repository.js';
import type { DatabaseRepository } from 'src/repositories/database.repository.js';
import type { LoggingRepository } from 'src/repositories/logging.repository.js';

/** Saving the path of a file that was just renamed takes moments, but the lock can be held for long by another file. */
const TEMPLATE_TIMEOUT_MS = 10 * 1000;

type Dependencies = {
  backendMedia: BackendMediaServer;
  databaseRepository: DatabaseRepository;
  logger: LoggingRepository;
};

/**
Loads an asset and runs a job on it, and does both once more when the job failed and the original has moved meanwhile.
The storage template and a move to S3 do not wait for the jobs that read a file, and a failed job is not tried again on
its own.
*/
export const rerunIfMoved = async <A extends { id: string; originalPath: string }, T>(
  { backendMedia, databaseRepository, logger }: Dependencies,
  load: () => Promise<A | undefined>,
  run: (asset: A | undefined) => Promise<T>,
): Promise<T> => {
  const asset = await load();
  try {
    return await run(asset);
  } catch (error) {
    // Still there: it failed for another reason, and need not wait for the lock.
    if (!asset || (await backendMedia.exists(asset.originalPath).catch(() => true))) {
      throw error;
    }

    const moved = await loadAfterTemplate(databaseRepository, load).catch(() => {});
    if (!moved || moved.originalPath === asset.originalPath) {
      throw error;
    }

    logger.debug(`Reading asset ${asset.id} again, because its file moved meanwhile: ${error}`);
    return run(moved);
  }
};

/** The storage template renames a file before it saves the new path, and holds its lock until it has done both. */
const loadAfterTemplate = async <A>(databaseRepository: DatabaseRepository, load: () => Promise<A>): Promise<A> => {
  await using _lock = await lockStorageTemplate(databaseRepository, TEMPLATE_TIMEOUT_MS).catch(() => null);
  return await load();
};

/** `rerunIfMoved` for the handler of a job, which loads the asset itself. */
export const RerunIfMoved = (_target: object, _key: string | symbol, descriptor: PropertyDescriptor) => {
  const handle = descriptor.value;
  descriptor.value = function (this: Dependencies & { assetRepository: AssetRepository }, job: { id: string }) {
    return rerunIfMoved(
      this,
      () => this.assetRepository.getById(job.id),
      () => handle.call(this, job),
    );
  };
};
