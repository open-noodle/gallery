type Layout = {
  getTop(index: number): number;
  getLeft(index: number): number;
  getWidth(index: number): number;
  getHeight(index: number): number;
};
type Point = { x: number; y: number };

/** How far the photo at `point`, or else the one nearest to it, moves down when `before` becomes `after`. */
export const keptPhotoShift = (before: Layout, after: Layout, count: number, point: Point) => {
  const middleOf = (layout: Layout, index: number) => layout.getTop(index) + layout.getHeight(index) / 2;
  let kept: number | undefined;
  let least = Infinity;
  for (let index = 0; index < count; index++) {
    const across = Math.abs(before.getLeft(index) + before.getWidth(index) / 2 - point.x);
    const down = Math.abs(middleOf(before, index) - point.y);
    // From the edge of the photo: 0 is in it.
    const distance = Math.hypot(
      Math.max(0, across - before.getWidth(index) / 2),
      Math.max(0, down - before.getHeight(index) / 2),
    );
    if (distance >= least) {
      continue;
    }
    least = distance;
    kept = index;
  }
  return kept === undefined ? 0 : middleOf(after, kept) - middleOf(before, kept);
};
