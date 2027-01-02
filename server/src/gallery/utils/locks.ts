import { DatabaseLock } from 'src/enum.js';
import type { DatabaseRepository } from 'src/repositories/database.repository.js';

/**
Waits for `lock`, but throws once it was not free for `timeout` milliseconds: whoever has it can be waiting for S3, which
may never answer. If the lock comes later, it is given back at once.
*/
export const lockWithin = async (
  timeout: number,
  name: string,
  lock: Promise<AsyncDisposable>,
): Promise<AsyncDisposable> => {
  const { promise: tooLate, reject } = Promise.withResolvers<never>();
  const timer = setTimeout(() => reject(new Error(`${name} is still busy after ${timeout / 1000} seconds`)), timeout);
  try {
    return await Promise.race([lock, tooLate]);
  } catch (error) {
    void lock.then((late) => late[Symbol.asyncDispose]()).catch(() => {});
    throw error;
  } finally {
    clearTimeout(timer);
  }
};

/** Takes the lock under which the storage template renames a file and saves its new path. */
export const lockStorageTemplate = (
  databaseRepository: DatabaseRepository,
  timeout: number,
): Promise<AsyncDisposable> => {
  const taken = Promise.withResolvers<AsyncDisposable>();
  const released = Promise.withResolvers<void>();
  const done = databaseRepository.withLock(DatabaseLock.StorageTemplateMigration, () => {
    taken.resolve({
      [Symbol.asyncDispose]: () => {
        released.resolve();
        return done;
      },
    });
    return released.promise;
  });
  done.catch(taken.reject);
  return lockWithin(timeout, 'The storage template', taken.promise);
};
