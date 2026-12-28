// The geometry of a collage. A page is PAGE_WIDTH units wide whatever its size in pixels, so the preview and the saved
// photo are the same drawing at two scales (design: specs/2026-12-23-create-design.md).

export const PAGE_WIDTH = 1000;
export const MIN_PHOTOS = 2;
export const MAX_PHOTOS = 6;
export const MAX_ZOOM = 4;

export type Size = { width: number; height: number };
export type Box = Size & { x: number; y: number };
export type Frame = Box & {
  /** Degrees, clockwise. */
  turn?: number;
  isRound?: boolean;
  /** White paper around the photo, as on a print; `bottom` is the wider edge, and can reach under other frames. */
  paper?: { edge: number; bottom: number };
  /** Its corners stay square whatever the page's setting. */
  isSquare?: boolean;
};
/** The part of a photo a frame shows: the point it centers on, in parts of the photo, and how far it is zoomed in. */
export type View = { x: number; y: number; zoom: number };

export const SHAPES = [
  { id: 'portrait', label: '4:5', ratio: 4 / 5 },
  { id: 'square', label: '1:1', ratio: 1 },
  { id: 'story', label: '9:16', ratio: 9 / 16 },
  { id: 'landscape', label: '3:2', ratio: 3 / 2 },
] as const;

export const BACKGROUNDS = ['#ffffff', '#f3ead9', '#18191c', '#f6c9c4', '#bcd7e6', '#c9d8bd'] as const;

export type Page = {
  ratio: number;
  gap: number;
  hasTitle: boolean;
};
type Layout = { id: string; frames: (count: number, page: Page) => Frame[] };

/** Photos are seldom centered on what matters: heads are nearer the top. */
export const START_VIEW: View = { x: 0.5, y: 0.42, zoom: 1 };

const TITLE_HEIGHT = 110;

export const pageHeight = ({ ratio }: Pick<Page, 'ratio'>) => PAGE_WIDTH / ratio;

/** Where the title goes: a band at the bottom of the page. */
export const titleBox = (page: Page): Box => ({
  x: 40,
  y: pageHeight(page) - TITLE_HEIGHT,
  width: PAGE_WIDTH - 80,
  height: TITLE_HEIGHT - 20,
});

const roomForPhotos = (page: Page): Size => ({
  width: PAGE_WIDTH,
  height: pageHeight(page) - (page.hasTitle ? TITLE_HEIGHT : 0),
});

const HALF = 1 / 2;
const THIRD = 1 / 3;
type Part = [x: number, y: number, width: number, height: number];

/** By number of photos: how the page is cut, in parts of it. */
const GRIDS: Record<number, Part[][]> = {
  2: [
    [
      [0, 0, HALF, 1],
      [HALF, 0, HALF, 1],
    ],
    [
      [0, 0, 1, HALF],
      [0, HALF, 1, HALF],
    ],
    [
      [0, 0, 1, 0.66],
      [0, 0.66, 1, 0.34],
    ],
  ],
  3: [
    [
      [0, 0, 1, 0.6],
      [0, 0.6, HALF, 0.4],
      [HALF, 0.6, HALF, 0.4],
    ],
    [
      [0, 0, 0.62, 1],
      [0.62, 0, 0.38, HALF],
      [0.62, HALF, 0.38, HALF],
    ],
    [
      [0, 0, 1, THIRD],
      [0, THIRD, 1, THIRD],
      [0, 2 * THIRD, 1, THIRD],
    ],
  ],
  4: [
    [
      [0, 0, HALF, HALF],
      [HALF, 0, HALF, HALF],
      [0, HALF, HALF, HALF],
      [HALF, HALF, HALF, HALF],
    ],
    [
      [0, 0, 1, 0.56],
      [0, 0.56, THIRD, 0.44],
      [THIRD, 0.56, THIRD, 0.44],
      [2 * THIRD, 0.56, THIRD, 0.44],
    ],
    [
      [0, 0, 0.6, 0.6],
      [0.6, 0, 0.4, 0.4],
      [0.6, 0.4, 0.4, 0.6],
      [0, 0.6, 0.6, 0.4],
    ],
  ],
  5: [
    [
      [0, 0, HALF, 0.55],
      [HALF, 0, HALF, 0.55],
      [0, 0.55, THIRD, 0.45],
      [THIRD, 0.55, THIRD, 0.45],
      [2 * THIRD, 0.55, THIRD, 0.45],
    ],
    [
      [0, 0, 0.64, HALF],
      [0, HALF, 0.64, HALF],
      [0.64, 0, 0.36, THIRD],
      [0.64, THIRD, 0.36, THIRD],
      [0.64, 2 * THIRD, 0.36, THIRD],
    ],
    [
      [0, 0, 1, 0.4],
      [0, 0.4, HALF, 0.3],
      [HALF, 0.4, HALF, 0.3],
      [0, 0.7, HALF, 0.3],
      [HALF, 0.7, HALF, 0.3],
    ],
  ],
  6: [
    [
      [0, 0, HALF, THIRD],
      [HALF, 0, HALF, THIRD],
      [0, THIRD, HALF, THIRD],
      [HALF, THIRD, HALF, THIRD],
      [0, 2 * THIRD, HALF, THIRD],
      [HALF, 2 * THIRD, HALF, THIRD],
    ],
    [
      [0, 0, 2 * THIRD, 2 * THIRD],
      [2 * THIRD, 0, THIRD, THIRD],
      [2 * THIRD, THIRD, THIRD, THIRD],
      [0, 2 * THIRD, THIRD, THIRD],
      [THIRD, 2 * THIRD, THIRD, THIRD],
      [2 * THIRD, 2 * THIRD, THIRD, THIRD],
    ],
    [
      [0, 0, THIRD, 0.42],
      [THIRD, 0, THIRD, 0.58],
      [2 * THIRD, 0, THIRD, 0.42],
      [0, 0.42, THIRD, 0.58],
      [THIRD, 0.58, THIRD, 0.42],
      [2 * THIRD, 0.42, THIRD, 0.58],
    ],
  ],
};

