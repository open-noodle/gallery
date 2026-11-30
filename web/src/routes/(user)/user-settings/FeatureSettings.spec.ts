import QueryTestWrapper from '#lib/gallery/components/query-test-wrapper.svelte';
import { queryClient } from '#lib/queries/client.ts';
import { getServerConfigQuery } from '#lib/queries/server-info.query.ts';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import FeatureSettings from './FeatureSettings.svelte';

const mocks = vi.hoisted(() => ({
  preferences: {} as Record<string, unknown>,
  serverConfig: {} as Record<string, unknown>,
  setPreferences: vi.fn(),
  updateMyPreferences: vi.fn(),
}));

vi.mock(import('#lib/managers/auth-manager.svelte.js'), () => ({
  authManager: {
    get preferences() {
      return mocks.preferences;
    },
    setPreferences: mocks.setPreferences,
  } as never,
}));

vi.mock(import('@immich/sdk'), async (importOriginal) => {
  const actual = await importOriginal();
  return { ...actual, updateMyPreferences: mocks.updateMyPreferences };
});

// SettingAccordion drives open/close through accordionManager (which navigates via goto);
// stub it to keep the memories section open and avoid SvelteKit navigation in tests.
vi.mock(import('#lib/managers/accordion-manager.svelte.js'), () => ({
  accordionManager: {
    isOpen: (key: string) => key === 'memories',
    open: vi.fn(),
    close: vi.fn(),
  } as never,
}));

const renderSettings = () => render(QueryTestWrapper, { component: FeatureSettings, componentProps: {} });

describe('FeatureSettings memory types', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mocks.preferences = {
      memories: { enabled: true, duration: 5, types: { on_this_day: true, month_recap: false, recent_trip: true } },
    };
    mocks.serverConfig = { availableMemoryTypes: ['on_this_day', 'month_recap', 'recent_trip'] };
    // FeatureSettings reads the server config through createPreloadedQuery (the user config comes
    // from gallery-setup's defaults).
    queryClient.setQueryData(getServerConfigQuery().queryKey, mocks.serverConfig as never);
    mocks.updateMyPreferences.mockResolvedValue(mocks.preferences);
  });

  it('renders a toggle per available memory type reflecting the preference', async () => {
    await renderSettings();

    await expect.element(page.getByRole('switch', { name: 'memory_type_on_this_day' })).toBeChecked();
    await expect.element(page.getByRole('switch', { name: 'memory_type_month_recap' })).not.toBeChecked();
    await expect.element(page.getByRole('switch', { name: 'memory_type_recent_trip' })).toBeChecked();
  });

  it('saves memory type changes without altering enabled or duration', async () => {
    await renderSettings();

    await userEvent.click(page.getByRole('switch', { name: 'memory_type_month_recap' }));
    await userEvent.click(page.getByRole('button', { name: 'save' }));

    await expect.poll(() => mocks.updateMyPreferences.mock.calls.length).toBeGreaterThan(0);
    expect(mocks.updateMyPreferences).toHaveBeenCalledWith({
      userPreferencesUpdateDto: expect.objectContaining({
        memories: {
          enabled: true,
          duration: 5,
          types: { on_this_day: true, month_recap: true, recent_trip: true },
          sidebarWeb: true,
        },
      }),
    });
  });

  it('does not render a toggle for an unavailable memory type', async () => {
    mocks.serverConfig = { availableMemoryTypes: ['on_this_day', 'month_recap'] };
    queryClient.setQueryData(getServerConfigQuery().queryKey, mocks.serverConfig as never);
    await renderSettings();

    await expect.element(page.getByRole('switch', { name: 'memory_type_on_this_day' })).toBeInTheDocument();
    expect(page.getByRole('switch', { name: 'memory_type_recent_trip' }).query()).toBeNull();
  });
});

describe('memories preference payload', () => {
  // The fork carries `types` (per-user memory-type map) alongside upstream's keys, all in a
  // single object literal in handleSave. An upstream merge that resolves that literal to one
  // side silently drops the other side's key -- and dropping `types` resets every user's
  // per-type memory preferences.
  //
  // Asserted with toEqual, not objectContaining: an exact match catches a dropped key AND
  // tells us when upstream adds one, which is the signal Task 3 acts on.
  it('sends every memories key, not just the ones upstream knows about', async () => {
    mocks.preferences = {
      memories: { enabled: true, duration: 5, types: { on_this_day: true, month_recap: false } },
    };
    mocks.serverConfig = { availableMemoryTypes: ['on_this_day', 'month_recap'] };
    queryClient.setQueryData(getServerConfigQuery().queryKey, mocks.serverConfig as never);
    mocks.updateMyPreferences.mockResolvedValue(mocks.preferences);

    await renderSettings();
    await userEvent.click(page.getByRole('button', { name: 'save' }));
    await expect.poll(() => mocks.updateMyPreferences.mock.calls.length).toBeGreaterThan(0);

    const payload = mocks.updateMyPreferences.mock.calls.at(-1)?.[0].userPreferencesUpdateDto;
    expect(payload.memories).toEqual({
      enabled: true,
      duration: 5,
      types: { on_this_day: true, month_recap: false },
      // Upstream's key (immich-28675). The mock preferences omit it, so `true` here is also
      // the fork's D3 default surviving: upstream's component defaults it to `false`.
      sidebarWeb: true,
    });
  });
});
