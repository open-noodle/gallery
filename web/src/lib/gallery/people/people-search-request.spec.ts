import {
  findPeopleNamed,
  isPeopleSearchComplete,
  peopleSearchDebounceMs,
  peopleSearchServerLimit,
  searchPersonAfterPause,
} from '#lib/gallery/people/people-search-request.ts';
import * as sdk from '@immich/sdk';
import type { PersonResponseDto } from '@immich/sdk';

// A spec-local mock of searchPerson: in browser mode a spec's static imports are linked before a vi.mock inside an
// imported module (`sdk.mock.ts`) runs, so the shared SDK mock never reaches people-search-request.ts.
vi.mock('@immich/sdk', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@immich/sdk')>()),
  searchPerson: vi.fn(),
}));
const sdkMock = vi.mocked(sdk);

const person = (name: string) => ({ id: name, name }) as PersonResponseDto;

// Resolves to 'settled' when the promise settled within a few ticks, 'pending' otherwise.
const stateOf = async (promise: Promise<unknown>) => {
  let state = 'pending';
  void promise.then(() => (state = 'settled')).catch(() => (state = 'settled'));
  await vi.advanceTimersByTimeAsync(0);
  return state;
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

describe(searchPersonAfterPause.name, () => {
  beforeEach(() => {
    vi.resetAllMocks();
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('asks the server only after the pause', async () => {
    sdkMock.searchPerson.mockResolvedValue([person('Ann')]);
    const controller = new AbortController();

    const result = searchPersonAfterPause({ name: 'ann', withSharedSpaces: true }, { signal: controller.signal });
    await vi.advanceTimersByTimeAsync(peopleSearchDebounceMs - 1);
    expect(sdkMock.searchPerson).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1);

    await expect(result).resolves.toEqual([person('Ann')]);
    expect(sdkMock.searchPerson).toHaveBeenCalledWith(
      { name: 'ann', withSharedSpaces: true },
      { signal: controller.signal },
    );
  });

  it('asks at once when immediate, and leaves withSharedSpaces out when it is off', async () => {
    sdkMock.searchPerson.mockResolvedValue([]);

    await expect(searchPersonAfterPause({ name: 'ann' }, { immediate: true })).resolves.toEqual([]);
    expect(sdkMock.searchPerson).toHaveBeenCalledWith({ name: 'ann' }, { signal: expect.any(AbortSignal) });
  });

  it('never sends a call aborted during the pause, and never settles it', async () => {
    const controller = new AbortController();

    const result = searchPersonAfterPause({ name: 'a' }, { signal: controller.signal });
    controller.abort();
    await vi.advanceTimersByTimeAsync(peopleSearchDebounceMs * 2);

    expect(sdkMock.searchPerson).not.toHaveBeenCalled();
    expect(await stateOf(result)).toBe('pending');
  });

  it('never settles a replaced call whose response arrives late, so it cannot overwrite the newer result', async () => {
    let answer!: (people: PersonResponseDto[]) => void;
    sdkMock.searchPerson.mockReturnValue(new Promise((resolve) => (answer = resolve)));
    const controller = new AbortController();

    const result = searchPersonAfterPause({ name: 'an' }, { signal: controller.signal, immediate: true });
    controller.abort();
    answer([person('Stale')]);

    expect(await stateOf(result)).toBe('pending');
  });

  it('never settles a replaced call whose request fails with the abort', async () => {
    let fail!: (error: unknown) => void;
    sdkMock.searchPerson.mockReturnValue(new Promise((_, reject) => (fail = reject)));
    const controller = new AbortController();

    const result = searchPersonAfterPause({ name: 'an' }, { signal: controller.signal, immediate: true });
    controller.abort();
    fail(new DOMException('aborted', 'AbortError'));

    expect(await stateOf(result)).toBe('pending');
  });

  it('passes the error of the latest call to the caller', async () => {
    sdkMock.searchPerson.mockRejectedValue(new Error('server down'));

    await expect(
      searchPersonAfterPause({ name: 'ann' }, { signal: new AbortController().signal, immediate: true }),
    ).rejects.toThrow('server down');
  });
});

describe(findPeopleNamed.name, () => {
  beforeEach(() => {
    vi.resetAllMocks();
  });

  it('looks the name up across shared spaces, hidden people included', async () => {
    const people = [person('Ann')];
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
