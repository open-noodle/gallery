<script lang="ts">
  import MenuOption from '#lib/components/shared-components/context-menu/MenuOption.svelte';
  import { MIN_PHOTOS } from '#lib/gallery/create/collage.ts';
  import { MAX_CANDIDATES } from '#lib/gallery/create/create-photos.ts';
  import { CreateRoute } from '#lib/gallery/create/create-route.ts';
  import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
  import { mdiViewDashboardOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';
  import { goto } from '$app/navigation';

  const photos = $derived(assetMultiSelectManager.assets.filter(({ isImage }) => isImage));

  const onClick = () => {
    const ids = photos.slice(0, MAX_CANDIDATES).map(({ id }) => id);
    assetMultiSelectManager.clear();
    return goto(CreateRoute.collage({ ids }));
  };
</script>

{#if photos.length >= MIN_PHOTOS}
  <MenuOption text={$t('create_collage')} icon={mdiViewDashboardOutline} {onClick} />
{/if}
