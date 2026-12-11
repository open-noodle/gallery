<script lang="ts">
  import type { Snippet } from 'svelte';

  // Stands in for svelte-maplibre's `MapLibre`: no WebGL map is created, `map` stays undefined.
  interface Props {
    map?: unknown;
    children?: Snippet<[{ map: undefined }]>;
    [key: string]: unknown;
  }

  let { map = $bindable(), children, ...rest }: Props = $props();
</script>

<div
  data-testid="maplibre-root"
  data-has-map={String(map !== undefined)}
  data-prop-count={String(Object.keys(rest).length)}
>
  {@render children?.({ map: undefined })}
</div>
