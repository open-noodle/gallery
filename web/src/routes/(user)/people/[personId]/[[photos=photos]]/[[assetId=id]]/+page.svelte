<script lang="ts">
  import PersonPage from '#lib/gallery/people/PersonPage.svelte';
  import type { PageData } from './$types';

  interface Props {
    data: PageData;
  }

  let { data }: Props = $props();
</script>

<PersonPage {data} />
