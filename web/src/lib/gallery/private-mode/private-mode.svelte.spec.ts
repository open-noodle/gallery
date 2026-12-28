import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';

const navigation = vi.hoisted(() => ({ invalidateAll: vi.fn(() => Promise.resolve()) }));
vi.mock('$app/navigation', async () => ({ ...(await import('#test/unit/mocks/app-navigation.ts')), ...navigation }));

// Loaded after sdk.mock.ts: browser mode links static imports in order, so a static import of a module that imports
// @immich/sdk ahead of sdk.mock.ts would bind the real SDK for the whole file.
const { privateModeQueryKey } = await import('#lib/gallery/private-mode/private-mode.query.ts');
const { isUnlockChoiceAllowed, privateMode, reloadOnPrivateViewChange } =
  await import('#lib/gallery/private-mode/private-mode.svelte.ts');
const { privateModeState } = await import('#lib/gallery/private-mode/private-mode.test-helpers.svelte.ts');
const { authManager } = await import('#lib/managers/auth-manager.svelte.ts');
const { queryClient } = await import('#lib/queries/client.ts');
const { factory } = await import('#test/unit/factories.ts');
const { resetAuth } = await import('#test/unit/gallery-auth.ts');

const minutes = (count: number) => count * 60_000;

describe('isUnlockChoiceAllowed', () => {
  it.each([
    [5, null, true],
    [null, null, true],
    [5, 15, true],
    [15, 15, true],
    [60, 15, false],
    [null, 60, false],
    [60, 60, true],
  ])('%s minutes under a cap of %s: %s', (choice, cap, expected) => {
    expect(isUnlockChoiceAllowed(choice, cap)).toBe(expected);
  });
});

