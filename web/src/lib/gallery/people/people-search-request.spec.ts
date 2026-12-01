import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import {
  LatestPeopleSearch,
  findPeopleNamed,
  isPeopleSearchComplete,
  peopleSearchDebounceMs,
  peopleSearchServerLimit,
} from '#lib/gallery/people/people-search-request.ts';
import type { PersonResponseDto } from '@immich/sdk';

const deferred = <T>() => {
  let resolve!: (value: T) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<T>((resolvePromise, rejectPromise) => {
    resolve = resolvePromise;
    reject = rejectPromise;
  });
  return { promise, resolve, reject };
};

describe('people search completeness (#1366)', () => {
  it('uses the server page of each search path', () => {
    expect(peopleSearchServerLimit(true)).toBe(50);
    expect(peopleSearchServerLimit(false)).toBe(100);
  });

  it.each([
    { rows: 0, withSharedSpaces: true, complete: true },
    { rows: 49, withSharedSpaces: true, complete: true },
    { rows: 50, withSharedSpaces: true, complete: false },
    { rows: 50, withSharedSpaces: false, complete: true },
    { rows: 99, withSharedSpaces: false, complete: true },
    { rows: 100, withSharedSpaces: false, complete: false },
  ])('$rows rows with shared spaces $withSharedSpaces: complete $complete', ({ rows, withSharedSpaces, complete }) => {
    expect(isPeopleSearchComplete(rows, withSharedSpaces)).toBe(complete);
  });
});

describe(LatestPeopleSearch.name, () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('waits for the pause and sends only the last of quick calls', async () => {
    const search = new LatestPeopleSearch();
    const fetch = vi.fn((query: string) => Promise.resolve(query));

    const first = search.run(() => fetch('a'));
    await vi.advanceTimersByTimeAsync(100);
    const second = search.run(() => fetch('an'));
    await vi.advanceTimersByTimeAsync(100);
    const third = search.run(() => fetch('ann'));

    expect(fetch).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(peopleSearchDebounceMs);

    await expect(first).resolves.toBeUndefined();
    await expect(second).resolves.toBeUndefined();
    await expect(third).resolves.toEqual({ value: 'ann' });
    expect(fetch).toHaveBeenCalledTimes(1);
    expect(fetch).toHaveBeenCalledWith('ann');
  });

  it('sends an immediate call without waiting', async () => {
    const search = new LatestPeopleSearch();
    const fetch = vi.fn(() => Promise.resolve('now'));

    await expect(search.run(fetch, { immediate: true })).resolves.toEqual({ value: 'now' });
    expect(fetch).toHaveBeenCalledTimes(1);
  });

  it('drops a slow earlier response and aborts its request', async () => {
    const search = new LatestPeopleSearch(0);
    const slow = deferred<string>();
    let slowSignal: AbortSignal | undefined;

    const first = search.run((signal) => {
      slowSignal = signal;
      return slow.promise;
    });
    await vi.advanceTimersByTimeAsync(0);
    const second = search.run(() => Promise.resolve('new'));

    expect(slowSignal?.aborted).toBe(true);
    await expect(second).resolves.toEqual({ value: 'new' });
    slow.resolve('old');
    await expect(first).resolves.toBeUndefined();
  });

  it('swallows the abort error of a replaced request but rethrows the error of the latest one', async () => {
    const search = new LatestPeopleSearch(0);
    const replaced = deferred<string>();

    const first = search.run(() => replaced.promise);
    await vi.advanceTimersByTimeAsync(0);
    const second = search.run(() => Promise.reject(new Error('server down')));

    replaced.reject(new DOMException('aborted', 'AbortError'));
    await expect(first).resolves.toBeUndefined();
    await expect(second).rejects.toThrow('server down');
  });

  it('cancel aborts a waiting call before it is sent', async () => {
    const search = new LatestPeopleSearch();
    const fetch = vi.fn(() => Promise.resolve('never'));

    const pending = search.run(fetch);
    search.cancel();
    await vi.advanceTimersByTimeAsync(peopleSearchDebounceMs);

    await expect(pending).resolves.toBeUndefined();
    expect(fetch).not.toHaveBeenCalled();
  });
});

describe(findPeopleNamed.name, () => {
  beforeEach(() => {
    vi.resetAllMocks();
  });

  it('looks the name up across shared spaces, hidden people included', async () => {
    const people = [{ id: 'p1', name: 'Ann' }] as PersonResponseDto[];
    sdkMock.searchPerson.mockResolvedValue(people);

    await expect(findPeopleNamed('Ann')).resolves.toBe(people);
    expect(sdkMock.searchPerson).toHaveBeenCalledWith({ name: 'Ann', withHidden: true, withSharedSpaces: true });
  });

  it('logs a failed lookup and returns no candidates, so the rename is still saved', async () => {
    const error = new Error('timeout');
    sdkMock.searchPerson.mockRejectedValue(error);
    const log = vi.spyOn(console, 'error').mockImplementation(() => {});

    await expect(findPeopleNamed('Ann')).resolves.toEqual([]);
    expect(log).toHaveBeenCalledWith(expect.stringContaining('People lookup for the rename failed'), error);
    log.mockRestore();
  });
});
