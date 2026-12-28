<script lang="ts">
  import CreationsPage from '#lib/gallery/creations/CreationsPage.svelte';
  import type { PageData } from './$types';

  type Props = {
    data: PageData;
  };

  let { data }: Props = $props();
</script>

<CreationsPage title={data.meta.title} />
