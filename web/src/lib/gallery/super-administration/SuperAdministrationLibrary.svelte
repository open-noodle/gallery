<script lang="ts">
  import ControlAppBar from '#lib/components/shared-components/ControlAppBar.svelte';
  import ButtonContextMenu from '#lib/components/shared-components/context-menu/ButtonContextMenu.svelte';
  import MenuOption from '#lib/components/shared-components/context-menu/MenuOption.svelte';
  import AssetSelectControlBar from '#lib/components/timeline/AssetSelectControlBar.svelte';
  import Timeline from '#lib/components/timeline/Timeline.svelte';
  import ChangeDate from '#lib/components/timeline/actions/ChangeDateAction.svelte';
  import ChangeDescription from '#lib/components/timeline/actions/ChangeDescriptionAction.svelte';
  import ChangeLocation from '#lib/components/timeline/actions/ChangeLocationAction.svelte';
  import DownloadAction from '#lib/components/timeline/actions/DownloadAction.svelte';
  import RotateAction from '#lib/components/timeline/actions/RotateAction.svelte';
  import SelectAllAssets from '#lib/components/timeline/actions/SelectAllAction.svelte';
  import { getSuperAdministrationStatusQuery } from '#lib/gallery/super-administration/super-administration.query.ts';
  import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
  import AssetAddToCollectionModal from '#lib/modals/AssetAddToCollectionModal.svelte';
  import { Route } from '#lib/route.ts';
  import { deleteAssets } from '#lib/utils/actions.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { AssetVisibility, updateAssets, type UserResponseDto } from '@immich/sdk';
  import { Icon, IconButton, modalManager, toastManager } from '@immich/ui';
  import {
    mdiArchiveArrowDownOutline,
    mdiArrowLeft,
    mdiDeleteOutline,
    mdiDotsVertical,
    mdiPlus,
    mdiShieldAccountOutline,
  } from '@mdi/js';
  import { createQuery } from '@tanstack/svelte-query';
  import { t } from 'svelte-i18n';
  import { goto } from '$app/navigation';

  // One user's library, browsed by a super-administrator through the ordinary timeline. The server decides what each
  // action may touch; these controls only skip the client-side "owned assets only" filters the personal views apply.
  const { owner }: { owner: UserResponseDto } = $props();

  const status = createQuery(() => getSuperAdministrationStatusQuery(authManager.user.id));

  let timelineManager = $state<TimelineManager>() as TimelineManager;
  const options = $derived({ userId: owner.id, visibility: AssetVisibility.Timeline, withStacked: true });
  const selectedIds = $derived(assetMultiSelectManager.assets.map((asset) => asset.id));

  const removeFromView = (ids: string[]) => {
    timelineManager.removeAssets(ids);
    assetMultiSelectManager.clear();
  };

  const archive = async () => {
    const ids = selectedIds;
    try {
      await updateAssets({ assetBulkUpdateDto: { ids, visibility: AssetVisibility.Archive } });
      removeFromView(ids);
      toastManager.primary($t('archived_count', { values: { count: ids.length } }));
    } catch (error) {
      handleError(error, $t('errors.unable_to_archive_unarchive', { values: { archived: true } }));
    }
  };

  const trash = async () => {
    await deleteAssets(false, removeFromView, assetMultiSelectManager.assets, (assets) =>
      timelineManager.upsertAssets(assets),
    );
    assetMultiSelectManager.clear();
  };

  const addToCollection = () => modalManager.show(AssetAddToCollectionModal, { assetIds: selectedIds });

  const handleEscape = () => {
    if (assetMultiSelectManager.selectionActive) {
      assetMultiSelectManager.clear();
    }
  };
</script>

<main class="relative h-dvh overflow-hidden px-2 pt-(--control-bar-height) max-md:pt-(--control-bar-height-md) md:px-6">
  {#if status.data?.available}
    <div
      class="mx-auto mt-2 flex max-w-4xl items-center gap-2 rounded-lg bg-primary/10 px-3 py-2 text-sm"
      role="status"
    >
      <Icon icon={mdiShieldAccountOutline} size="1.25em" class="shrink-0 text-primary" />
      <span>{$t('super_administration.library_banner', { values: { name: owner.name } })}</span>
    </div>
    <Timeline
      enableRouting={true}
      bind:timelineManager
      {options}
      assetInteraction={assetMultiSelectManager}
      onEscape={handleEscape}
    />
  {:else}
    <p class="p-6 text-sm text-muted">{$t(status.isPending ? 'loading' : 'super_administration.unavailable')}</p>
  {/if}
</main>

{#if assetMultiSelectManager.selectionActive}
  <AssetSelectControlBar>
    <SelectAllAssets {timelineManager} assetInteraction={assetMultiSelectManager} />
    <IconButton
      shape="round"
      color="secondary"
      variant="ghost"
      icon={mdiPlus}
      aria-label={$t('super_administration.add_to_collection')}
      onclick={addToCollection}
    />
    <IconButton
      shape="round"
      color="secondary"
      variant="ghost"
      icon={mdiDeleteOutline}
      aria-label={$t('super_administration.move_to_trash')}
      onclick={trash}
    />
    <ButtonContextMenu icon={mdiDotsVertical} title={$t('menu')}>
      <DownloadAction menuItem />
      <RotateAction editableSelectedAssetIds={selectedIds} />
      <ChangeDate menuItem editableSelectedAssetIds={selectedIds} />
      <ChangeDescription menuItem editableSelectedAssetIds={selectedIds} />
      <ChangeLocation menuItem editableSelectedAssetIds={selectedIds} />
      <MenuOption text={$t('to_archive')} icon={mdiArchiveArrowDownOutline} onClick={archive} />
    </ButtonContextMenu>
  </AssetSelectControlBar>
{:else}
  <ControlAppBar backIcon={mdiArrowLeft} onClose={() => goto(Route.superAdministration())}>
    {#snippet leading()}
      <p class="whitespace-nowrap text-immich-fg dark:text-immich-dark-fg">
        {$t('super_administration.library_title', { values: { name: owner.name } })}
      </p>
    {/snippet}
  </ControlAppBar>
{/if}
