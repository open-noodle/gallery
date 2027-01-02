<script lang="ts">
  import UserPageLayout from '#lib/components/layouts/UserPageLayout.svelte';
  import EmptyPlaceholder from '#lib/components/shared-components/EmptyPlaceholder.svelte';
  import ButtonContextMenu from '#lib/components/shared-components/context-menu/ButtonContextMenu.svelte';
  import AssetSelectControlBar from '#lib/components/timeline/AssetSelectControlBar.svelte';
  import Timeline from '#lib/components/timeline/Timeline.svelte';
  import TimelineRouteGroupingBar from '#lib/components/timeline/TimelineRouteGroupingBar.svelte';
  import DownloadAction from '#lib/components/timeline/actions/DownloadAction.svelte';
  import SelectAllAction from '#lib/components/timeline/actions/SelectAllAction.svelte';
  import { timelineGroupingProps } from '#lib/gallery/filtered-timeline/timeline-grouping.svelte.ts';
  import PrivateMarkMenuItems from '#lib/gallery/private-mode/PrivateMarkMenuItems.svelte';
  import PrivateModeUnlockModal from '#lib/gallery/private-mode/PrivateModeUnlockModal.svelte';
  import { privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
  import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
  import { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
  import { Button, Icon, Text, modalManager } from '@immich/ui';
  import { mdiDotsVertical, mdiLockOutline } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  /**
  The photos the user marked private, opened by "Show" in Account settings → Private mode
  (specs/2026-12-27-private-mode-design.md, "Web"). A timeline filtered to `isPrivate`, which the server fills only for
  this session while it is unlocked; locked, the page shows the count and offers the unlock. Photos unmarked here
  leave the page. Route: `routes/(user)/private`.
  */
  type Props = {
    title: string;
  };

  let { title }: Props = $props();

  onMount(() => privateMode.load());

  let timelineManager = $state<TimelineManager>() as TimelineManager;
  const timelineGrouping = timelineGroupingProps(() => timelineManager);
  const options = $derived({ isPrivate: true, grouping: timelineGrouping.grouping });
  const count = $derived(privateMode.state?.privateCount ?? 0);

  const onMarked = (ids: string[], isPrivate: boolean) => {
    if (!isPrivate) {
      timelineManager.removeAssets(ids);
    }
  };

  const unlock = () => modalManager.show(PrivateModeUnlockModal, {});
</script>

<UserPageLayout {title} hideNavbar={assetMultiSelectManager.selectionActive} scrollbar={false}>
  {#if privateMode.unlocked}
    <TimelineRouteGroupingBar {...timelineGrouping.barProps} />
    <Timeline
      enableRouting={true}
      bind:timelineManager
      {options}
      assetInteraction={assetMultiSelectManager}
      {...timelineGrouping.timelineProps}
    >
      {#snippet empty()}
        <EmptyPlaceholder text={$t('private_photos_empty')} title={$t('nothing_here_yet')} class="mx-auto mt-10" />
      {/snippet}
    </Timeline>
  {:else if privateMode.state}
    <div
      class="mx-auto mt-16 flex max-w-md flex-col items-center gap-4 text-center"
      data-testid="private-photos-locked"
    >
      <Icon icon={mdiLockOutline} size="48" aria-hidden />
      <Text>{$t('private_mode_marked_count', { values: { count } })}</Text>
      <Text size="small" color="muted">{$t('private_photos_locked')}</Text>
      {#if privateMode.enabled}
        <Button onclick={unlock} shape="round" data-testid="private-photos-unlock">
          {$t('private_mode_show_private_photos')}
        </Button>
      {/if}
    </div>
  {/if}
</UserPageLayout>

{#if privateMode.unlocked && assetMultiSelectManager.selectionActive}
  <AssetSelectControlBar>
    <SelectAllAction withText {timelineManager} assetInteraction={assetMultiSelectManager} />
    <ButtonContextMenu icon={mdiDotsVertical} title={$t('menu')}>
      <DownloadAction menuItem />
      <PrivateMarkMenuItems {onMarked} />
    </ButtonContextMenu>
  </AssetSelectControlBar>
{/if}
