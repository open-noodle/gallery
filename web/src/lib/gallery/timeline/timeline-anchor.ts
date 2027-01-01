import type { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
import type { TimelineBucketDate, TimelineTemporalAnchor } from '#lib/managers/timeline-manager/types.ts';
import { clamp } from 'lodash-es';
import { tick } from 'svelte';
import { PHOTO_MARGIN, findNearestLoaded, nearestBucketDate } from './nearest-photo';
import { HEADING_HEIGHT } from './overview/overview-layout';
import { ringMonth, ringPhoto } from './overview/ring';

type TimelineTemporalAnchorTarget = {
  top: number;
  height: number;
};

function matchesAnchorDate(date: TimelineBucketDate, anchor: TimelineTemporalAnchor) {
  // A bucket without a month (year overview) matches on the year alone, so a
  // month-precision anchor still resolves when the grouping is coarser than the anchor.
  return (
    date.year === anchor.year && (anchor.month === undefined || date.month === undefined || date.month === anchor.month)
  );
}

function targetIsInViewport(timelineManager: TimelineManager, target: TimelineTemporalAnchorTarget): boolean {
  const viewportTop = timelineManager.scrollTop;
  const viewportBottom = viewportTop + timelineManager.viewportHeight;
  const targetBottom = target.top + target.height;

  return targetBottom > viewportTop && target.top < viewportBottom;
}

function getScrollTopForTarget(timelineManager: TimelineManager, target: TimelineTemporalAnchorTarget): number {
  return Math.min(target.top, Math.max(0, timelineManager.maxScroll));
}

export function getTimelineTemporalAnchorTarget(
  timelineManager: TimelineManager,
  anchor: TimelineTemporalAnchor,
): TimelineTemporalAnchorTarget | undefined {
  if (timelineManager.grouping === 'day') {
    const month = timelineManager.months.find(({ yearMonth }) => matchesAnchorDate(yearMonth, anchor));

    if (!month) {
      return;
    }

    return { top: month.top, height: month.height };
  }

  const bucket = timelineManager.timelineBuckets.find((bucket) => matchesAnchorDate(bucket.date, anchor));
  if (!bucket) {
    return;
  }

  // The year stays pinned above its months.
  const covered = timelineManager.grouping === 'month' ? HEADING_HEIGHT : 0;
  return { top: Math.max(0, bucket.top - covered), height: bucket.height + covered };
}

/**
The date currently at the top of the viewport, expressed as a temporal anchor
for the active grouping. Used to preserve the visible position when the user
changes the grouping granularity, so the rebuilt timeline can scroll back to it
instead of jumping to the most recent content.
*/
export function getTimelineTopVisibleAnchor(timelineManager: TimelineManager): TimelineTemporalAnchor | undefined {
  if (!timelineManager?.isInitialized) {
    return undefined;
  }

  const { scrollTop } = timelineManager;

  // When the viewport top sits above the first card/month, the top section (e.g. the memories
  // strip) is showing and there is nothing to anchor to. Return undefined so callers keep the
  // current top position instead of scrolling down past the top section on a grouping change.
  if (timelineManager.grouping === 'day') {
    const months = timelineManager.months;
    if (!months || months.length === 0) {
      return undefined;
    }
    const month =
      months.find((month) => scrollTop >= month.top && scrollTop < month.top + month.height) ??
      (scrollTop < months[0].top ? undefined : months[0]);
    if (!month) {
      return undefined;
    }
    return { year: month.yearMonth.year, month: month.yearMonth.month };
  }

  const buckets = timelineManager.timelineBuckets;
  if (!buckets || buckets.length === 0) {
    return undefined;
  }
  const visibleTop = scrollTop + (timelineManager.grouping === 'month' ? HEADING_HEIGHT : 0);
  if (visibleTop < buckets[0].top) {
    return undefined;
  }
  // Cards leave gaps between them: the first one still reaching below the top, not the one exactly at it.
  const bucket = buckets.find((bucket) => bucket.top + bucket.height > visibleTop) ?? buckets.at(-1)!;

  return bucket.date.month === undefined
    ? { year: bucket.date.year }
    : { year: bucket.date.year, month: bucket.date.month };
}

export function scrollTimelineToTemporalAnchor(
  timelineManager: TimelineManager,
  anchor: TimelineTemporalAnchor,
): boolean {
  const target = getTimelineTemporalAnchorTarget(timelineManager, anchor);
  if (!target) {
    return false;
  }

  timelineManager.scrollTo(getScrollTopForTarget(timelineManager, target));
  return targetIsInViewport(timelineManager, target);
}

const scrollTimelineToPhoto = async (
  timelineManager: TimelineManager,
  { year, month, assetId }: TimelineTemporalAnchor,
  isCancelled: () => boolean,
) => {
  if (!assetId || month === undefined || timelineManager.grouping !== 'day') {
    return false;
  }
  await timelineManager.loadTimelineMonth({ year, month }, { cancelable: false });
  if (isCancelled()) {
    return false;
  }
  const position = timelineManager.months
    .find(({ yearMonth }) => yearMonth.year === year && yearMonth.month === month)
    ?.findAssetAbsolutePosition(assetId);
  if (!position) {
    return false;
  }
  timelineManager.scrollTo(Math.min(Math.max(0, position.top - PHOTO_MARGIN), Math.max(0, timelineManager.maxScroll)));
  return true;
};

/** Goes to the photo, or period, closest to the anchor. False when the photos are not there yet. */
const scrollToNearest = async (
  timelineManager: TimelineManager,
  anchor: TimelineTemporalAnchor,
  isCancelled: () => boolean,
): Promise<boolean> => {
  const { date, offset = PHOTO_MARGIN } = anchor.nearest ?? {};
  const bucket = nearestBucketDate(timelineManager.timelineBuckets, date ?? anchor);
  if (!bucket) {
    // Nothing matches: there is nowhere to go until the filters change again.
    return true;
  }
  const { year, month } = bucket;
  if (!scrollTimelineToTemporalAnchor(timelineManager, { year, month })) {
    return false;
  }
  if (timelineManager.grouping !== 'day' || month === undefined || !date) {
    return true;
  }
  await timelineManager.loadTimelineMonth({ year, month }, { cancelable: false });
  if (isCancelled()) {
    return false;
  }
  const asset = findNearestLoaded(timelineManager, date, anchor.assetId);
  if (!asset) {
    return true;
  }
  const go = () => {
    const position = timelineManager.getTimelineMonthByAssetId(asset.id)?.findAssetAbsolutePosition(asset.id);
    if (position) {
      // The photo itself goes back to its height on screen. Another one is shown whole, under its day title.
      const lowest = Math.max(PHOTO_MARGIN, timelineManager.viewportHeight - position.height);
      const at = asset.id === anchor.assetId ? offset : clamp(offset, PHOTO_MARGIN, lowest);
      timelineManager.scrollTo(clamp(position.top - at, 0, Math.max(0, timelineManager.maxScroll)));
    }
  };
  go();
  // The page may only now have the height that the loaded month gives it, which cut the scroll short.
  await tick();
  if (isCancelled()) {
    return false;
  }
  go();
  return true;
};

/**
Scrolls to the anchor, and points out the photo or month the user clicked in the view before. False while the target
is not laid out yet, or when it was cancelled. A photo that is no longer there leaves the timeline at its month.
*/
export async function resolveTemporalAnchor(
  timelineManager: TimelineManager,
  anchor: TimelineTemporalAnchor,
  scope: ParentNode | undefined,
  isCancelled: () => boolean,
): Promise<boolean> {
  if (anchor.nearest) {
    return scrollToNearest(timelineManager, anchor, isCancelled);
  }
  if (!scrollTimelineToTemporalAnchor(timelineManager, anchor)) {
    return false;
  }
  const { year, month, assetId, mark } = anchor;
  const isAtPhoto = await scrollTimelineToPhoto(timelineManager, anchor, isCancelled);
  if (isCancelled()) {
    // The view has moved on: its next anchor must not be taken for this one, reached.
    return false;
  }
  if (isAtPhoto && scope) {
    ringPhoto(scope, assetId!);
  } else if (mark && month !== undefined && scope) {
    ringMonth(scope, { year, month });
  }
  return true;
}

/**
Runs `step` on the next animation frame, and again on each later frame while it returns false,
at most `maxRetries` more times: the wait the timeline and the gallery viewer both need for an
anchor's target to be laid out. Returns a cleanup that cancels the pending frame; a step already
running sees it through `isCancelled`.
*/
export function retryOnAnimationFrames(
  step: (frame: number, isCancelled: () => boolean) => boolean | Promise<boolean>,
  maxRetries: number,
): () => void {
  let cancelled = false;
  let pending: number | undefined;
  const isCancelled = () => cancelled;
  const run = async (frame: number) => {
    if (cancelled || (await step(frame, isCancelled)) || cancelled || frame >= maxRetries) {
      return;
    }
    pending = requestAnimationFrame(() => void run(frame + 1));
  };

  pending = requestAnimationFrame(() => void run(0));
  return () => {
    cancelled = true;
    if (pending !== undefined) {
      cancelAnimationFrame(pending);
    }
  };
}
