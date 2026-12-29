import { reactivePageMock as mockPage } from '#lib/gallery/__mocks__/reactive-page.mock.svelte.ts';
import { privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
import { SEARCH_FILTER_DEBOUNCE_MS } from '#lib/utils/space-search.ts';
import { getFilteredMapMarkers, getTimeBuckets, type MapMarkerResponseDto } from '@immich/sdk';
import { flushSync } from 'svelte';
import { MapFilterController } from './map-filter-controller.svelte';

vi.mock('@immich/sdk', async (importOriginal) => {
  const module = await importOriginal<typeof import('@immich/sdk')>();
  const mocks = Object.fromEntries(
    Object.entries(module)
      .filter(([, value]) => typeof value === 'function')
      .map(([key]) => [key, vi.fn()]),
  );
  return { ...module, ...mocks };
});
vi.mock('$app/navigation', async () => ({ ...(await import('#test/unit/mocks/app-navigation.ts')), goto: vi.fn() }));
vi.mock('$app/state', async () => {
  const { reactivePageMock } = await import('#lib/gallery/__mocks__/reactive-page.mock.svelte.ts');
  return { page: reactivePageMock };
});
vi.mock('#lib/managers/feature-flags-manager.svelte.js', () => ({
  featureFlagsManager: { value: { smartSearchHasCutoff: false } },
}));
vi.mock('#lib/utils/filter-name-resolution.js', () => ({ resolveFilterNames: vi.fn(() => Promise.resolve()) }));

const marker = (id: string): MapMarkerResponseDto => ({
  id,
  lat: 50,
  lon: 10,
  city: null,
  state: null,
  country: null,
});

const roots: Array<() => void> = [];

const createController = () => {
  let controller!: MapFilterController;
  roots.push(
    $effect.root(() => {
      controller = new MapFilterController();
    }),
  );
  flushSync();
  return controller;
};

// The map reads every field of every marker to build its GeoJSON. Held in deep $state, each marker
// becomes a proxy with a signal per field it is read through, which exhausted the per-process memory
// limit on iOS for a library of a few hundred thousand geotagged assets (#1216). Raw state hands the
// fetched array through untouched, so identity is the proof.
describe('MapFilterController markers', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.resetAllMocks();
    mockPage.reset('https://gallery.test/map', { routeId: '/(user)/map/[[photos=photos]]/[[assetId=id]]' });
    vi.mocked(getTimeBuckets).mockResolvedValue([]);
  });

  afterEach(() => {
    for (const destroy of roots.splice(0)) {
      destroy();
    }
    vi.useRealTimers();
  });

  it('keeps the fetched markers as the same, unproxied array', async () => {
    const markers = [marker('a'), marker('b')];
    vi.mocked(getFilteredMapMarkers).mockResolvedValue(markers);

    const controller = createController();
    await vi.advanceTimersByTimeAsync(SEARCH_FILTER_DEBOUNCE_MS);

    expect(controller.mapMarkers).toBe(markers);
    expect(controller.mapMarkers[0]).toBe(markers[0]);
    expect(controller.mapProps.mapMarkers).toBe(markers);
  });

  it('replaces the markers on a refetch without proxying the new array', async () => {
    const first = [marker('a')];
    const second = [marker('b'), marker('c')];
    vi.mocked(getFilteredMapMarkers).mockResolvedValueOnce(first).mockResolvedValueOnce(second);

    const controller = createController();
    await vi.advanceTimersByTimeAsync(SEARCH_FILTER_DEBOUNCE_MS);
    expect(controller.mapMarkers).toBe(first);

    mockPage.url = new URL('https://gallery.test/map?favorite=true');
    flushSync();
    await vi.advanceTimersByTimeAsync(SEARCH_FILTER_DEBOUNCE_MS);

    expect(vi.mocked(getFilteredMapMarkers)).toHaveBeenCalledTimes(2);
    expect(controller.mapMarkers).toBe(second);
  });

  // A lock takes the private photos off the map: nothing else refetches these, since the filters stay the same.
  it('fetches the markers and the dates again when a lock or an unlock changes what the map may show', async () => {
    vi.mocked(getFilteredMapMarkers)
      .mockResolvedValueOnce([marker('private')])
      .mockResolvedValueOnce([]);

    const controller = createController();
    await vi.advanceTimersByTimeAsync(SEARCH_FILTER_DEBOUNCE_MS);
    expect(controller.mapMarkers).toEqual([marker('private')]);

    privateMode.reloadViews();
    flushSync();
    await vi.advanceTimersByTimeAsync(SEARCH_FILTER_DEBOUNCE_MS);

    expect(vi.mocked(getFilteredMapMarkers)).toHaveBeenCalledTimes(2);
    expect(vi.mocked(getTimeBuckets)).toHaveBeenCalledTimes(2);
    expect(controller.mapMarkers).toEqual([]);
  });
});
