<script lang="ts">
  import RulesPage from '#lib/gallery/creations/RulesPage.svelte';
  import type { PageData } from './$types';

  type Props = {
    data: PageData;
  };

  let { data }: Props = $props();
</script>

<RulesPage title={data.meta.title} />
