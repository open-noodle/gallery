import StorageSpace from '#lib/components/shared-components/side-bar/StorageSpace.svelte';
import RailStorage from '#lib/components/shared-components/side-bar/rail-storage.svelte';
import { getByteUnitString } from '#lib/utils/byte-units.ts';
import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';

const mocks = vi.hoisted(() => ({
  authManager: {
    authenticated: true,
    user: { isAdmin: true, quotaSizeInBytes: null as number | null, quotaUsageInBytes: 0 },
  },
  serverInfo: { diskSizeRaw: 0, diskUseRaw: 0 } as { diskSizeRaw: number; diskUseRaw: number } | undefined,
}));

vi.mock('#lib/managers/auth-manager.svelte.js', () => ({ authManager: mocks.authManager }));
// Both components read the server's storage through getStorageQuery (upstream immich-32467).
vi.mock('@tanstack/svelte-query', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@tanstack/svelte-query')>()),
  createQuery: () => ({
    get data() {
      return mocks.serverInfo;
    },
  }),
}));

// Spied (not stubbed): both StorageSpace and rail-storage keep computing real byte-unit
// strings, but the parity block below inspects the spy's call arguments to compare what each
// component derived internally - without adding test-only markup to the upstream component.
vi.mock('#lib/utils/byte-units.js', async (importOriginal) => {
  const actual = await importOriginal<typeof import('#lib/utils/byte-units.ts')>();
  return { ...actual, getByteUnitString: vi.fn(actual.getByteUnitString) };
});

const bytes = () => {
  const node = page.getByTestId('rail-storage').element() as HTMLElement;
  return { used: Number(node.dataset.used), available: Number(node.dataset.available) };
};

// Both StorageSpace and rail-storage call getByteUnitString with maxPrecision 3 only for the
// tooltip `title` (StorageSpace also calls it with the default precision for its on-screen
// Meter label, which this filter excludes). In both components' markup the `used` value is
// evaluated before `available`, so the first two matching calls are that component's
// used/available bytes, in that order.
const precisionThreeTitleBytes = () => {
  const [usedCall, availableCall] = vi.mocked(getByteUnitString).mock.calls.filter((call) => call[2] === 3);
  return { used: usedCall?.[0], available: availableCall?.[0] };
};

describe('rail-storage', () => {
  beforeEach(() => {
    mocks.authManager.authenticated = true;
    mocks.authManager.user = { isAdmin: true, quotaSizeInBytes: null, quotaUsageInBytes: 0 };
    mocks.serverInfo = { diskSizeRaw: 50_000_000_000, diskUseRaw: 12_000_000_000 };
  });

  it('renders the storage icon with an accessible label', async () => {
    await render(RailStorage);

    await expect.element(page.getByTestId('rail-storage')).toBeInTheDocument();
    await expect.element(page.getByRole('img', { name: 'storage' })).toBeInTheDocument();
  });

  // Spec coverage 21. This must assert NUMBERS, not the tooltip: under test $t() returns
  // the raw key, so the title is the literal string 'storage_usage' for any byte values -
  // a title comparison would pass no matter how wrong the derivation got. This table pins
  // rail-storage's OWN derivation against regressions to its own code; it does not detect
  // rail-storage silently drifting away from StorageSpace after an upstream change to the
  // latter - the "parity with StorageSpace" block below is what covers that.
  // Upstream immich-31888's rule: with no quota an admin sees the server disk and anyone else their own usage,
  // unlimited.
  it.each`
    scenario                          | isAdmin  | quotaSize         | quotaUsed        | diskSize          | diskUse           | used              | available
    ${'admin, no quota: server disk'} | ${true}  | ${null}           | ${0}             | ${50_000_000_000} | ${12_000_000_000} | ${12_000_000_000} | ${50_000_000_000}
    ${'user, no quota: unlimited'}    | ${false} | ${null}           | ${3_000_000_000} | ${50_000_000_000} | ${12_000_000_000} | ${3_000_000_000}  | ${0}
    ${'quota overrides disk'}         | ${true}  | ${20_000_000_000} | ${5_000_000_000} | ${50_000_000_000} | ${12_000_000_000} | ${5_000_000_000}  | ${20_000_000_000}
    ${'zero quota is honoured'}       | ${false} | ${0}              | ${0}             | ${50_000_000_000} | ${12_000_000_000} | ${0}              | ${0}
  `('derives bytes for $scenario', async ({ isAdmin, quotaSize, quotaUsed, diskSize, diskUse, used, available }) => {
    mocks.authManager.user = { isAdmin, quotaSizeInBytes: quotaSize, quotaUsageInBytes: quotaUsed };
    mocks.serverInfo = { diskSizeRaw: diskSize, diskUseRaw: diskUse };

    await render(RailStorage);

    expect(bytes()).toEqual({ used, available });
  });

  it('falls back to zero when the server info has not arrived', async () => {
    mocks.serverInfo = undefined;

    await render(RailStorage);

    expect(bytes()).toEqual({ used: 0, available: 0 });
  });

  it('uses the quota rather than the server disk for an admin with a quota', async () => {
    mocks.authManager.user = { isAdmin: true, quotaSizeInBytes: 20_000_000_000, quotaUsageInBytes: 5_000_000_000 };

    await render(RailStorage);

    expect(bytes()).toEqual({ used: 5_000_000_000, available: 20_000_000_000 });
  });
});

// Compensating control for duplicating StorageSpace's used/available derivation into
// rail-storage.svelte: render both components against the same store state and assert they
// report identical bytes. If an upstream change to StorageSpace's quota-vs-disk logic ever
// diverges from rail-storage's frozen copy, this fails - even though the byte-derivation
// table above (which only exercises rail-storage's own code) would keep passing.
describe('rail-storage parity with StorageSpace', () => {
  beforeEach(() => {
    mocks.authManager.authenticated = true;
    vi.mocked(getByteUnitString).mockClear();
  });

  it.each`
    scenario                          | isAdmin  | quotaSize         | quotaUsed        | diskSize          | diskUse
    ${'quota set'}                    | ${false} | ${20_000_000_000} | ${5_000_000_000} | ${50_000_000_000} | ${12_000_000_000}
    ${'admin, no quota: server disk'} | ${true}  | ${null}           | ${0}             | ${50_000_000_000} | ${12_000_000_000}
    ${'user, no quota: unlimited'}    | ${false} | ${null}           | ${3_000_000_000} | ${50_000_000_000} | ${12_000_000_000}
  `(
    'reports identical bytes to StorageSpace for $scenario',
    async ({ isAdmin, quotaSize, quotaUsed, diskSize, diskUse }) => {
      mocks.authManager.user = { isAdmin, quotaSizeInBytes: quotaSize, quotaUsageInBytes: quotaUsed };
      mocks.serverInfo = { diskSizeRaw: diskSize, diskUseRaw: diskUse };

      await render(StorageSpace);
      const storageSpaceBytes = precisionThreeTitleBytes();
      vi.mocked(getByteUnitString).mockClear();

      await render(RailStorage);
      const railStorageBytes = precisionThreeTitleBytes();

      expect(railStorageBytes).toEqual(storageSpaceBytes);
    },
  );
});
