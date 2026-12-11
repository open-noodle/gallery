import { mapLibreMock, resetMapLibreMock } from '#lib/gallery/__mocks__/svelte-maplibre.mock.ts';
import { getMapMarkers, type MapMarkerResponseDto } from '@immich/sdk';
import { tick } from 'svelte';
import { render } from 'vitest-browser-svelte';
import Map from './Map.svelte';

vi.mock('@immich/sdk', async (importOriginal) => {
  const module = await importOriginal<typeof import('@immich/sdk')>();
  const mocks = Object.fromEntries(
    Object.entries(module)
      .filter(([, value]) => typeof value === 'function')
      .map(([key]) => [key, vi.fn()]),
  );
  return { ...module, ...mocks };
});
vi.mock('$app/navigation', async () => await import('#test/unit/mocks/app-navigation.ts'));
vi.mock('#lib/queries/client.ts', async (importOriginal) => ({
  ...(await importOriginal<typeof import('#lib/queries/client.ts')>()),
  createPreloadedQuery: () => ({ data: { map: { lightStyle: '', darkStyle: '' } } }),
}));
vi.mock('#lib/components/OnEvents.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/on-events-capture.stub.svelte');
  return { default: MockComponent };
});
// No WebGL: the map root and the GeoJSON source are stubs, every other svelte-maplibre part renders nothing.
vi.mock('svelte-maplibre', async () => {
  const { default: MapLibre } = await import('#lib/gallery/__mocks__/maplibre-root.stub.svelte');
  const { default: GeoJSON } = await import('#lib/gallery/__mocks__/maplibre-geojson.stub.svelte');
  const { default: Noop } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return {
    AttributionControl: Noop,
    Control: Noop,
    ControlButton: Noop,
    ControlGroup: Noop,
    GeoJSON,
    GeolocateControl: Noop,
    MapLibre,
    MarkerLayer: Noop,
    NavigationControl: Noop,
    Popup: Noop,
    ScaleControl: Noop,
  };
});

// The arrays the map's GeoJSON was built from, in call order. Each test array carries its own `map`,
// which records the array it was called on: the array itself when the markers are held raw, a Svelte
// proxy around it when they were written into deep state.
const builtFrom: unknown[] = [];

const markers = (...ids: string[]): MapMarkerResponseDto[] => {
  const list = ids.map((id) => ({ id, lat: 50, lon: 10, city: null, state: null, country: null }));
  Object.defineProperty(list, 'map', {
    configurable: true,
    writable: true,
    value(this: MapMarkerResponseDto[], ...args: Parameters<MapMarkerResponseDto[]['map']>) {
      builtFrom.push(this);
      return Array.prototype.map.apply(this, args);
    },
  });
  return list;
};

const featureIds = () => mapLibreMock.geoJsonData?.features.map((feature) => feature.properties.id);

// #1216: the GeoJSON reads every field of every marker, so a deep proxy around a library of a few
// hundred thousand geotagged assets costs a proxy plus signals per marker and exhausted iOS's
// per-process memory limit. Map.svelte must build it from the raw arrays.
describe('Map markers', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    resetMapLibreMock();
    builtFrom.length = 0;
  });

  it('builds the GeoJSON from the markers the parent passes, unproxied', async () => {
    const fromParent = markers('a', 'b');

    await render(Map, { mapMarkers: fromParent });
    await tick();

    expect(featureIds()).toEqual(['a', 'b']);
    expect(builtFrom.at(-1)).toBe(fromParent);
    expect(getMapMarkers).not.toHaveBeenCalled();
  });

  it('keeps the markers it fetches on mount raw', async () => {
    const fetched = markers('f1', 'f2');
    vi.mocked(getMapMarkers).mockResolvedValue(fetched);

    await render(Map, {});

    await vi.waitFor(() => expect(featureIds()).toEqual(['f1', 'f2']));
    expect(builtFrom.at(-1)).toBe(fetched);
  });

  it.each(['onAssetsDelete', 'onAssetsArchive'])('keeps the markers it refetches on %s raw', async (event) => {
    const fetched = markers('r1');
    vi.mocked(getMapMarkers).mockResolvedValue(fetched);

    await render(Map, { mapMarkers: markers('a', 'b') });
    await tick();
    await mapLibreMock.onEvents[event]?.();
    await tick();

    expect(getMapMarkers).toHaveBeenCalledOnce();
    expect(featureIds()).toEqual(['r1']);
    expect(builtFrom.at(-1)).toBe(fetched);
  });

  it('keeps a refetch until the parent passes a new array, which then wins', async () => {
    const fetched = markers('r1');
    vi.mocked(getMapMarkers).mockResolvedValue(fetched);

    const { rerender } = await render(Map, { mapMarkers: markers('a') });
    await tick();
    await mapLibreMock.onEvents.onAssetsDelete?.();
    await tick();

    await rerender({ rounded: true });
    expect(featureIds()).toEqual(['r1']);

    const newer = markers('n1', 'n2');
    await rerender({ mapMarkers: newer });

    expect(featureIds()).toEqual(['n1', 'n2']);
    expect(builtFrom.at(-1)).toBe(newer);
  });
});
