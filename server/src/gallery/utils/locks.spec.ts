import { DatabaseLock } from 'src/enum.js';
import { isNameReserved, lockStorageTemplate, reserveName } from 'src/gallery/utils/locks.js';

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

describe('the lock on a name', () => {
  const name = 'library/user/2026/IMG_1.jpg';
  const steps: string[] = [];

  // a lock that is free, unless a test holds it
  const giveBack = vi.fn<() => Promise<void>>();
  const lock = vi.fn<(name: string) => Promise<AsyncDisposable>>();
  const withLock = vi.fn<(lock: DatabaseLock, callback: () => Promise<unknown>) => Promise<unknown>>();

  const reserve = () => reserveName({ lock } as never, { withLock } as never, name);
  const isReserved = () => isNameReserved({ lock } as never, name);

  beforeEach(() => {
    vi.useFakeTimers();
    steps.length = 0;
    giveBack.mockReset().mockImplementation(() => Promise.resolve(void steps.push('give the name back')));
    lock.mockReset().mockImplementation(() => {
      steps.push('name');
      return Promise.resolve({ [Symbol.asyncDispose]: giveBack });
    });
    withLock.mockReset().mockImplementation(async (_, callback) => {
      steps.push('template');
      await callback();
      steps.push('give the template back');
    });
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  // a name that the template gave before is in use after that, and it gives this one to nobody
  it('should wait for the storage template once it has the name, and keep only the name', async () => {
    const held = await reserve();

    expect(steps).toEqual(['name', 'template', 'give the template back']);
    expect(lock).toHaveBeenCalledExactlyOnceWith(`storage-name:${name}`);
    expect(withLock).toHaveBeenCalledExactlyOnceWith(DatabaseLock.StorageTemplateMigration, expect.any(Function));

    await held[Symbol.asyncDispose]();
    expect(giveBack).toHaveBeenCalledTimes(1);
  });

  it('should give the name back when it cannot wait for the storage template', async () => {
    const error = new Error('no connection');
    withLock.mockRejectedValue(error);

    await expect(reserve()).rejects.toBe(error);

    expect(steps).toEqual(['name', 'give the name back']);
  });

  it('should leave a free name free', async () => {
    await expect(isReserved()).resolves.toBe(false);

    expect(lock).toHaveBeenCalledExactlyOnceWith(`storage-name:${name}`);
    expect(steps).toEqual(['name', 'give the name back']);
    expect(vi.getTimerCount()).toBe(0);
  });

  it('should be there for a second before a name counts as reserved, and not be kept if it comes later', async () => {
    const { promise, resolve } = Promise.withResolvers<AsyncDisposable>();
    lock.mockReturnValue(promise);
    const answer = vi.fn();
    void isReserved().then(answer);

    await vi.advanceTimersByTimeAsync(999);
    expect(answer).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1);
    expect(answer).toHaveBeenCalledExactlyOnceWith(true);

    resolve({ [Symbol.asyncDispose]: giveBack });
    await vi.advanceTimersByTimeAsync(0);
    expect(giveBack).toHaveBeenCalledTimes(1);
  });

  // the storage template would otherwise try one name after the other, without end
  it('should not count as held when it cannot be asked for', async () => {
    const error = new Error('redis unavailable');
    lock.mockRejectedValue(error);

    await expect(isReserved()).rejects.toBe(error);
  });
});
