import { getTimelineAlbumQueryOptions, mergeTimeBuckets } from '#lib/gallery/timeline/album-picker-support.ts';
import { getOpeningMonths, requestEarly } from '#lib/gallery/timeline/early-months.ts';
import { toTimeBucketsRequest } from '#lib/gallery/timeline/request-options.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import type {
  TimelineBucketDate,
  TimelineGrouping,
  TimelineManagerOptions,
  TimelineTemporalAnchor,
} from '#lib/managers/timeline-manager/types.ts';
import {
  AssetOrder,
  TimeBucketSize,
  getTimeBucketHighlights,
  getTimeBuckets,
  type TimeBucketHighlightsResponseDto,
  type TimeBucketsResponseDto,
} from '@immich/sdk';
import { chunk, sortBy } from 'lodash-es';
import { SMALL_CARD, layoutOverview, type Box, type OverviewLayout } from './overview/overview-layout';
import type { OverviewMonth, OverviewPeriod } from './overview/overview-period';
import type { OverviewPhoto } from './overview/overview-picks';
import { overviewSize } from './overview/overview-size.svelte';

/** How many photos a card may need: a full row, a compact card or a year's cover, and the color of a year's bar. */
const ROW_PHOTOS = 60;
const CARD_PHOTOS = 12;
const BAR_PHOTOS = 3;
/** Keeps the query string of a request well inside what proxies accept. */
const BUCKETS_PER_REQUEST = 60;

const NO_PLACE: Box = { left: 0, top: 0, width: 0, height: 0 };

export function getTimeBucketSizeForGrouping(grouping: TimelineGrouping): TimeBucketSize {
  switch (grouping) {
    case 'year': {
      return TimeBucketSize.Year;
    }
    case 'month': {
      return TimeBucketSize.Month;
    }
    case 'day': {
      return TimeBucketSize.Day;
    }
  }
}

function getMonthBucket(timeBucket: string) {
  const [year, month] = timeBucket.split('-', 2);
  return `${year}-${month}-01`;
}

function getBucketDate(grouping: TimelineGrouping, timeBucket: string): TimelineBucketDate {
  const [year, month, day] = timeBucket.split('-').map(Number);

  if (grouping === 'year') {
    return { year };
  }

  if (grouping === 'month') {
    return { year, month };
  }

  return { year, month, day };
}

export function aggregateDayBucketsByMonth(
  timeBuckets: TimeBucketsResponseDto[],
  order: AssetOrder = AssetOrder.Desc,
): TimeBucketsResponseDto[] {
  // eslint-disable-next-line svelte/prefer-svelte-reactivity
  const months = new Map<string, TimeBucketsResponseDto>();

  for (const bucket of timeBuckets) {
    const timeBucket = getMonthBucket(bucket.timeBucket);
    const existing = months.get(timeBucket);
    months.set(timeBucket, {
      timeBucket,
      count: (existing?.count ?? 0) + bucket.count,
    });
  }

  return [...months.values()].sort((a, b) =>
    order === AssetOrder.Asc ? a.timeBucket.localeCompare(b.timeBucket) : b.timeBucket.localeCompare(a.timeBucket),
  );
}

/** Months summed into years, each with its months: Years draws a bar for every one of them. */
export function aggregateMonthBucketsByYear(timeBuckets: TimeBucketsResponseDto[]) {
  // eslint-disable-next-line svelte/prefer-svelte-reactivity
  const years = new Map<string, TimeBucketsResponseDto & { months: OverviewMonth[] }>();
  for (const { timeBucket, count } of timeBuckets) {
    const [year, month] = timeBucket.split('-', 2);
    const key = `${year}-01-01`;
    const entry = years.get(key) ?? { timeBucket: key, count: 0, months: [] };
    entry.count += count;
    entry.months.push({ month: Number(month), count });
    years.set(key, entry);
  }
  return [...years.values()];
}

type TimelineBucketManager = {
  topSectionHeight: number;
  placeOf?: (bucket: TimelineBucket) => Box | undefined;
};

export class TimelineBucket implements OverviewPeriod {
  readonly grouping: TimelineGrouping;
  readonly timeBucket: string;
  readonly count: number;
  readonly date: TimelineBucketDate;
  readonly isLoaded = true;
  photos = $state.raw<readonly OverviewPhoto[]>();
  places = $state.raw<readonly string[]>([]);
  months = $state.raw<readonly OverviewMonth[]>();

  #manager: TimelineBucketManager;

  constructor(
    manager: TimelineBucketManager,
    grouping: TimelineGrouping,
    timeBucket: TimeBucketsResponseDto & { months?: OverviewMonth[] },
  ) {
    this.#manager = manager;
    this.grouping = grouping;
    this.timeBucket = timeBucket.timeBucket;
    this.count = timeBucket.count;
    this.months = timeBucket.months;
    this.date = getBucketDate(grouping, timeBucket.timeBucket);
  }

