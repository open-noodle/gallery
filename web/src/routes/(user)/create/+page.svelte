<script lang="ts">
  import CreatePage from '#lib/gallery/create/CreatePage.svelte';
  import type { PageData } from './$types';

  type Props = {
    data: PageData;
  };

  let { data }: Props = $props();
</script>

<CreatePage title={data.meta.title} />
