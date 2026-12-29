import type { OverviewGrouping } from './overview-layout';
import type { OverviewPhoto } from './overview-picks';

export type OverviewMonth = { month: number; count: number; photos?: readonly OverviewPhoto[] };

/** One card: a year or a month, and what is known of it so far. */
export type OverviewPeriod = {
  grouping: OverviewGrouping | 'day';
  viewId: string;
  timeBucket: string;
  date: { year: number; month?: number };
  count: number;
  /** Sorted by date; undefined until loaded. */
  photos?: readonly OverviewPhoto[];
  places: readonly string[];
  /** The months of a year that have photos. */
  months?: readonly OverviewMonth[];
};
