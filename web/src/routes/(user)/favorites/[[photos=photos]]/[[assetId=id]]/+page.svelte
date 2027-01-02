<script lang="ts">
  import ActionMenuItem from '#lib/components/ActionMenuItem.svelte';
  import UserPageLayout from '#lib/components/layouts/UserPageLayout.svelte';
  import EmptyPlaceholder from '#lib/components/shared-components/EmptyPlaceholder.svelte';
  import ButtonContextMenu from '#lib/components/shared-components/context-menu/ButtonContextMenu.svelte';
  import AssetSelectControlBar from '#lib/components/timeline/AssetSelectControlBar.svelte';
  import Timeline from '#lib/components/timeline/Timeline.svelte';
  import TimelineRouteGroupingBar from '#lib/components/timeline/TimelineRouteGroupingBar.svelte';
  import DeleteAssetsAction from '#lib/components/timeline/actions/DeleteAssetsAction.svelte';
  import DownloadAction from '#lib/components/timeline/actions/DownloadAction.svelte';
  import RotateAction from '#lib/components/timeline/actions/RotateAction.svelte';
  import SelectAllAction from '#lib/components/timeline/actions/SelectAllAction.svelte';
  import SetVisibilityAction from '#lib/components/timeline/actions/SetVisibilityAction.svelte';
  import { timelineGroupingProps } from '#lib/gallery/filtered-timeline/timeline-grouping.svelte.ts';
  import PrivateMarkMenuItems from '#lib/gallery/private-mode/PrivateMarkMenuItems.svelte';
  import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
  import { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
  import { getAssetBulkActions } from '#lib/services/asset.service.ts';
  import { AssetVisibility } from '@immich/sdk';
  import { ActionButton, CommandPaletteDefaultProvider } from '@immich/ui';
  import { mdiDotsVertical } from '@mdi/js';
  import { t } from 'svelte-i18n';
  import type { PageData } from './$types';

  interface Props {
    data: PageData;
  }

  let { data }: Props = $props();

  let timelineManager = $state<TimelineManager>() as TimelineManager;
  const timelineGrouping = timelineGroupingProps(() => timelineManager, { addAllTerms: { isFavorite: true } });
  // #763: favorites are a per-user overlay, so this page is cross-scope like the Photos timeline
  // favorites filter (see buildPhotosTimelineOptions). Without these, a favorite a member placed on
  // another member's Space asset — which the overlay explicitly permits — would be unreachable here.
  // Access is still enforced per request: the server recomputes timelineSpaceIds from current
  // membership, so losing Space access drops the asset even though the overlay row survives.
  //
  // `visibility` is required, not incidental: timeline.service.ts rejects withPartners/
  // withSharedSpaces outright (400) when visibility is undefined, because undefined resolves to
  // withDefaultVisibility = Archive+Timeline and would expose other users' ARCHIVED assets. An
  // earlier attempt at this fix added the two flags alone and 400'd every request on this page,
  // which is why it was reverted. Matching buildPhotosTimelineOptions keeps the two favorite
  // surfaces consistent; the trade-off is that an archived favorite of your own no longer appears
  // here, exactly as it already does not under the /photos favorites chip.
  const options = $derived({
    isFavorite: true,
    withStacked: true,
    withPartners: true,
    withSharedSpaces: true,
    visibility: AssetVisibility.Timeline,
    grouping: timelineGrouping.grouping,
  });

  const handleSetVisibility = (assetIds: string[]) => {
    timelineManager.removeAssets(assetIds);
    assetMultiSelectManager.clear();
  };
</script>

<UserPageLayout hideNavbar={assetMultiSelectManager.selectionActive} title={data.meta.title} scrollbar={false}>
  <TimelineRouteGroupingBar {...timelineGrouping.barProps} />
  <Timeline
    enableRouting={true}
    withStacked={true}
    bind:timelineManager
    {options}
    assetInteraction={assetMultiSelectManager}
    {...timelineGrouping.timelineProps}
  >
    {#snippet empty()}
      <EmptyPlaceholder text={$t('no_favorites_message')} class="mx-auto mt-10" />
    {/snippet}
  </Timeline>
</UserPageLayout>

<!-- Multiselection mode app bar -->
{#if assetMultiSelectManager.selectionActive}
  <AssetSelectControlBar>
    {const Actions = $derived(getAssetBulkActions($t))}
    <CommandPaletteDefaultProvider name={$t('assets')} actions={Object.values(Actions)} />
    <ActionButton action={Actions.Favorite} />
    <ActionButton action={Actions.Unfavorite} />
    <ActionButton action={Actions.CreateSharedLink} />
    <SelectAllAction {timelineManager} assetInteraction={assetMultiSelectManager} />
    <ActionButton action={Actions.AddToAlbum} />
    <ButtonContextMenu icon={mdiDotsVertical} title={$t('menu')}>
      <DownloadAction menuItem />
      <RotateAction />
      <ActionMenuItem action={Actions.ChangeDate} />
      <ActionMenuItem action={Actions.ChangeDescription} />
      <ActionMenuItem action={Actions.ChangeLocation} />
      <ActionMenuItem action={Actions.Archive} />
      <ActionMenuItem action={Actions.Unarchive} />
      <ActionMenuItem action={Actions.Tag} />
      <PrivateMarkMenuItems />
      <SetVisibilityAction menuItem onVisibilitySet={handleSetVisibility} />
      <DeleteAssetsAction
        menuItem
        onAssetDelete={(assetIds) => timelineManager.removeAssets(assetIds)}
        onUndoDelete={(assets) => timelineManager.upsertAssets(assets)}
      />
    </ButtonContextMenu>
  </AssetSelectControlBar>
{/if}
