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
  pageHeight,
  suggestLayout,
  titleBox,
  type Frame,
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

const overlap = (a: Frame, b: Frame) =>
  Math.min(a.x + a.width, b.x + b.width) - Math.max(a.x, b.x) > 0.01 &&
  Math.min(a.y + a.height, b.y + b.height) - Math.max(a.y, b.y) > 0.01;

const counts = Array.from({ length: MAX_PHOTOS - MIN_PHOTOS + 1 }, (_, index) => MIN_PHOTOS + index);
const cases = LAYOUTS.flatMap(({ id }) => SHAPES.map((shape) => ({ id, shape: shape.id, ratio: shape.ratio })));

describe('collage layouts', () => {
  it.each(cases)('$id on a $shape page keeps every photo on the page and apart', ({ id, ratio }) => {
    for (const count of counts) {
      for (const gap of [0, 12, 40]) {
        for (const hasTitle of [false, true]) {
          const page = { ratio, gap, hasTitle };
          const frames = getFrames(id, count, page);
          const bottom = hasTitle ? titleBox(page).y : pageHeight(page);

          expect(frames).toHaveLength(count);
          for (const [index, frame] of frames.entries()) {
            expect(Math.min(frame.width, frame.height)).toBeGreaterThan(90);
            for (const corner of corners(frame)) {
              expect(corner.x).toBeGreaterThanOrEqual(-0.01);
              expect(corner.x).toBeLessThanOrEqual(PAGE_WIDTH + 0.01);
              expect(corner.y).toBeGreaterThanOrEqual(-0.01);
              expect(corner.y).toBeLessThanOrEqual(bottom + 0.01);
            }
            expect(frames.slice(index + 1).some((other) => overlap(frame, other))).toBe(false);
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
