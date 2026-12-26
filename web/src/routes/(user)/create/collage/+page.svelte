<script lang="ts">
  import CollagePage from '#lib/gallery/create/CollagePage.svelte';
  import type { PageData } from './$types';

  type Props = {
    data: PageData;
  };

  let { data }: Props = $props();
</script>

{#key data.photos}
  <CollagePage pageTitle={data.meta.title} photos={data.photos} count={data.count} title={data.title} />
{/key}
