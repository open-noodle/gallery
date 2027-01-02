<script lang="ts">
  import PrivatePhotosPage from '#lib/gallery/private-mode/PrivatePhotosPage.svelte';
  import type { PageData } from './$types';

  let { data }: { data: PageData } = $props();
</script>

<PrivatePhotosPage title={data.meta.title} />
