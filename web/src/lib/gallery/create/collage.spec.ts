import {
  LAYOUTS,
  MAX_PHOTOS,
  MIN_PHOTOS,
  PAGE_WIDTH,
  SHAPES,
  START_VIEW,
  arrange,
  cropFor,
  dragView,
  getFrames,
  getLines,
  pageHeight,
  suggestLayout,
  titleBox,
  type Frame,
  type Page,
} from '#lib/gallery/create/collage.ts';

/** The corners of a frame with its paper, turned. */
const corners = ({ x, y, width, height, turn = 0, paper = { edge: 0, bottom: 0 } }: Frame) => {
  const angle = (turn * Math.PI) / 180;
  const [centerX, centerY] = [x + width / 2, y + height / 2];
  const sides = [-width / 2 - paper.edge, width / 2 + paper.edge];
  const ends = [-height / 2 - paper.edge, height / 2 + paper.bottom];
  return sides.flatMap((dx) =>
    ends.map((dy) => ({
      x: centerX + dx * Math.cos(angle) - dy * Math.sin(angle),
      y: centerY + dx * Math.sin(angle) + dy * Math.cos(angle),
    })),
  );
};

const middleOf = ({ x, y, width, height }: Frame) => ({ x: x + width / 2, y: y + height / 2 });

/** Points of a grid over a frame that are in what it shows. */
const pointsIn = (frame: Frame) =>
  Array.from({ length: 21 * 21 }, (_, index) => ({
    x: frame.x + (((index % 21) + 0.01) / 20.02) * frame.width,
    y: frame.y + ((Math.floor(index / 21) + 0.01) / 20.02) * frame.height,
  })).filter((point) => shows(frame, point));

const shows = (frame: Frame, { x, y }: { x: number; y: number }) => {
  if (frame.outline) {
    // Clockwise, so what is inside is to the right of every side.
    const sides = frame.outline.map((from, index, all) => {
      const to = all[(index + 1) % all.length];
      return (to.x - from.x) * (y - from.y) - (to.y - from.y) * (x - from.x);
    });
    return sides.every((side) => side > 0) || sides.every((side) => side < 0);
  }
  return x > frame.x && x < frame.x + frame.width && y > frame.y && y < frame.y + frame.height;
};

const overlap = (a: Frame, b: Frame) => {
  if (a.isRound && b.isRound) {
    const [from, to] = [middleOf(a), middleOf(b)];
    return Math.hypot(from.x - to.x, from.y - to.y) < (a.width + b.width) / 2 - 0.01;
  }
  if (a.outline && b.outline) {
    return pointsIn(a).some((point) => shows(b, point));
  }
  return (
    Math.min(a.x + a.width, b.x + b.width) - Math.max(a.x, b.x) > 0.01 &&
    Math.min(a.y + a.height, b.y + b.height) - Math.max(a.y, b.y) > 0.01
  );
};

const counts = Array.from({ length: MAX_PHOTOS - MIN_PHOTOS + 1 }, (_, index) => MIN_PHOTOS + index);
const cases = LAYOUTS.flatMap(({ id }) => SHAPES.map((shape) => ({ id, shape: shape.id, ratio: shape.ratio })));

describe('collage layouts', () => {
  it.each(cases)('$id on a $shape page keeps every photo on the page and apart', ({ id, ratio }) => {
    for (const count of counts) {
      for (const gap of [0, 12, 40]) {
        for (const title of [
          { hasTitle: false },
          { hasTitle: true },
          { hasTitle: true, titlePlace: 'above', titleSize: 180 },
          { hasTitle: true, titlePlace: 'free', titleSize: 180 },
        ] as const) {
          const page: Page = { ratio, gap, ...title };
          const frames = getFrames(id, count, page);
          const box = titleBox(page);
          const top = page.titlePlace === 'above' ? box.y + box.height : 0;
          const bottom = page.hasTitle && !page.titlePlace ? box.y : pageHeight(page);

          expect(frames).toHaveLength(count);
          for (const [index, frame] of frames.entries()) {
            expect(Math.min(frame.width, frame.height)).toBeGreaterThan(75);
            for (const corner of corners(frame)) {
              expect(corner.x).toBeGreaterThanOrEqual(-0.01);
              expect(corner.x).toBeLessThanOrEqual(PAGE_WIDTH + 0.01);
              expect(corner.y).toBeGreaterThanOrEqual(top - 0.01);
              expect(corner.y).toBeLessThanOrEqual(bottom + 0.01);
            }
            expect(frames.slice(index + 1).some((other) => !other.rim && overlap(frame, other))).toBe(false);
          }
        }
      }
    }
  });

  it('leaves the same gap between photos as around the page', () => {
    const [left, right] = getFrames('grid-1', 2, { ratio: 1, gap: 20, hasTitle: false });

    expect(left).toEqual({ x: 20, y: 20, width: 470, height: 960 });
    expect(right.x - left.x - left.width).toBeCloseTo(20);
    expect(PAGE_WIDTH - right.x - right.width).toBeCloseTo(20);
  });
});

