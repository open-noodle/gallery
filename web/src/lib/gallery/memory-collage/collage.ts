// How a memory's photos share pages. The apps have the same rules and run the same cases: gallery-android/fixtures/memory_collage.

/** What the rules know of a photo. `at` is the wall clock where it was taken, in milliseconds. */
export type CollagePhoto = { width?: number | null; height?: number | null; isVideo: boolean; at: number };

/** `single` fills the page, a `collage` has a place for each photo, a `pile` lays photos of one moment on top of each other. */
export type CollagePage = { kind: 'single' | 'collage' | 'pile'; start: number; count: number };

/** Shares of the page. `turn` is in degrees. */
export type CollagePlace = { x: number; y: number; width: number; height: number; turn: number };

const PILE_GAP_MS = 20_000;
const MOST_IN_PILE = 4;
const WIDEST = 2.4;
const COLLAGE_SIZES = [3, 2, 1];

const ratioOf = ({ width, height }: CollagePhoto) => (width && height ? width / height : 0);

const canShare = (photo: CollagePhoto) => {
  const ratio = ratioOf(photo);
  return !photo.isVideo && ratio >= 1 / WIDEST && ratio <= WIDEST;
};

const isAlike = (a: CollagePhoto, b: CollagePhoto) =>
  Math.abs(b.at - a.at) <= PILE_GAP_MS && ratioOf(a) >= 1 === ratioOf(b) >= 1;

/** Every photo is on exactly one page, in its order. The first is alone: it is the one the card shows. */
export const collagePages = (photos: CollagePhoto[]): CollagePage[] => {
  const pages: CollagePage[] = [];
  const add = (kind: CollagePage['kind'], start: number, count: number) => {
    pages.push({ kind, start, count });
  };
  /** How many photos of one moment begin here. */
  const alike = (start: number) => {
    let count = 1;
    while (
      count < MOST_IN_PILE &&
      start + count < photos.length &&
      canShare(photos[start + count]) &&
      isAlike(photos[start + count - 1], photos[start + count])
    ) {
      count++;
    }
    return count;
  };

  let turn = 0;
  let index = 0;
  while (index < photos.length) {
    if (index === 0 || !canShare(photos[index])) {
      add('single', index++, 1);
      continue;
    }
    const pile = alike(index);
    if (pile > 1) {
      add('pile', index, pile);
      index += pile;
      continue;
    }
    const wanted = COLLAGE_SIZES[turn++ % COLLAGE_SIZES.length];
    let count = 1;
    while (
      count < wanted &&
      index + count < photos.length &&
      canShare(photos[index + count]) &&
      alike(index + count) === 1
    ) {
      count++;
    }
    add(count === 1 ? 'single' : 'collage', index, count);
    index += count;
  }
  return pages;
};

/** With the collage turned off: every photo on its own. */
export const singlePages = (photos: CollagePhoto[]): CollagePage[] =>
  photos.map((_, start) => ({ kind: 'single', start, count: 1 }));

export const pageOf = (pages: CollagePage[], photo: number) =>
  pages.findIndex(({ start, count }) => photo >= start && photo < start + count);

const BIG = 0.56;
const place = (x: number, y: number, width: number, height: number, turn = 0): CollagePlace => ({
  x,
  y,
  width,
  height,
  turn,
});

const LAYOUTS: Record<number, CollagePlace[][]> = {
  2: [
    [place(0, 0, 1, 0.5), place(0, 0.5, 1, 0.5)],
    [place(0, 0, 0.5, 1), place(0.5, 0, 0.5, 1)],
  ],
  3: [
    [place(0, 0, 1, BIG), place(0, BIG, 0.5, 1 - BIG), place(0.5, BIG, 0.5, 1 - BIG)],
    [place(0, 0, 0.5, 1 - BIG), place(0.5, 0, 0.5, 1 - BIG), place(0, 1 - BIG, 1, BIG)],
    [place(0, 0, BIG, 1), place(BIG, 0, 1 - BIG, 0.5), place(BIG, 0.5, 1 - BIG, 0.5)],
    [place(0, 0, 1, 1 / 3), place(0, 1 / 3, 1, 1 / 3), place(0, 2 / 3, 1, 1 / 3)],
    [place(0, 0, 1 / 3, 1), place(1 / 3, 0, 1 / 3, 1), place(2 / 3, 0, 1 / 3, 1)],
  ],
};

const PILE_TURNS = [-5, 4, -2, 6];
const PILE_SHARE = 0.72;
/** How far each photo of a pile lies below the one before, and to either side of the middle. */
const PILE_STEP = 0.07;
const PILE_SWAY = 0.03;

/** Where the photos of a page go on a page of this shape (width by height): the layout that cuts the least off the photo it cuts the most. */
export const collagePlaces = (kind: CollagePage['kind'], photos: CollagePhoto[], shape: number): CollagePlace[] => {
  const ratios = photos.map((photo) => ratioOf(photo) || shape);
  if (kind === 'pile') {
    return ratios.map((ratio, i) => {
      // as large as fits a box of this share of the page
      const width = Math.min(PILE_SHARE, (PILE_SHARE * ratio) / shape);
      const height = Math.min(PILE_SHARE, (PILE_SHARE * shape) / ratio);
      const x = i % 2 === 0 ? -PILE_SWAY : PILE_SWAY;
      const y = (i - (ratios.length - 1) / 2) * PILE_STEP;
      return place((1 - width) / 2 + x, (1 - height) / 2 + y, width, height, PILE_TURNS[i]);
    });
  }
  const kept = (places: CollagePlace[]) =>
    Math.min(
      ...places.map(({ width, height }, i) => {
        const cell = (width / height) * shape;
        return Math.min(cell / ratios[i], ratios[i] / cell);
      }),
    );
  let best = [place(0, 0, 1, 1)];
  let most = 0;
  for (const places of LAYOUTS[photos.length] ?? []) {
    // a little better is not better, so rounding does not decide
    if (kept(places) <= most + 0.001) {
      continue;
    }
    best = places;
    most = kept(places);
  }
  return best;
};

/** The share of a photo's time each takes: those that are joined by another on their page are quick. */
export const collageStay = (pages: CollagePage[], photo: number) => {
  const page = pages[pageOf(pages, photo)];
  return page && photo < page.start + page.count - 1 ? 0.5 : 1;
};
