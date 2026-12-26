<script lang="ts">
  import OnEvents from '#lib/components/OnEvents.svelte';
  import ButtonContextMenu from '#lib/components/shared-components/context-menu/ButtonContextMenu.svelte';
  import MenuOption from '#lib/components/shared-components/context-menu/MenuOption.svelte';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { getAssetInfoQuery } from '#lib/queries/asset.query.ts';
  import { createQuery } from '#lib/queries/client.ts';
  import { getAssetActions } from '#lib/services/asset.service.ts';
  import type { AssetResponseDto } from '@immich/sdk';
  import { ActionButton, IconButton } from '@immich/ui';
  import { mdiDotsVertical, mdiImageMinusOutline, mdiImageSearch } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = {
    asset: AssetResponseDto;
    timelineHref: (asset: AssetResponseDto) => string;
    onMenu: () => void;
    onRemove: () => void;
  };
  const { asset, timelineHref, onMenu, onRemove }: Props = $props();

  // a memory's own copy of a photo says neither whether it is a favorite now nor through which Space it is seen
  const info = createQuery(() => getAssetInfoQuery({ ...authManager.params, id: asset.id }));
  const onAssetUpdate = ({ id }: AssetResponseDto) => {
    if (id === asset.id) {
      void info.refetch();
    }
  };
</script>

<OnEvents {onAssetUpdate} />

<!-- Seen when the photo is pointed at or has the focus, and always where nothing can hover. -->
<div
  class="absolute inset-x-0 bottom-0 flex justify-end bg-linear-to-t from-black/60 to-transparent p-1 opacity-0 transition-opacity group-hover:opacity-100 focus-within:opacity-100 [@media(hover:none)]:opacity-100"
  data-testid="collage-photo-buttons"
>
  {#if info.data}
    {const { Favorite, Unfavorite } = $derived(getAssetActions($t, info.data))}
    <ActionButton action={Favorite} />
    <ActionButton action={Unfavorite} />
    <IconButton
      href={timelineHref(info.data)}
      icon={mdiImageSearch}
      aria-label={$t('view_in_timeline')}
      color="secondary"
      variant="ghost"
      shape="round"
    />
  {/if}
  <ButtonContextMenu icon={mdiDotsVertical} title={$t('menu')} onclick={onMenu} direction="left" align="bottom-right">
    <MenuOption onClick={onRemove} text={$t('remove_photo_from_memory')} icon={mdiImageMinusOutline} />
  </ButtonContextMenu>
</div>
