import type { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
import type { TimelineAsset, TimelineTemporalAnchor } from '#lib/managers/timeline-manager/types.ts';
import { getOrderingDate, toTimelineAsset } from '#lib/utils/timeline-util.ts';
import { AssetOrderBy, type AssetResponseDto } from '@immich/sdk';
import { isEqual } from 'lodash-es';
import { tick } from 'svelte';
import { PHOTO_MARGIN, findNearestLoaded } from './nearest-photo';
import { getTimelineTopVisibleAnchor, scrollTimelineToTemporalAnchor } from './timeline-anchor';

/** Rounding, not scrolling. */
const SAME_PLACE_PX = 3;

/** Longer than any step of the filter panel sliding in or out. */
const PANEL_MS = 1000;

type Shown = TimelineTemporalAnchor | { id: string; offset: number };

const offsetOf = (timelineManager: TimelineManager, assetId: string) => {
  const position = timelineManager.getTimelineMonthByAssetId(assetId)?.findAssetAbsolutePosition(assetId);
  return position && { offset: position.top - timelineManager.scrollTop, height: position.height };
};

/** The first photo that is at least half in view. */
const findTopPhoto = (timelineManager: TimelineManager): TimelineAsset | undefined => {
  const { scrollTop, headerHeight } = timelineManager;
  for (const month of timelineManager.months) {
    if (month.top + month.height <= scrollTop) {
      continue;
    }
    if (!month.isLoaded) {
      return;
    }
    for (const day of month.timelineDays) {
      const top = month.top + day.top + headerHeight;
      for (const { asset, position } of day.viewerAssets) {
        if (position && top + position.top + position.height / 2 >= scrollTop) {
          return asset;
        }
      }
    }
  }
};

const isInView = (timelineManager: TimelineManager, shown: Shown) => {
  if (!('id' in shown)) {
    return isEqual(getTimelineTopVisibleAnchor(timelineManager), shown);
  }
  const found = offsetOf(timelineManager, shown.id);
  return !!found && found.offset + found.height > 0 && found.offset < timelineManager.viewportHeight;
};

const toAnchor = (asset: TimelineAsset, orderBy: AssetOrderBy, offset: number): TimelineTemporalAnchor => {
  const date = getOrderingDate(asset, orderBy);
  return { year: date.year, month: date.month, assetId: asset.id, nearest: { date, offset } };
};

/**
Where the user is in the timeline while its filters change. It is remembered once and kept until they scroll, so a
filter that shows another moment, or nothing, still leads back to where it was added.
*/
export class KeptPlace {
  #place: TimelineTemporalAnchor | undefined;
  /** What was on screen when the timeline got there; undefined while it is on its way. */
  #shown?: Shown;
  /** The width that was laid out for. */
  #width = 0;
  /** Until when the rows are taken to move because of the filter panel, not the user. */
  #heldUntil = 0;
  /** The user had scrolled away before the width changed. */
  #left = false;

  /**
  Call before the timeline reloads. The anchor to go to after it; undefined for the top. `viewed` is the photo open in the
  viewer, which is the place then: the timeline under it is hidden, and has no scroll position.
  */
  keep(
    timelineManager: TimelineManager | undefined,
    { viewed, atAssetId }: { viewed?: AssetResponseDto; atAssetId?: string | null } = {},
  ): TimelineTemporalAnchor | undefined {
    if (viewed) {
      const orderBy = timelineManager?.getOrderBy() ?? AssetOrderBy.TakenAt;
      this.#place = toAnchor(toTimelineAsset(viewed), orderBy, PHOTO_MARGIN);
    } else if (timelineManager?.isInitialized && timelineManager.assetCount > 0) {
      const isStillThere = this.#place && !this.hasMoved(timelineManager);
      this.#place = isStillThere ? this.#place : this.#look(timelineManager, atAssetId);
    }
    this.#shown = undefined;
    this.#left = false;
    return this.#place && { ...this.#place };
  }

  /** Call when the timeline has gone to the anchor. The photo it shows for it, if any. */
  arrive(timelineManager: TimelineManager | undefined): string | undefined {
    const date = this.#place?.nearest?.date;
    if (!timelineManager?.isInitialized || !this.#place || timelineManager.assetCount === 0) {
      return;
    }
    this.#width = timelineManager.viewportWidth;
    if (timelineManager.grouping !== 'day') {
      this.#shown = getTimelineTopVisibleAnchor(timelineManager);
      return;
    }
    const asset = date && findNearestLoaded(timelineManager, date, this.#place.assetId);
    const found = asset && offsetOf(timelineManager, asset.id);
    this.#shown = found ? { id: asset.id, offset: found.offset } : getTimelineTopVisibleAnchor(timelineManager);
    return asset?.id;
  }

  /** Call when the filter panel opens or closes, before the timeline has its new width. */
  hold(timelineManager: TimelineManager) {
    this.#left = this.hasMoved(timelineManager);
    this.#heldUntil = performance.now() + PANEL_MS;
  }

  /**
  Call when the width may have changed: the rows are laid out anew, and what was shown for the place goes back to its
  height on screen, unless the user had scrolled away.
  */
  async relayout(timelineManager: TimelineManager) {
    const shown = this.#shown;
    if (!shown || timelineManager.viewportWidth === this.#width) {
      return;
    }
    this.#width = timelineManager.viewportWidth;
    if (performance.now() < this.#heldUntil) {
      // The panel slides, and a slow page takes longer for it.
      this.#heldUntil = performance.now() + PANEL_MS;
    } else {
      // A phone was turned: all there is to go by is whether the photo is still on screen.
      this.#left ||= !isInView(timelineManager, shown);
    }
    if (this.#left) {
      return;
    }
    const go = () => {
      if ('id' in shown) {
        const found = offsetOf(timelineManager, shown.id);
        if (found) {
          timelineManager.scrollTo(timelineManager.scrollTop + found.offset - shown.offset);
        }
      } else {
        scrollTimelineToTemporalAnchor(timelineManager, shown);
      }
    };
    go();
    // The page may only now have its new height, which cut the scroll short.
    await tick();
    if (this.#shown === shown) {
      go();
    }
  }

  /** The user scrolled since the timeline went to the kept place. */
  hasMoved(timelineManager: TimelineManager): boolean {
    const shown = this.#shown;
    if (!shown) {
      return false;
    }
    if (this.#left) {
      return true;
    }
    if ('id' in shown) {
      const found = offsetOf(timelineManager, shown.id);
      return !found || Math.abs(found.offset - shown.offset) > found.height / 4;
    }
    return !isEqual(getTimelineTopVisibleAnchor(timelineManager), shown);
  }

  forget() {
    this.#place = undefined;
    this.#shown = undefined;
    this.#left = false;
  }

  #look(timelineManager: TimelineManager, atAssetId?: string | null): TimelineTemporalAnchor | undefined {
    const top = getTimelineTopVisibleAnchor(timelineManager);
    if (!top || timelineManager.scrollTop <= SAME_PLACE_PX) {
      return;
    }
    if (timelineManager.grouping === 'day') {
      // The photo the address names, while it is still on screen: opening a link may show it at the bottom.
      const named = atAssetId ? offsetOf(timelineManager, atAssetId) : undefined;
      const isNamedInView =
        named &&
        named.offset + named.height / 2 >= 0 &&
        named.offset + named.height / 2 <= timelineManager.viewportHeight;
      const asset = isNamedInView
        ? timelineManager.getTimelineMonthByAssetId(atAssetId!)?.findAssetById({ id: atAssetId! })
        : findTopPhoto(timelineManager);
      const found = asset && offsetOf(timelineManager, asset.id);
      if (found) {
        return toAnchor(asset, timelineManager.getOrderBy(), found.offset);
      }
    }
    return { ...top, nearest: {} };
  }
}
