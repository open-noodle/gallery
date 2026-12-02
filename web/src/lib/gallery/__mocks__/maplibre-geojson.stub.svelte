<script lang="ts">
  import { mapLibreMock } from '#lib/gallery/__mocks__/svelte-maplibre.mock.ts';
  import type { Snippet } from 'svelte';

  // Stands in for svelte-maplibre's `GeoJSON` source and records the data it is given.
  interface Props {
    data?: typeof mapLibreMock.geoJsonData;
    children?: Snippet;
    [key: string]: unknown;
  }

  let { data, children, ...rest }: Props = $props();

  $effect.pre(() => {
    mapLibreMock.geoJsonData = data;
  });
</script>

<div data-testid="maplibre-geojson" data-prop-count={String(Object.keys(rest).length)}>
  {@render children?.()}
</div>