/** The gap is the same between photos and around the page. */
const grid =
  (index: number) =>
  (count: number, page: Page): Frame[] => {
    const { gap } = page;
    const room = roomForPhotos(page);
    return GRIDS[count][index].map(([x, y, width, height]) => ({
      x: gap / 2 + x * (room.width - gap) + gap / 2,
      y: gap / 2 + y * (room.height - gap) + gap / 2,
      width: width * (room.width - gap) - gap,
      height: height * (room.height - gap) - gap,
    }));
  };

/** Rows and columns that leave the largest cells for things about as wide as they are high, kept close together. */
const cells = (count: number, room: Size) => {
  let best = { columns: 1, side: 0 };
  for (let columns = 1; columns <= count; columns++) {
    const side = Math.min(room.width / columns, room.height / Math.ceil(count / columns));
    // Nearly as large in fewer rows fills a wide page better.
    if (side * 1.12 > best.side) {
      best = { columns, side };
    }
  }
  const rows = Math.ceil(count / best.columns);
  const cell = {
    width: Math.min(room.width / best.columns, best.side * 1.25),
    height: Math.min(room.height / rows, best.side * 1.25),
  };
  const top = (room.height - rows * cell.height) / 2;
  return Array.from({ length: count }, (_, index) => {
    const row = Math.floor(index / best.columns);
    // A last row that is not full is centered.
    const inRow = row === rows - 1 ? count - row * best.columns : best.columns;
    const start = (room.width - inRow * cell.width) / 2;
    return { ...cell, x: start + (index - row * best.columns) * cell.width, y: top + row * cell.height };
  });
};

const inMiddleOf = (cell: Box, size: Size) => ({
  ...size,
  x: cell.x + (cell.width - size.width) / 2,
  y: cell.y + (cell.height - size.height) / 2,
});

const TURNS = [-5, 4, 3, -4, -3, 5];
/** What a print turned by the largest of them takes up, in widths of the print. */
const TURNED = { width: 1.12, height: 1.23 };

const prints = (count: number, page: Page): Frame[] =>
  cells(count, roomForPhotos(page)).map((cell, index) => {
    const width = Math.min(cell.width / TURNED.width, cell.height / TURNED.height) - page.gap;
    const edge = width * 0.05;
    const paper = { edge, bottom: width * 0.17 };
    const outer = inMiddleOf(cell, { width, height: width + paper.bottom - edge });
    return {
      x: outer.x + edge,
      y: outer.y + edge,
      width: width - 2 * edge,
      height: outer.height - edge - paper.bottom,
      turn: TURNS[index],
      paper,
      isSquare: true,
    };
  });

const portholes = (count: number, page: Page): Frame[] =>
  cells(count, roomForPhotos(page)).map((cell) => {
    const side = Math.min(cell.width, cell.height) * 0.96 - page.gap;
    return { ...inMiddleOf(cell, { width: side, height: side }), isRound: true };
  });