describe('privateMode', () => {
  const start = new Date('2026-12-27T12:00:00.000Z').getTime();

  // `vi.waitFor` polls with real timers, so the clock is faked only once the state is loaded.
  beforeEach(async () => {
    authManager.setUser(factory.user({ id: 'me' }));
    authManager.setPreferences(factory.preferences());
    sdkMock.getPrivateMode.mockReset().mockResolvedValue(privateModeState());
    privateMode.load();
    await vi.waitFor(() => expect(privateMode.available).toBe(true));
    vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] });
    vi.setSystemTime(start);
  });

  afterEach(async () => {
    vi.useRealTimers();
    queryClient.removeQueries({ queryKey: privateModeQueryKey });
    await vi.waitFor(() => expect(privateMode.available).toBe(false));
    resetAuth();
  });

  it('counts the unlock down and empties the ring', async () => {
    sdkMock.unlockPrivateMode.mockResolvedValue(
      privateModeState({ unlocked: true, unlockedUntil: new Date(start + minutes(15)).toISOString() }),
    );
    await privateMode.unlock('123456');

    expect(sdkMock.unlockPrivateMode).toHaveBeenCalledWith({ privateModeUnlockDto: { pinCode: '123456' } });
    expect(privateMode.unlocked).toBe(true);
    expect(privateMode.remainingMinutes).toBe(15);
    expect(privateMode.fraction).toBe(1);

    vi.advanceTimersByTime(minutes(5));
    expect(privateMode.remainingMinutes).toBe(10);
    expect(privateMode.fraction).toBeCloseTo(2 / 3, 2);

    vi.advanceTimersByTime(minutes(9) + 30_000);
    expect(privateMode.remainingMinutes).toBe(1);
  });

  it('keeps a full ring and no countdown for "until I lock"', async () => {
    sdkMock.unlockPrivateMode.mockResolvedValue(privateModeState({ unlocked: true, unlockMinutes: null }));
    await privateMode.unlock('123456');

    vi.advanceTimersByTime(minutes(120));
    expect(privateMode.unlocked).toBe(true);
    expect(privateMode.remainingMinutes).toBeUndefined();
    expect(privateMode.fraction).toBe(1);
  });

  it('locks the view when the countdown runs out, which the server does not announce', async () => {
    const reload = vi.fn(() => Promise.resolve());
    const unsubscribe = reloadOnPrivateViewChange({ isInitialized: true }, reload);
    sdkMock.unlockPrivateMode.mockResolvedValue(
      privateModeState({ unlocked: true, unlockedUntil: new Date(start + minutes(5)).toISOString() }),
    );
    await privateMode.unlock('123456');
    expect(reload).toHaveBeenCalledTimes(1);

    sdkMock.getPrivateMode.mockResolvedValue(privateModeState());
    vi.advanceTimersByTime(minutes(5) + 1000);

    expect(privateMode.unlocked).toBe(false);
    expect(reload).toHaveBeenCalledTimes(2);
    // It asks the server to confirm.
    vi.useRealTimers();
    await vi.waitFor(() => expect(sdkMock.getPrivateMode).toHaveBeenCalledTimes(2));
    unsubscribe();
  });

  it('reloads the views on lock, but not a timeline still loading', async () => {
    const loaded = vi.fn(() => Promise.resolve());
    const loading = vi.fn(() => Promise.resolve());
    const unsubscribes = [
      reloadOnPrivateViewChange({ isInitialized: true }, loaded),
      reloadOnPrivateViewChange({ isInitialized: false }, loading),
    ];
    sdkMock.unlockPrivateMode.mockResolvedValue(privateModeState({ unlocked: true, unlockMinutes: null }));
    sdkMock.lockPrivateMode.mockResolvedValue(privateModeState());

    navigation.invalidateAll.mockClear();
    await privateMode.unlock('123456');
    await privateMode.lock();

    expect(loaded).toHaveBeenCalledTimes(2);
    expect(loading).not.toHaveBeenCalled();
    // Pages built from a route's `load` (the People page) read again on each change.
    await vi.waitFor(() => expect(navigation.invalidateAll).toHaveBeenCalledTimes(2));
    for (const unsubscribe of unsubscribes) {
      unsubscribe();
    }
  });

  it('refetches when the auth status disagrees with the unlock it knows', async () => {
    vi.useRealTimers();
    queryClient.setQueryData(['auth', 'status'], { ...factory.authStatus(), privateUnlocked: true });
    await vi.waitFor(() => expect(sdkMock.getPrivateMode).toHaveBeenCalledTimes(2));
  });

  it('reads an auth status without privateUnlocked as locked', async () => {
    vi.useRealTimers();
    sdkMock.unlockPrivateMode.mockResolvedValue(privateModeState({ unlocked: true, unlockMinutes: null }));
    await privateMode.unlock('123456');
    const { privateUnlocked: _, ...locked } = { ...factory.authStatus(), privateUnlocked: true };

    // A locked session's status has no privateUnlocked at all, nor does an older server's.
    queryClient.setQueryData(['auth', 'status'], locked);
    await vi.waitFor(() => expect(sdkMock.getPrivateMode).toHaveBeenCalledTimes(2));
  });

  it('stays hidden on a server without private mode', async () => {
    vi.useRealTimers();
    queryClient.removeQueries({ queryKey: privateModeQueryKey });
    await vi.waitFor(() => expect(privateMode.available).toBe(false));
    sdkMock.getPrivateMode.mockRejectedValue(Object.assign(new Error('Not Found'), { status: 404 }));

    privateMode.load();
    await vi.waitFor(() => expect(sdkMock.getPrivateMode).toHaveBeenCalledTimes(2));

    expect(privateMode.available).toBe(false);
    expect(privateMode.enabled).toBe(false);
    expect(privateMode.unlocked).toBe(false);

    // afterEach expects a loaded state to remove.
    sdkMock.getPrivateMode.mockResolvedValue(privateModeState());
    queryClient.removeQueries({ queryKey: privateModeQueryKey });
    privateMode.load();
    await vi.waitFor(() => expect(privateMode.available).toBe(true));
  });
});
