<script lang="ts">
  import SuperAdministrationLibrary from '#lib/gallery/super-administration/SuperAdministrationLibrary.svelte';
  import type { PageData } from './$types';

  const { data }: { data: PageData } = $props();
</script>

<SuperAdministrationLibrary owner={data.owner} />
