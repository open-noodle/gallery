// Which photos of a memory share a slide. The apps have the same rules and run the same cases: gallery-android/fixtures/memory_collage.

/** What the rules know of a photo. `at` is the wall clock where it was taken, in milliseconds. */
export type CollagePhoto = { width?: number | null; height?: number | null; isVideo: boolean; at: number };

/** One slide: a photo, or two or three that are seen together. */
export type CollagePage = { start: number; count: number };

/** Shares of the slide. */
export type CollagePlace = { x: number; y: number; width: number; height: number };

/** A photo by its number, or parts beside or below each other. */
type Layout = number | { across: boolean; parts: Layout[] };

/** How much of every photo a collage shows at least. */
const LEAST_KEPT = 0.8;
/** So many photos come one at a time before the next collage, the one of the card among them. */
const ALONE_BETWEEN = 3;
/** Photos taken this close to each other look alike, and are not put beside each other. */
const MOMENT_MS = 20_000;
/** Wider or taller than this, a photo has a slide of its own. */
const WIDEST = 2.4;

const across = (...parts: Layout[]): Layout => ({ across: true, parts });
const down = (...parts: Layout[]): Layout => ({ across: false, parts });
const LAYOUTS: Record<number, Layout[]> = {
  2: [down(0, 1), across(0, 1)],
  3: [
    down(0, across(1, 2)),
    down(across(0, 1), 2),
    across(0, down(1, 2)),
    across(down(0, 1), 2),
    down(0, 1, 2),
    across(0, 1, 2),
  ],
};

const ratioOf = ({ width, height }: CollagePhoto) => (width && height ? width / height : 0);

/** The shape (width by height) in which a layout shows all of its photos. */
const shapeOf = (layout: Layout, ratios: number[]): number => {
  if (typeof layout === 'number') {
    return ratios[layout];
  }
  let sum = 0;
  for (const part of layout.parts) {
    const shape = shapeOf(part, ratios);
    sum += layout.across ? shape : 1 / shape;
  }
  return layout.across ? sum : 1 / sum;
};

/** The layout that cuts the least, and none if that is too much. Stretched to the slide, it cuts the same share off every photo. */
const layoutOf = (photos: CollagePhoto[], shape: number) => {
  const ratios = photos.map((photo) => ratioOf(photo));
  let best: Layout | undefined;
  let most = LEAST_KEPT;
  for (const layout of LAYOUTS[photos.length] ?? []) {
    const own = shapeOf(layout, ratios);
    const kept = Math.min(own / shape, shape / own);
    // a little better is not better, so rounding does not decide
    if (!(kept > most + 0.001)) {
      continue;
    }

    best = layout;
    most = kept;
  }
  return best;
};

const canShare = (photos: CollagePhoto[]) =>
  photos.every((photo, i) => {
    const ratio = ratioOf(photo);
    return (
      !photo.isVideo &&
      ratio >= 1 / WIDEST &&
      ratio <= WIDEST &&
      (i === 0 || Math.abs(photo.at - photos[i - 1].at) > MOMENT_MS)
    );
  });

/** The slides of a memory in a player of this shape (width by height). Every photo is on exactly one, in its order. */
export const collagePages = (photos: CollagePhoto[], shape: number): CollagePage[] => {
  const pages: CollagePage[] = [];
  let alone = 0;
  let start = 0;
  while (start < photos.length) {
    let count = 1;
    if (alone >= ALONE_BETWEEN && shape > 0) {
      count =
        [3, 2].find((wanted) => {
          const some = photos.slice(start, start + wanted);
          return some.length === wanted && canShare(some) && layoutOf(some, shape) !== undefined;
        }) ?? 1;
    }
    pages.push({ start, count });
    alone = count === 1 ? alone + 1 : 0;
    start += count;
  }
  return pages;
};

/** Where the photos of a collage go. */
export const collagePlaces = (photos: CollagePhoto[], shape: number): CollagePlace[] => {
  const ratios = photos.map((photo) => ratioOf(photo));
  const places: CollagePlace[] = [];
  const put = (layout: Layout, { x, y, width, height }: CollagePlace) => {
    if (typeof layout === 'number') {
      places[layout] = { x, y, width, height };
      return;
    }
    const own = shapeOf(layout, ratios);
    for (const part of layout.parts) {
      const share = layout.across ? shapeOf(part, ratios) / own : own / shapeOf(part, ratios);
      if (layout.across) {
        put(part, { x, y, width: width * share, height });
        x += width * share;
      } else {
        put(part, { x, y, width, height: height * share });
        y += height * share;
      }
    }
  };
  put(layoutOf(photos, shape) ?? 0, { x: 0, y: 0, width: 1, height: 1 });
  return places;
};
