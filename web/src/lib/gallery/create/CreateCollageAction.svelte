<script lang="ts">
  import MenuOption from '#lib/components/shared-components/context-menu/MenuOption.svelte';
  import { MIN_PHOTOS } from '#lib/gallery/create/collage.ts';
  import { MAX_CANDIDATES } from '#lib/gallery/create/create-photos.ts';
  import { CreateRoute } from '#lib/gallery/create/create-route.ts';
  import { MIN_FILM_PHOTOS } from '#lib/gallery/create/film.ts';
  import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
  import { mdiMovieOpenOutline, mdiViewDashboardOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';
  import { goto } from '$app/navigation';

  const photos = $derived(assetMultiSelectManager.assets.filter(({ isImage }) => isImage));

  const open = (route: (photos: { ids: string[] }) => string) => {
    const ids = photos.slice(0, MAX_CANDIDATES).map(({ id }) => id);
    assetMultiSelectManager.clear();
    return goto(route({ ids }));
  };
</script>

{#if photos.length >= MIN_PHOTOS}
  <MenuOption text={$t('create_collage')} icon={mdiViewDashboardOutline} onClick={() => open(CreateRoute.collage)} />
{/if}
{#if photos.length >= MIN_FILM_PHOTOS}
  <MenuOption text={$t('create_film')} icon={mdiMovieOpenOutline} onClick={() => open(CreateRoute.film)} />
{/if}
