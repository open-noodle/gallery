import type { TimelineGrouping } from '#lib/managers/timeline-manager/types.ts';

// Where everything on Years and Months goes, worked out before anything is drawn, as in the native apps.
// Design: specs/2026-12-28-web-overview-cards-design.md

/** Between cards. */
export const CARD_GAP = 12;
/** Between the photos of a card. */
export const PHOTO_GAP = 3;
/** Room beside the cards, for the ring around one. */
export const EDGE = 8;
/** The pinned year above its months, with the space below it. */
export const HEADING_HEIGHT = 66;
/** Cards narrower than this drop their details. */
export const SMALL_CARD = 280;
const SMALLEST_CARD = 172;
/** Below this a month has no room for a row of photos and gets the compact card. */
const MIN_ROW_WIDTH = 560;

export type OverviewGrouping = Exclude<TimelineGrouping, 'day'>;
export type Box = { left: number; top: number; width: number; height: number };
export type OverviewHeading = { year: number; count: number; top: number; height: number };
export type OverviewLayout = {
  columns: number;
  /** One month per row, across the full width. */
  rows: boolean;
  places: Box[];
  headings: OverviewHeading[];
  height: number;
};
export type LaidOutPeriod = { date: { year: number; month?: number }; count: number };

const cardArea = (width: number) => Math.max(0, width - 2 * EDGE);
const clamp = (value: number, low: number, high: number) => Math.min(high, Math.max(low, value));

/** The most cards that fit beside each other. */
export const mostColumns = (width: number) => Math.max(2, Math.floor(cardArea(width) / SMALLEST_CARD));

/** `chosen` cards per row as far as they fit; without a choice up to three years, or one month. */
export const resolveColumns = (grouping: OverviewGrouping, width: number, chosen?: number) => {
  const natural = grouping === 'year' ? Math.min(3, Math.floor(cardArea(width) / 360)) : 1;
  return clamp(chosen ?? natural, 1, mostColumns(width));
};

const cardHeight = (grouping: OverviewGrouping, width: number) => {
  if (grouping === 'month') {
    return width < SMALL_CARD ? 150 : 208;
  }
  if (width < SMALL_CARD) {
    return 190;
  }
  return width > 620 ? 340 : 290;
};

export function layoutOverview(
  grouping: OverviewGrouping,
  periods: readonly LaidOutPeriod[],
  viewWidth: number,
  columns: number,
): OverviewLayout {
  const area = cardArea(viewWidth);
  const width = Math.max(0, (area - CARD_GAP * (columns - 1)) / columns);
  const height = cardHeight(grouping, width);
  const places: Box[] = [];
  const headings: OverviewHeading[] = [];
  let top = grouping === 'year' ? EDGE : 0;
  let column = 0;

  const endRow = () => {
    if (column > 0) {
      column = 0;
      top += height + CARD_GAP;
    }
  };

  for (const { date, count } of periods) {
    if (grouping === 'month') {
      const current = headings.at(-1);
      if (current?.year === date.year) {
        current.count += count;
      } else {
        endRow();
        if (current) {
          current.height = top - current.top;
        }
        headings.push({ year: date.year, count, top, height: 0 });
        top += HEADING_HEIGHT;
      }
    }
    places.push({ left: EDGE + column * (width + CARD_GAP), top, width, height });
    if (++column === columns) {
      endRow();
    }
  }
  endRow();
  const last = headings.at(-1);
  if (last) {
    last.height = top - last.top;
  }
  return {
    columns,
    rows: grouping === 'month' && columns === 1 && area >= MIN_ROW_WIDTH,
    places,
    headings,
    height: periods.length === 0 ? 0 : top,
  };
}

/** The photos of a compact month card: a large one, and up to three beside it. */
export const compactCount = (count: number, width: number) => {
  if (width < SMALL_CARD || count < 2) {
    return 1;
  }
  if (count < 8) {
    return 2;
  }
  return count < 24 ? 3 : 4;
};

export function compactBoxes(photos: number, width: number, height: number): Box[] {
  if (photos < 2) {
    return photos === 1 ? [{ left: 0, top: 0, width, height }] : [];
  }
  const half = (width - PHOTO_GAP) / 2;
  const left = half + PHOTO_GAP;
  const below = photos - 2;
  const lowHeight = 94;
  const highHeight = below > 0 ? height - lowHeight - PHOTO_GAP : height;
  const lowWidth = (half - PHOTO_GAP * (below - 1)) / below;
  return [
    { left: 0, top: 0, width: half, height },
    { left, top: 0, width: half, height: highHeight },
    ...Array.from({ length: below }, (_, index) => ({
      left: left + index * (lowWidth + PHOTO_GAP),
      top: highHeight + PHOTO_GAP,
      width: lowWidth,
      height: lowHeight,
    })),
  ];
}

export type MonthRow = {
  /** How many units of the shared grid the photos cover. */
  span: number;
  /** The most photos the row has places for. */
  capacity: number;
  /** The photos do not reach the end: the last one melts into the background. */
  glow: boolean;
  boxes: (photos: number) => Box[];
};

/**
A month across the full width. Every photo edge of every month falls on one grid of columns, so months line up
whatever they hold. `distinct` is how many photos there are to show.
*/
export function monthRow(distinct: number, width: number, height: number): MonthRow {
  const units = 2 * Math.max(2, Math.round(width / 320));
  const pitch = (width + CARD_GAP) / units;
  const glow = 2 * distinct + 2 < units;
  const span = glow ? 2 * distinct + 1 : units;
  const small = span - 2;

  // The edge between two columns, set back by half the gap between photos.
  const edge = (unit: number) => unit * pitch - CARD_GAP / 2;

  const boxes = (photos: number) => {
    const rest = photos - 1;
    if (rest < 0) {
      return [];
    }
    // The first photo is two units wide, the others one. Units left over go around, starting after the first.
    const wide = [2, ...Array.from({ length: Math.min(small, rest) }, () => 1)];
    for (let left = small - (wide.length - 1), at = wide.length > 1 ? 1 : 0; left > 0; left--) {
      wide[at]++;
      at = (at + 1) % wide.length;
    }
    let spare = rest - (wide.length - 1);
    let unit = 0;
    const result: Box[] = [];
    for (const [column, size] of wide.entries()) {
      const left = column === 0 ? 0 : edge(unit) + PHOTO_GAP / 2;
      unit += size;
      const right = unit === units ? width : edge(unit) - PHOTO_GAP / 2;
      const box = { left, top: 0, width: right - left, height };
      if (column % 2 === 1 && spare > 0) {
        spare--;
        const half = (height - PHOTO_GAP) / 2;
        result.push({ ...box, height: half }, { ...box, top: half + PHOTO_GAP, height: half });
      } else {
        result.push(box);
      }
    }
    return result;
  };

  return { span, capacity: 1 + small + Math.ceil(small / 2), glow, boxes };
}
