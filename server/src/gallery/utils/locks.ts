import { DatabaseLock } from 'src/enum.js';
import type { DatabaseRepository } from 'src/repositories/database.repository.js';
import type { LockRepository } from 'src/repositories/lock.repository.js';

/** How long the storage template waits for a name that is reserved before it takes another one. */
const NAME_TIMEOUT_MS = 1000;

class LockTimeoutError extends Error {}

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
  const timer = setTimeout(
    () => reject(new LockTimeoutError(`${name} is still busy after ${timeout / 1000} seconds`)),
    timeout,
  );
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

const lockName = (lockRepository: LockRepository, name: string) => lockRepository.lock(`storage-name:${name}`);

/**
Reserves `name`, the key of an original under library/, while a storage migration sends a file to it. The photo can be
renamed or deleted meanwhile, and the storage template could give its name to another one, whose file this one would
then replace.

The template names a file and moves it under its own lock, and asks for the name before it looks for a file there
(`isNameReserved`). If it finds the name free, a migration that had it is done, and its file is seen. One that takes the
name after that waits here until the template is done, and sees the file that the template has moved.
*/
export const reserveName = async (
  lockRepository: LockRepository,
  databaseRepository: DatabaseRepository,
  name: string,
): Promise<AsyncDisposable> => {
  const lock = await lockName(lockRepository, name);
  try {
    await databaseRepository.withLock(DatabaseLock.StorageTemplateMigration, () => Promise.resolve());
  } catch (error) {
    await lock[Symbol.asyncDispose]();
    throw error;
  }
  return lock;
};

/** Whether a storage migration is sending a file to this name. */
export const isNameReserved = async (lockRepository: LockRepository, name: string): Promise<boolean> => {
  try {
    await using _lock = await lockWithin(NAME_TIMEOUT_MS, name, lockName(lockRepository, name));
    return false;
  } catch (error) {
    if (error instanceof LockTimeoutError) {
      return true;
    }
    throw error;
  }
};
