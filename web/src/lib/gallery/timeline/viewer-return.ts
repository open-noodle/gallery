import type { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
import { tick } from 'svelte';

type Manager = Pick<TimelineManager, 'scrollTop' | 'scrollTo' | 'isScrollingOnLoad' | 'getTimelineMonthByAssetId'>;

/**
Puts the timeline back where it was when a photo was opened, with that photo at the same height on screen. The scroll
position alone does not do that: months above that load while the viewer hides the timeline move everything below them.
*/
export class ViewerReturn {
  #opened: { assetId: string; offset: number } | undefined;

  /** Call while the timeline is still on screen. */
  remember(timelineManager: Manager, assetId: string) {
    const position = timelineManager.getTimelineMonthByAssetId(assetId)?.findAssetAbsolutePosition(assetId);
    this.#opened = position && { assetId, offset: position.top - timelineManager.scrollTop };
  }

  /** False when no photo was opened from here, or it is no longer in the timeline. */
  async restore(timelineManager: Manager): Promise<boolean> {
    const opened = this.#opened;
    this.#opened = undefined;
    if (!opened) {
      return false;
    }
    try {
      // As for scrolling to a photo: the height of the page has to follow at once, or it cuts the scroll short.
      timelineManager.isScrollingOnLoad = true;
      await tick();
      // Only among the photos that are loaded. The server is not asked: one that was deleted meanwhile is an error there.
      const month = timelineManager.getTimelineMonthByAssetId(opened.assetId);
      const position = month?.findAssetAbsolutePosition(opened.assetId);
      if (!position) {
        return false;
      }
      timelineManager.scrollTo(position.top - opened.offset);
      return true;
    } finally {
      timelineManager.isScrollingOnLoad = false;
    }
  }
}
