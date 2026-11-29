<script lang="ts">
  import FamilyTreePage from '#lib/gallery/family/FamilyTreePage.svelte';
  import type { PageData } from './$types';

  type Props = { data: PageData };
  let { data }: Props = $props();
</script>

{#key data.tree.id}
  <FamilyTreePage tree={data.tree} spaceId={data.space.id} spaceName={data.space.name} />
{/key}