  get viewId() {
    return `${this.grouping}:${this.timeBucket}`;
  }

  get place() {
    return this.#manager.placeOf?.(this) ?? NO_PLACE;
  }

  get height() {
    return this.place.height;
  }

  get top() {
    return this.place.top + this.#manager.topSectionHeight;
  }
}

type TimelineBucketLayoutHost = {
  topSectionHeight: number;
  viewportWidth: number;
  grouping: TimelineGrouping;
  timelineBuckets: TimelineBucket[];
};

const NO_LAYOUT: OverviewLayout = { columns: 1, rows: false, places: [], headings: [], height: 0 };

/**
Gallery's day/month/year grouping as one layout object. Upstream's `TimelineManager` keeps its months for the
day view and guards into this object (`grouping !== 'day'`) for the year/month cards: fetching and merging the
time buckets, laying them out, their height and count, and the lazily loaded photos of each card.
*/
export class TimelineBucketLayout {
  #host: TimelineBucketLayoutHost;
  #options: TimelineManagerOptions = {};
  #generation = 0;
  /** The photos asked for so far, per bucket. */
  // eslint-disable-next-line svelte/prefer-svelte-reactivity
  #requested = new Map<string, number>();
  #pending = $state(0);

  readonly overview: OverviewLayout = $derived.by(() => {
    const { grouping, timelineBuckets, viewportWidth } = this.#host;
    return grouping === 'day'
      ? NO_LAYOUT
      : layoutOverview(grouping, timelineBuckets, viewportWidth, overviewSize.columns(grouping, viewportWidth));
  });
  readonly #places = $derived.by(
    // eslint-disable-next-line svelte/prefer-svelte-reactivity
    () => new Map(this.#host.timelineBuckets.map(({ timeBucket }, index) => [timeBucket, this.overview.places[index]])),
  );

  constructor(host: TimelineBucketLayoutHost) {
    this.#host = host;
  }

  get topSectionHeight() {
    return this.#host.topSectionHeight;
  }

  placeOf({ timeBucket }: TimelineBucket) {
    return this.#places.get(timeBucket);
  }

  get height() {
    return this.overview.height;
  }

  /** Photos of the cards on screen are on their way. */
  get isLoading() {
    return this.#pending > 0;
  }

  get count() {
    let count = 0;
    for (const bucket of this.#host.timelineBuckets) {
      count += bucket.count;
    }
    return count;
  }

  /**
  The time buckets of `options` at `grouping`, merged with those of its `timelineAlbumId` overlay. Years are read by
  month and summed in `apply`.
  */
  async fetch(options: TimelineManagerOptions, grouping: TimelineGrouping, signal: AbortSignal) {
    const bucketSize = getTimeBucketSizeForGrouping(grouping === 'year' ? 'month' : grouping);
    const albumQueryOptions = getTimelineAlbumQueryOptions(options, bucketSize);
    const [timebuckets, albumTimebuckets] = await Promise.all([
      getTimeBuckets({ ...authManager.params, ...toTimeBucketsRequest(options, bucketSize) }, { signal }),
      albumQueryOptions
        ? getTimeBuckets({ ...authManager.params, ...albumQueryOptions }, { signal })
        : Promise.resolve([]),
    ]);
    return albumTimebuckets.length > 0 ? mergeTimeBuckets(timebuckets, albumTimebuckets, options.order) : timebuckets;
  }

