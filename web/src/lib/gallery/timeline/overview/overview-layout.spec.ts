import {
  CARD_GAP,
  EDGE,
  HEADING_HEIGHT,
  PHOTO_GAP,
  compactBoxes,
  compactCount,
  layoutOverview,
  monthRow,
  mostColumns,
  resolveColumns,
} from './overview-layout';

const months = (...dates: string[]) =>
  dates.map((date, index) => {
    const [year, month] = date.split('-').map(Number);
    return { date: { year, month }, count: index + 1 };
  });

describe('resolveColumns', () => {
  it.each([
    [390, 1],
    [800, 2],
    [1200, 3],
    [2600, 3],
  ])('shows up to three years beside each other in %i px unless told otherwise', (width, columns) => {
    expect(resolveColumns('year', width)).toBe(columns);
    expect(resolveColumns('month', width)).toBe(1);
  });

  it('keeps a choice within what fits', () => {
    expect(resolveColumns('month', 1200, 4)).toBe(4);
    expect(resolveColumns('month', 390, 12)).toBe(mostColumns(390));
    expect(mostColumns(390)).toBe(2);
  });
});

describe('layoutOverview', () => {
  it('gives every year a heading above its months, and counts them', () => {
    const { headings, places, height, rows } = layoutOverview(
      'month',
      months('2024-03', '2024-01', '2023-12'),
      1016,
      1,
    );
    expect(rows).toBe(true);
    expect(headings.map(({ year, count }) => [year, count])).toEqual([
      [2024, 3],
      [2023, 3],
    ]);
    expect(places[0]).toEqual({ left: EDGE, top: HEADING_HEIGHT, width: 1000, height: 208 });
    expect(places[1].top).toBe(places[0].top + 208 + CARD_GAP);
    // As tall as its months, so that it stays pinned until the next one.
    expect(headings[0].top + headings[0].height).toBe(headings[1].top);
    expect(places[2].top).toBe(headings[1].top + HEADING_HEIGHT);
    expect(height).toBe(headings[1].top + headings[1].height);
  });

  it('starts a year on a new row', () => {
    const { places, rows } = layoutOverview('month', months('2024-03', '2023-12', '2023-11'), 1016, 2);
    expect(rows).toBe(false);
    expect(places.map(({ left }) => left)).toEqual([EDGE, EDGE, EDGE + 494 + CARD_GAP]);
    expect(places[1].top).toBeGreaterThan(places[0].top);
    expect(places[2].top).toBe(places[1].top);
  });

  it('has no headings among years, and no rows on a phone', () => {
    const years = [{ date: { year: 2024 }, count: 1 }];
    expect(layoutOverview('year', years, 390, 1)).toMatchObject({ headings: [], rows: false });
    expect(layoutOverview('month', months('2024-01'), 390, 1).rows).toBe(false);
    expect(layoutOverview('month', [], 390, 1).height).toBe(0);
  });
});

describe('monthRow', () => {
  const width = 1200;
  const row = (photos: number) => {
    const { boxes, capacity, glow } = monthRow(photos, width, 208);
    return { glow, boxes: boxes(Math.min(photos, capacity)) };
  };

  it.each([1, 2, 3, 4, 7, 12, 40])('places %i photos without overlap, in one line of columns', (photos) => {
    const { boxes, glow } = row(photos);
    expect(boxes.length).toBeGreaterThan(0);
    for (const [index, box] of boxes.entries()) {
      expect(box.width).toBeGreaterThan(80);
      expect(box.top + box.height).toBeLessThanOrEqual(208);
      const next = boxes[index + 1];
      if (!next) {
        continue;
      }
      const stacked = next.left === box.left;
      expect(stacked ? next.top - box.top - box.height : next.left - box.left - box.width).toBeCloseTo(PHOTO_GAP);
    }
    const last = boxes.at(-1)!;
    if (glow) {
      expect(last.left + last.width).toBeLessThan(width);
    } else {
      expect(last.left + last.width).toBeCloseTo(width);
    }
  });

  it('puts the edges of every month on the same columns', () => {
    const units = 2 * Math.round(width / 320);
    const pitch = (width + CARD_GAP) / units;
    for (const photos of [1, 2, 3, 5, 9, 30]) {
      for (const { left } of row(photos).boxes) {
        const unit = (left - PHOTO_GAP / 2 + CARD_GAP / 2) / pitch;
        expect(left === 0 || Math.abs(unit - Math.round(unit)) < 1e-6).toBe(true);
      }
    }
  });

  it('glows only while the photos do not reach the end', () => {
    expect([1, 2, 3, 30].map((photos) => row(photos).glow)).toEqual([true, true, false, false]);
  });
});

describe('compact cards', () => {
  it('shows more photos the more there are, and one where it is small', () => {
    expect([1, 2, 8, 24].map((count) => compactCount(count, 380))).toEqual([1, 2, 3, 4]);
    expect(compactCount(500, 180)).toBe(1);
  });

  it.each([1, 2, 3, 4])('fills the card with %i photos', (photos) => {
    const boxes = compactBoxes(photos, 380, 208);
    expect(boxes).toHaveLength(photos);
    expect(Math.max(...boxes.map(({ left, width }) => left + width))).toBeCloseTo(380);
    expect(Math.max(...boxes.map(({ top, height }) => top + height))).toBeCloseTo(208);
  });
});
