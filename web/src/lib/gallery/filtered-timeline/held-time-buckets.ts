import type { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
import { getTimelineManagerTimeBuckets } from '#lib/utils/timeline-zoom-navigation.ts';

type TimeBuckets = ReturnType<typeof getTimelineManagerTimeBuckets>;

/**
A timeline's buckets for a temporal picker. A reload empties the timeline before it refills it, which would
collapse the picker and move every section below it, so the last loaded buckets stand in until it is done.
`scope` is what the buckets belong to (an album or space id): they never carry over to another one.
*/
export class HeldTimeBuckets {
  #held?: { timeline: TimelineManager; scope: string; buckets: TimeBuckets };

  read(timeline: TimelineManager | undefined, scope: string): TimeBuckets {
    const held = this.#held;
    if (timeline?.isInitialized === false && held?.timeline === timeline && held.scope === scope) {
      return held.buckets;
    }
    const buckets = getTimelineManagerTimeBuckets(timeline);
    this.#held = timeline && { timeline, scope, buckets };
    return buckets;
  }

  clear() {
    this.#held = undefined;
  }
}