  /**
  Shows `timeBuckets` as the bucket list and returns what the manager builds its months from: the day buckets
  summed per month in day grouping, none otherwise.
  */
  apply(options: TimelineManagerOptions, grouping: TimelineGrouping, timeBuckets: TimeBucketsResponseDto[]) {
    this.#generation++;
    this.#options = options;
    this.#requested.clear();
    this.#pending = 0;
    this.#host.timelineBuckets = (grouping === 'year' ? aggregateMonthBucketsByYear(timeBuckets) : timeBuckets).map(
      (timeBucket) => new TimelineBucket(this, grouping, timeBucket),
    );
    return grouping === 'day' ? aggregateDayBucketsByMonth(timeBuckets, options.order) : [];
  }

  /** Drops the buckets; a response still in flight is discarded. */
  clear() {
    this.#generation++;
    this.#pending = 0;
    this.#host.timelineBuckets = [];
  }

  /** The view is about to change from cards to All, opening at `anchor` or at the top. */
  prepareDays(anchor?: TimelineTemporalAnchor) {
    if (this.#host.grouping !== 'day') {
      requestEarly(this.#options, getOpeningMonths(this.#host, anchor));
    }
  }

  /** Loads what the cards of `periods` show and do not have yet. */
  async loadHighlights(periods: readonly { timeBucket: string }[]) {
    const { grouping } = this.#host;
    if (grouping === 'day') {
      return;
    }
    // eslint-disable-next-line svelte/prefer-svelte-reactivity
    const wanted = new Set(periods.map(({ timeBucket }) => timeBucket));
    const buckets = this.#host.timelineBuckets.filter(({ timeBucket }) => wanted.has(timeBucket));

    const cards = this.#load(
      getTimeBucketSizeForGrouping(grouping),
      buckets.map(({ timeBucket }) => timeBucket),
      this.overview.rows ? ROW_PHOTOS : CARD_PHOTOS,
      (highlights) => {
        for (const bucket of buckets) {
          const found = highlights.get(bucket.timeBucket);
          // An answer for a small card may come after the one for a full row.
          if (!found || (bucket.photos && bucket.photos.length > found.assets.length)) {
            continue;
          }
          bucket.photos = found.assets;
          bucket.places = found.places;
        }
      },
    );
    if (grouping === 'month' || buckets.every(({ place }) => place.width < SMALL_CARD)) {
      return cards;
    }

    const monthOf = (bucket: TimelineBucket, month: number) =>
      `${bucket.timeBucket.slice(0, -5)}${String(month).padStart(2, '0')}-01`;
    const bars = this.#load(
      TimeBucketSize.Month,
      buckets.flatMap((bucket) => (bucket.months ?? []).map(({ month }) => monthOf(bucket, month))),
      BAR_PHOTOS,
      (highlights) => {
        for (const bucket of buckets) {
          bucket.months = bucket.months?.map((entry) => ({
            ...entry,
            photos: highlights.get(monthOf(bucket, entry.month))?.assets ?? entry.photos,
          }));
        }
      },
    );
    await Promise.all([cards, bars]);
  }

  async #load(
    bucketSize: TimeBucketSize,
    timeBuckets: string[],
    limit: number,
    apply: (highlights: Map<string, TimeBucketHighlightsResponseDto>) => void,
  ) {
    const key = (timeBucket: string) => `${bucketSize}:${timeBucket}`;
    const todo = timeBuckets.filter((timeBucket) => (this.#requested.get(key(timeBucket)) ?? 0) < limit);
    if (todo.length === 0) {
      return;
    }
    for (const timeBucket of todo) {
      this.#requested.set(key(timeBucket), limit);
    }

    const generation = this.#generation;
    this.#pending++;
    try {
      // Not aborted when the timeline reloads: the generation check below drops a late answer, and a request only
      // covers the cards on screen.
      const answers = await Promise.all(
        chunk(todo, BUCKETS_PER_REQUEST).map((part) => this.#fetch(bucketSize, part, limit)),
      );
      if (generation === this.#generation) {
        // eslint-disable-next-line svelte/prefer-svelte-reactivity
        apply(new Map(answers.flat().map((highlights) => [highlights.timeBucket, highlights])));
      }
    } catch {
      // The cards still name, count and open their period. They ask again when the cards on screen change.
      if (generation === this.#generation) {
        for (const timeBucket of todo) {
          this.#requested.delete(key(timeBucket));
        }
      }
    } finally {
      if (generation === this.#generation) {
        this.#pending--;
      }
    }
  }

  async #fetch(bucketSize: TimeBucketSize, timeBuckets: string[], limit: number) {
    // A bar shows no place, and finding the places is much of the work.
    const places = limit === BAR_PHOTOS ? { withPlaces: false } : {};
    const albumOptions = getTimelineAlbumQueryOptions(this.#options, bucketSize);
    const [main, album] = await Promise.all([
      getTimeBucketHighlights({
        ...authManager.params,
        ...toTimeBucketsRequest(this.#options, bucketSize),
        timeBuckets,
        limit,
        ...places,
      }),
      albumOptions
        ? getTimeBucketHighlights({ ...authManager.params, ...albumOptions, timeBuckets, limit, ...places })
        : Promise.resolve([]),
    ]);
    // eslint-disable-next-line svelte/prefer-svelte-reactivity
    const merged = new Map(main.map((highlights) => [highlights.timeBucket, highlights]));
    for (const highlights of album) {
      const own = merged.get(highlights.timeBucket);
      // eslint-disable-next-line svelte/prefer-svelte-reactivity
      const ids = new Set(own?.assets.map(({ id }) => id));
      merged.set(highlights.timeBucket, {
        ...highlights,
        places: own && own.places.length > 0 ? own.places : highlights.places,
        assets: sortBy([...(own?.assets ?? []), ...highlights.assets.filter(({ id }) => !ids.has(id))], 'date'),
      });
    }
    return [...merged.values()];
  }
}
