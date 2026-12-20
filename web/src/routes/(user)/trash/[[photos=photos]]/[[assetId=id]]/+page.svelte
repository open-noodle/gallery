<script lang="ts">
  import empty3Url from '#lib/assets/empty-3.svg';
  import UserPageLayout from '#lib/components/layouts/UserPageLayout.svelte';
  import EmptyPlaceholder from '#lib/components/shared-components/EmptyPlaceholder.svelte';
  import AssetSelectControlBar from '#lib/components/timeline/AssetSelectControlBar.svelte';
  import Timeline from '#lib/components/timeline/Timeline.svelte';
  import TimelineRouteGroupingBar from '#lib/components/timeline/TimelineRouteGroupingBar.svelte';
  import DeleteAssetsAction from '#lib/components/timeline/actions/DeleteAssetsAction.svelte';
  import SelectAllAction from '#lib/components/timeline/actions/SelectAllAction.svelte';
  import { timelineGroupingProps } from '#lib/gallery/filtered-timeline/timeline-grouping.svelte.ts';
  import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
  import { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
  import { getAssetStatisticsQuery } from '#lib/queries/asset.query.ts';
  import { createPreloadedQuery, createQuery } from '#lib/queries/client.ts';
  import { getUserConfigQuery } from '#lib/queries/config-user.query.ts';
  import { Route } from '#lib/route.ts';
  import { getTrashActions } from '#lib/services/trash.service.ts';
  import { handlePromiseError } from '#lib/utils.ts';
  import { t } from 'svelte-i18n';
  import { goto } from '$app/navigation';
  import type { PageData } from './$types';
  import RestoreAction from './RestoreAction.svelte';

  const query = createPreloadedQuery(getUserConfigQuery);
  const config = $derived(query.data);

  type Props = {
    data: PageData;
  };

  let { data }: Props = $props();

  let timelineManager = $state<TimelineManager>() as TimelineManager;
  const timelineGrouping = timelineGroupingProps(() => timelineManager);
  const options = $derived({ isTrashed: true, grouping: timelineGrouping.grouping });

  if (!config.trash.enabled) {
    handlePromiseError(goto(Route.photos()));
  }

  const trashCount = $derived(timelineManager?.assetCount ?? 0);
  const ownTrash = createQuery(() => {
    const options = getAssetStatisticsQuery({ isTrashed: true });
    return { ...options, queryKey: [...options.queryKey, String(trashCount)], enabled: trashCount > 0 };
  });
  const ownTrashCount = $derived(trashCount > 0 ? (ownTrash.data?.total ?? 0) : 0);
  const { Empty, RestoreAll } = $derived(getTrashActions($t, ownTrashCount, ownTrashCount === trashCount));
</script>

{#if config.trash.enabled}
  <UserPageLayout
    hideNavbar={assetMultiSelectManager.selectionActive}
    actions={assetMultiSelectManager.selectionActive ? [] : [Empty, RestoreAll]}
    title={data.meta.title}
    scrollbar={false}
  >
    <TimelineRouteGroupingBar {...timelineGrouping.barProps} />
    <Timeline
      enableRouting={true}
      bind:timelineManager
      {options}
      assetInteraction={assetMultiSelectManager}
      {...timelineGrouping.timelineProps}
    >
      <p class="p-4 font-medium text-gray-500/60 dark:text-gray-300/60">
        {$t('trashed_items_will_be_permanently_deleted_after', {
          values: { days: config.trash.days },
        })}
      </p>
      {#snippet empty()}
        <EmptyPlaceholder text={$t('trash_no_results_message')} src={empty3Url} class="mx-auto mt-10" />
      {/snippet}
    </Timeline>
  </UserPageLayout>
{/if}

{#if assetMultiSelectManager.selectionActive}
  <AssetSelectControlBar>
    <SelectAllAction {timelineManager} assetInteraction={assetMultiSelectManager} />
    {#if assetMultiSelectManager.isAllUserOwned}
      <DeleteAssetsAction force onAssetDelete={(assetIds) => timelineManager.removeAssets(assetIds)} />
      <RestoreAction onRestore={(assetIds) => timelineManager.removeAssets(assetIds)} />
    {/if}
  </AssetSelectControlBar>
{/if}
