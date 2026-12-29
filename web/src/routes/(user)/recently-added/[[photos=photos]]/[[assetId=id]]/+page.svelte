<script lang="ts">
  import ActionMenuItem from '#lib/components/ActionMenuItem.svelte';
  import EmptyPlaceholder from '#lib/components/shared-components/EmptyPlaceholder.svelte';
  import ButtonContextMenu from '#lib/components/shared-components/context-menu/ButtonContextMenu.svelte';
  import AssetSelectControlBar from '#lib/components/timeline/AssetSelectControlBar.svelte';
  import Timeline from '#lib/components/timeline/Timeline.svelte';
  import DeleteAssetsAction from '#lib/components/timeline/actions/DeleteAssetsAction.svelte';
  import DownloadAction from '#lib/components/timeline/actions/DownloadAction.svelte';
  import LinkLivePhotoAction from '#lib/components/timeline/actions/LinkLivePhotoAction.svelte';
  import SelectAllAction from '#lib/components/timeline/actions/SelectAllAction.svelte';
  import SetVisibilityAction from '#lib/components/timeline/actions/SetVisibilityAction.svelte';
  import ArchiveAction from '#lib/gallery/actions/ArchiveAction.svelte';
  import FavoriteAction from '#lib/gallery/actions/FavoriteAction.svelte';
  import FilteredTimelinePage from '#lib/gallery/filtered-timeline/FilteredTimelinePage.svelte';
  import { createRecentlyAddedTimeline } from '#lib/gallery/filtered-timeline/recently-added-timeline.svelte.ts';
  import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
  import { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
  import { getAssetBulkActions } from '#lib/services/asset.service.ts';
  import { getStackBulkActions } from '#lib/services/stack.service.ts';
  import { type OnLink, type OnUnlink } from '#lib/utils/actions.ts';
  import { openFileUploadDialog } from '#lib/utils/file-uploader.ts';
  import { shouldShowRecentlyAddedCount } from '#lib/utils/recently-added-filter-options.ts';
  import { ActionButton, CommandPaletteDefaultProvider } from '@immich/ui';
  import { mdiDotsVertical } from '@mdi/js';
  import { t } from 'svelte-i18n';
  import type { PageData } from './$types';

  type Props = {
    data: PageData;
  };

  let { data }: Props = $props();

  let timelineManager = $state<TimelineManager>() as TimelineManager;
  const filtered = createRecentlyAddedTimeline(() => timelineManager);
  const options = $derived(filtered.options);
  const count = $derived(filtered.resultCount ?? 0);
  const countLabel = $derived(
    // Search results have the count above the photos.
    !filtered.showSearchResults && shouldShowRecentlyAddedCount(count, filtered.hasActiveFilters)
      ? $t('items_count', { values: { count } })
      : undefined,
  );

  let selectedAssets = $derived(assetMultiSelectManager.assets);
  let isLinkActionAvailable = $derived.by(() => {
    const isLivePhoto = selectedAssets.length === 1 && !!selectedAssets[0].livePhotoVideoId;
    const isLivePhotoCandidate =
      selectedAssets.length === 2 &&
      selectedAssets.some((asset) => asset.isImage) &&
      selectedAssets.some((asset) => asset.isVideo);

    return assetMultiSelectManager.isAllUserOwned && (isLivePhoto || isLivePhotoCandidate);
  });

  const handleLink: OnLink = ({ still, motion }) => {
    timelineManager.removeAssets([motion.id]);
    timelineManager.upsertAssets([still]);
  };

  const handleUnlink: OnUnlink = ({ still, motion }) => {
    timelineManager.upsertAssets([motion]);
    timelineManager.upsertAssets([still]);
  };

  const handleSetVisibility = (assetIds: string[]) => {
    filtered.onSetVisibility(assetIds);
  };
</script>

<FilteredTimelinePage
  controller={filtered}
  searchResults={{ isShared: false }}
  resultCount={false}
  searchButton={false}
  hideNavbar={assetMultiSelectManager.selectionActive}
  title={data.meta.title}
  description={countLabel}
  scrollbar={false}
>
  <Timeline
    enableRouting={true}
    bind:timelineManager
    {options}
    assetInteraction={assetMultiSelectManager}
    {...filtered.timelineProps}
    withStacked
  >
    {#snippet empty()}
      <EmptyPlaceholder text={$t('no_assets_message')} onClick={() => openFileUploadDialog()} class="mx-auto mt-10" />
    {/snippet}
  </Timeline>
</FilteredTimelinePage>

{#if assetMultiSelectManager.selectionActive}
  <AssetSelectControlBar>
    {const Actions = $derived(getAssetBulkActions($t))}
    {const StackActions = $derived(filtered.browseOnly(getStackBulkActions($t)))}
    <CommandPaletteDefaultProvider name={$t('assets')} actions={Object.values(Actions)} />

    <ActionButton action={Actions.CreateSharedLink} />
    <SelectAllAction {timelineManager} assetInteraction={assetMultiSelectManager} onSelectAll={filtered.onSelectAll} />
    <ActionButton action={Actions.AddToAlbum} />

    <FavoriteAction removeFavorite={assetMultiSelectManager.isAllFavorite} onFavorite={filtered.onFavorite} />

    {#if assetMultiSelectManager.isAllUserOwned}
      <ButtonContextMenu icon={mdiDotsVertical} title={$t('menu')}>
        <DownloadAction menuItem />
        <ActionMenuItem action={StackActions.Stack} />
        <ActionMenuItem action={StackActions.Unstack} />
        {#if !filtered.showSearchResults && isLinkActionAvailable}
          <LinkLivePhotoAction
            menuItem
            unlink={assetMultiSelectManager.assets.length === 1}
            onLink={handleLink}
            onUnlink={handleUnlink}
          />
        {/if}
        <ActionMenuItem action={Actions.ChangeDate} />
        <ActionMenuItem action={Actions.ChangeDescription} />
        <ActionMenuItem action={Actions.ChangeLocation} />
        <ArchiveAction menuItem onArchive={filtered.onArchive} />
        <ActionMenuItem action={Actions.Tag} />
        <DeleteAssetsAction menuItem onAssetDelete={filtered.onAssetDelete} onUndoDelete={filtered.onUndoDelete} />
        <SetVisibilityAction menuItem onVisibilitySet={handleSetVisibility} />
        <hr />
        <ActionMenuItem action={Actions.RegenerateThumbnailJob} />
        <ActionMenuItem action={Actions.RefreshMetadataJob} />
        <ActionMenuItem action={Actions.TranscodeVideoJob} />
      </ButtonContextMenu>
    {:else}
      <DownloadAction />
    {/if}
  </AssetSelectControlBar>
{/if}