describe('getLines', () => {
  const page = { ratio: 1, gap: 20, hasTitle: false };
  const grids = LAYOUTS.slice(0, 3).flatMap(({ id }) => counts.map((count) => ({ id, count })));

  it.each(grids)('moves every line of $id with $count photos without photos overlapping or vanishing', (grid) => {
    for (const { id, min, max, start } of getLines(grid.id, grid.count, page)) {
      expect(start).toBeGreaterThanOrEqual(min);
      expect(start).toBeLessThanOrEqual(max);
      for (const at of [min, max]) {
        const frames = getFrames(grid.id, grid.count, { ...page, cuts: { [id]: at } });
        for (const [index, frame] of frames.entries()) {
          expect(Math.min(frame.width, frame.height)).toBeGreaterThan(100);
          expect(frames.slice(index + 1).some((other) => overlap(frame, other))).toBe(false);
        }
      }
    }
  });

  it('is in the middle of the gap, and only where there are photos on both sides', () => {
    // Three columns: the outer two are cut at one height, the middle one at another.
    const lines = getLines('grid-3', 6, page);
    const frames = getFrames('grid-3', 6, page);

    const upper = lines.filter(({ id }) => id === 'y42');
    expect(upper).toHaveLength(2);
    expect(upper[0].box.y).toBeCloseTo(frames[0].y + frames[0].height + 10);
    expect(upper[0].box.width).toBeCloseTo(frames[0].width + 20);
    expect(upper[1].box.x).toBeCloseTo(frames[2].x - 10);
  });

  it('follows a line that was moved, and a title above the photos', () => {
    const cuts = { x50: 0.7 };
    const [line] = getLines('grid-1', 2, { ...page, hasTitle: true, titlePlace: 'above', cuts });

    expect(line).toMatchObject({ id: 'x50', at: 0.7, start: 0.5 });
    expect(line.box.x).toBeCloseTo(10 + 0.7 * 980);
    expect(line.box.y).toBeCloseTo(110 + 10);
  });

  it('has none in the other layouts', () => {
    expect(getLines('prints', 4, page)).toEqual([]);
  });
});

describe('cropFor', () => {
  it('fills the frame without stretching the photo', () => {
    const crop = cropFor({ width: 4000, height: 3000 }, { width: 100, height: 100 }, START_VIEW);

    expect(crop).toEqual({ x: 500, y: 0, width: 3000, height: 3000 });
  });

  it('never goes past an edge', () => {
    const crop = cropFor({ width: 4000, height: 3000 }, { width: 100, height: 100 }, { x: 1, y: 0, zoom: 2 });

    expect(crop).toEqual({ x: 2500, y: 0, width: 1500, height: 1500 });
  });
});

describe('dragView', () => {
  const photo = { width: 2000, height: 1000 };
  const frame = { x: 0, y: 0, width: 100, height: 100 };

  it('moves the photo with the pointer and stops at its edge', () => {
    expect(dragView(photo, frame, { x: 0.5, y: 0.5, zoom: 1 }, { x: 10, y: 0 }).x).toBeCloseTo(0.45);
    expect(dragView(photo, frame, { x: 0.5, y: 0.5, zoom: 1 }, { x: 900, y: 0 }).x).toBeCloseTo(0.25);
  });

  it('starts from what is seen, not from a point past the edge', () => {
    // Centered on the very edge, the crop still ends at the photo's side: the first pixel of a drag has to show.
    expect(dragView(photo, frame, { x: 0, y: 0.5, zoom: 1 }, { x: -10, y: 0 }).x).toBeCloseTo(0.3);
  });

  it('follows the pointer in a turned frame', () => {
    const view = dragView(photo, { ...frame, turn: 90 }, { x: 0.5, y: 0.5, zoom: 1 }, { x: 0, y: 10 });

    expect(view.x).toBeCloseTo(0.45);
    expect(view.y).toBeCloseTo(0.5);
  });
});

describe('choosing a layout', () => {
  const wide = { width: 4000, height: 3000 };
  const high = { width: 3000, height: 4000 };
  const page = { ratio: 4 / 5, gap: 12, hasTitle: false };

  it('puts the wide photo in the wide frame', () => {
    const { order } = arrange([high, high, wide], getFrames('grid-1', 3, page));

    expect(order[0]).toBe(2);
  });

  it('keeps the given order when all photos have the same shape', () => {
    expect(arrange([wide, wide, wide, wide], getFrames('grid-1', 4, page)).order).toEqual([0, 1, 2, 3]);
  });

  it('stands high photos side by side and stacks wide ones', () => {
    expect(suggestLayout([high, high], page).layoutId).toBe('grid-1');
    expect(suggestLayout([wide, wide], page).layoutId).toBe('grid-2');
  });
});
