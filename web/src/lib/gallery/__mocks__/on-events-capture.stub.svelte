<script lang="ts">
  import { mapLibreMock } from '#lib/gallery/__mocks__/svelte-maplibre.mock.ts';

  // Stands in for `OnEvents` and hands the registered callbacks to the spec, which fires them itself.
  const props: typeof mapLibreMock.onEvents = $props();
  mapLibreMock.onEvents = props;
</script>