/** One strip of a photo booth, or two side by side when there are many photos or the page is wide. */
const booth = (count: number, page: Page): Frame[] => {
  const room = roomForPhotos(page);
  const strips = count > 3 || page.ratio > 1 ? 2 : 1;
  const perStrip = Math.ceil(count / strips);
  const margin = 60;
  const between = 12 + page.gap * 0.6;
  const height = (room.height - 2 * margin - (perStrip - 1) * between) / perStrip;
  const width = Math.min(height * 1.3, (room.width - 2 * margin) / strips - 2 * between - 40);
  return Array.from({ length: count }, (_, index) => {
    const strip = Math.floor(index / perStrip);
    const inStrip = strip === strips - 1 ? count - strip * perStrip : perStrip;
    const top = (room.height - inStrip * height - (inStrip - 1) * between) / 2;
    const center = room.width / 2 + (strip - (strips - 1) / 2) * (width + 2 * between + 40);
    const place = index - strip * perStrip;
    return {
      x: center - width / 2,
      y: top + place * (height + between),
      width,
      height,
      isSquare: true,
      // The first photo of a strip brings the paper for all of it.
      ...(place === 0 && { paper: { edge: between, bottom: (inStrip - 1) * (height + between) + between } }),
    };
  });
};

export const LAYOUTS: Layout[] = [
  { id: 'grid-1', frames: grid(0) },
  { id: 'grid-2', frames: grid(1) },
  { id: 'grid-3', frames: grid(2) },
  { id: 'prints', frames: prints },
  { id: 'booth', frames: booth },
  { id: 'portholes', frames: portholes },
];

export const getFrames = (layoutId: string, count: number, page: Page) =>
  (LAYOUTS.find(({ id }) => id === layoutId) ?? LAYOUTS[0]).frames(count, page);

const clamp = (value: number, min: number, max: number) => Math.min(max, Math.max(min, value));

/** The part of a photo that fills a frame, in the photo's own pixels: never past its edges. */
export const cropFor = (photo: Size, frame: Size, view: View): Box => {
  const scale = Math.max(frame.width / photo.width, frame.height / photo.height) * clamp(view.zoom, 1, MAX_ZOOM);
  const width = Math.min(photo.width, frame.width / scale);
  const height = Math.min(photo.height, frame.height / scale);
  return {
    x: clamp(view.x * photo.width - width / 2, 0, photo.width - width),
    y: clamp(view.y * photo.height - height / 2, 0, photo.height - height),
    width,
    height,
  };
};

/** The view after its photo is dragged by some units of the page, held where the photo's edge meets the frame's. */
export const dragView = (photo: Size, frame: Frame, view: View, by: { x: number; y: number }): View => {
  const crop = cropFor(photo, frame, view);
  const angle = (-(frame.turn ?? 0) * Math.PI) / 180;
  const alongX = by.x * Math.cos(angle) - by.y * Math.sin(angle);
  const alongY = by.x * Math.sin(angle) + by.y * Math.cos(angle);
  const x = crop.x + crop.width / 2 - (alongX / frame.width) * crop.width;
  const y = crop.y + crop.height / 2 - (alongY / frame.height) * crop.height;
  return {
    zoom: view.zoom,
    x: clamp(x, crop.width / 2, photo.width - crop.width / 2) / photo.width,
    y: clamp(y, crop.height / 2, photo.height - crop.height / 2) / photo.height,
  };
};

/** How much of a photo a frame cuts away: 0 when the shapes match, and the same for too wide as for too high. */
const cutAway = (photo: Size, frame: Size) =>
  Math.abs(Math.log(photo.width / photo.height / (frame.width / frame.height)));

/** Which photo goes in which frame so that least is cut away: up to 6 photos, so every order is tried. */
export const arrange = (photos: Size[], frames: Frame[]): { order: number[]; cost: number } => {
  let best = { order: photos.map((_, index) => index), cost: Infinity };
  const place = (order: number[], cost: number) => {
    if (cost >= best.cost - 1e-9) {
      return;
    }
    if (order.length === frames.length) {
      best = { order, cost };
      return;
    }
    for (const [index, photo] of photos.entries()) {
      if (!order.includes(index)) {
        place([...order, index], cost + cutAway(photo, frames[order.length]));
      }
    }
  };
  place([], 0);
  return best;
};

/** The grid that suits these photos best, with the photos in the order that suits it. */
export const suggestLayout = (photos: Size[], page: Page) => {
  let best = { layoutId: LAYOUTS[0].id, order: photos.map((_, index) => index), cost: Infinity };
  for (const { id, frames } of LAYOUTS.slice(0, 3)) {
    const found = arrange(photos, frames(photos.length, page));
    if (found.cost < best.cost - 1e-9) {
      best = { layoutId: id, ...found };
    }
  }
  return best;
};
