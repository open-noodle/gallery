<script lang="ts">
  import UserPageLayout from '#lib/components/layouts/UserPageLayout.svelte';
  import FamilyTreeModal from '#lib/gallery/family/FamilyTreeModal.svelte';
  import FamilyTreesGrid from '#lib/gallery/family/FamilyTreesGrid.svelte';
  import { Route } from '#lib/route.ts';
  import { Button, modalManager } from '@immich/ui';
  import { mdiPlus } from '@mdi/js';
  import { t } from 'svelte-i18n';
  import { goto } from '$app/navigation';
  import type { PageData } from './$types';

  type Props = { data: PageData };
  let { data }: Props = $props();

  const create = async () => {
    const tree = await modalManager.show(FamilyTreeModal, {});
    if (tree) {
      await goto(Route.viewFamilyTree({ id: tree.id }));
    }
  };
</script>

<UserPageLayout title={data.meta.title}>
  {#snippet buttons()}
    <Button leadingIcon={mdiPlus} size="small" shape="round" onclick={() => void create()}>
      {$t('family_new_tree')}
    </Button>
  {/snippet}
  <FamilyTreesGrid
    trees={data.trees}
    hrefOf={(id) => Route.viewFamilyTree({ id })}
    canCreate
    onCreate={() => void create()}
    description={$t('family_no_trees_description')}
  />
</UserPageLayout>
