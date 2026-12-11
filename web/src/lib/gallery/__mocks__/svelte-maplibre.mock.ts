// Captures what Map.svelte hands to the stubbed svelte-maplibre `GeoJSON` and to `OnEvents`, so a
// spec can render the map without WebGL.
export const mapLibreMock: {
  geoJsonData: { features: Array<{ properties: { id: string } }> } | undefined;
  onEvents: Record<string, (() => Promise<void> | void) | undefined>;
} = {
  geoJsonData: undefined,
  onEvents: {},
};

export const resetMapLibreMock = () => {
  mapLibreMock.geoJsonData = undefined;
  mapLibreMock.onEvents = {};
};
