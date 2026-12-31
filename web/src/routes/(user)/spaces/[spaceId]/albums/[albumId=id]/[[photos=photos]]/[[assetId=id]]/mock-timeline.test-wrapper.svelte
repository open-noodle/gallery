<script lang="ts">
  import type { TimelineGrouping, TimelineTemporalAnchor } from '#lib/managers/timeline-manager/types.ts';
  import type { ActivatableTimelineBucket } from '#lib/utils/timeline-zoom-navigation.ts';
  import { untrack, type Snippet } from 'svelte';
  import { mockTimelineState, mountedTimelines, type MockTimelineState } from './mock-timeline-state';

  interface Props {
    options?: Record<string, unknown>;
    enableRouting?: boolean;
    isSelectionMode?: boolean;
    singleSelect?: boolean;
    assetInteraction?: unknown;
    timelineManager?: Record<string, unknown>;
    space?: { id: string; canWrite: boolean };
    album?: { id: string };
    isShared?: boolean;
    grouping?: TimelineGrouping;
    onGroupingChange?: (grouping: TimelineGrouping) => void;
    onTimelineBucketActivate?: (bucket: ActivatableTimelineBucket) => void;
    temporalAnchor?: TimelineTemporalAnchor;
    onTemporalAnchorResolved?: () => void;
    children?: Snippet;
    empty?: Snippet;
  }

  let {
    options = {},
    enableRouting = false,
    isSelectionMode = false,
    singleSelect = false,
    assetInteraction,
    timelineManager = $bindable(),
    space,
    album,
    isShared = false,
    grouping = 'day',
    children,
    empty,
    // remaining props accepted but not used in mock rendering
    ...rest
  }: Props = $props();

  void rest;

  $effect(() => {
    const stub = { ...mockTimelineState };
    if (timelineManager) {
      Object.assign(timelineManager, stub);
    } else {
      timelineManager = stub;
    }
    // Read back through the page's state, so a test's writes are reactive.
    untrack(() => {
      mountedTimelines.push(timelineManager as unknown as MockTimelineState);
    });
  });

  const serializedOptions = $derived(JSON.stringify(options));
  // Detect which mode the page is in from the options shape
  const derivedMode = $derived('timelineAlbumId' in options ? 'add' : 'browse');
</script>

<div
  data-testid="space-album-timeline"
  data-enable-routing={String(enableRouting)}
  data-has-asset-interaction={String(assetInteraction !== undefined)}
  data-is-selection-mode={String(isSelectionMode)}
  data-single-select={String(singleSelect)}
  data-mode={derivedMode}
  data-grouping={grouping}
  data-space={JSON.stringify(space ?? null)}
  data-album={album?.id ?? ''}
  data-is-shared={String(isShared)}
>
  <div data-testid="timeline-options">{serializedOptions}</div>
  {@render children?.()}
  {@render empty?.()}
</div>
