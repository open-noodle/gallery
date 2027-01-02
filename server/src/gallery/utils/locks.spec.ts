import { DatabaseLock } from 'src/enum.js';
import { lockStorageTemplate } from 'src/gallery/utils/locks.js';

describe(lockStorageTemplate.name, () => {
  const withLock = vi.fn<(lock: DatabaseLock, callback: () => Promise<unknown>) => Promise<unknown>>();
  const lock = () => lockStorageTemplate({ withLock } as never, 1000);

  // what the lock is waiting for, and whether it is held
  let free: () => void;
  let isHeld: boolean;

  beforeEach(() => {
    vi.useFakeTimers();
    isHeld = false;
    const { promise, resolve } = Promise.withResolvers<void>();
    free = resolve;
    withLock.mockReset();
    withLock.mockImplementation(async (_, callback) => {
      await promise;
      isHeld = true;
      await callback();
      isHeld = false;
    });
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('should hold the lock until it is given back', async () => {
    free();
    const held = await lock();

    expect(withLock).toHaveBeenCalledExactlyOnceWith(DatabaseLock.StorageTemplateMigration, expect.any(Function));
    await vi.advanceTimersByTimeAsync(60_000);
    expect(isHeld).toBe(true);

    await held[Symbol.asyncDispose]();
    expect(isHeld).toBe(false);
  });

  it('should wait while another one holds it', async () => {
    const taken = lock();
    await vi.advanceTimersByTimeAsync(999);
    free();

    await expect(taken).resolves.toBeDefined();
    expect(isHeld).toBe(true);
  });

  it('should give up after the time it was given, and not keep the lock if it gets it later', async () => {
    const taken = expect(lock()).rejects.toThrow('still busy after 1 seconds');
    await vi.advanceTimersByTimeAsync(1000);
    await taken;

    free();
    await vi.advanceTimersByTimeAsync(0);

    expect(isHeld).toBe(false);
    await expect(withLock.mock.results[0].value).resolves.toBeUndefined();
  });

  it('should fail when the lock cannot be asked for', async () => {
    withLock.mockRejectedValue(new Error('no connection'));

    await expect(lock()).rejects.toThrow('no connection');
    expect(vi.getTimerCount()).toBe(0);
  });
});
