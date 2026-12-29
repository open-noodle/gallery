import type { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
import type { TimelineAsset, TimelineTemporalAnchor } from '#lib/managers/timeline-manager/types.ts';
import { getOrderingDate, toTimelineAsset } from '#lib/utils/timeline-util.ts';
import { AssetOrderBy, type AssetResponseDto } from '@immich/sdk';
import { isEqual } from 'lodash-es';
import { PHOTO_MARGIN, findNearestLoaded } from './nearest-photo';
import { getTimelineTopVisibleAnchor } from './timeline-anchor';

/** Rounding, not scrolling. */
const SAME_PLACE_PX = 3;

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
  /** How wide it was then. */
  #width = 0;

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

  /** The user scrolled since the timeline went to the kept place. */
  hasMoved(timelineManager: TimelineManager): boolean {
    const shown = this.#shown;
    if (!shown) {
      return false;
    }
    if ('id' in shown) {
      const found = offsetOf(timelineManager, shown.id);
      if (!found) {
        return true;
      }
      if (timelineManager.viewportWidth === this.#width) {
        // The panel closing and opening again leaves it a few pixels off.
        return Math.abs(found.offset - shown.offset) > found.height / 4;
      }
      // The filter panel closed, or the phone turned: the rows are new, and the photo is on another height by itself.
      return found.offset + found.height <= 0 || found.offset >= timelineManager.viewportHeight;
    }
    return !isEqual(getTimelineTopVisibleAnchor(timelineManager), shown);
  }

  forget() {
    this.#place = undefined;
    this.#shown = undefined;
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
