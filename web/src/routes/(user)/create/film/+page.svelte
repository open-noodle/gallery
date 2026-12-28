<script lang="ts">
  import FilmPage from '#lib/gallery/create/FilmPage.svelte';
  import type { PageData } from './$types';

  type Props = {
    data: PageData;
  };

  let { data }: Props = $props();
</script>

{#key data.photos}
  <FilmPage pageTitle={data.meta.title} photos={data.photos} title={data.title} creationId={data.creationId} />
{/key}
