<script lang="ts">
  import RecapPlayer from '#lib/gallery/recap/RecapPlayer.svelte';
  import type { PageData } from './$types';

  type Props = { data: PageData };
  const { data }: Props = $props();
</script>

<RecapPlayer recap={data.recap} memory={data.memory} />
