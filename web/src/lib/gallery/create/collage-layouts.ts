// Layouts beyond the grids. Each fills a room of the page's units and keeps half a gap inside its edges and around
// every photo, so the space between two photos is the space around the page.
import type { Box, Frame, Point, Size } from '#lib/gallery/create/collage.ts';

/** The room without the half gap around it. */
const inner = (room: Size, gap: number): Box => ({
  x: gap / 2,
  y: gap / 2,
  width: room.width - gap,
  height: room.height - gap,
});

const inset = ({ x, y, width, height }: Box, gap: number): Frame => ({
  x: x + gap / 2,
  y: y + gap / 2,
  width: width - gap,
  height: height - gap,
});

const boundsOf = (points: Point[]): Box => {
  const [left, top] = [Math.min(...points.map(({ x }) => x)), Math.min(...points.map(({ y }) => y))];
  return {
    x: left,
    y: top,
    width: Math.max(...points.map(({ x }) => x)) - left,
    height: Math.max(...points.map(({ y }) => y)) - top,
  };
};

const SLOPE = 0.16;

/** Photos beside each other on a wide page and under each other on a high one, cut apart by leaning lines. */
export const slanted = (count: number, room: Size, gap: number): Frame[] => {
  const box = inner(room, gap);
  const isHigh = box.height > box.width;
  const [length, across] = isHigh ? [box.height, box.width] : [box.width, box.height];
  const second = Math.ceil(count / 2);
  const bands = count < 4 ? [count] : [count - second, second];
  const depth = across / bands.length;
  return bands.flatMap((inBand, band) => {
    const step = length / inBand;
    // The next band leans the other way.
    const lean = Math.min((SLOPE * depth) / 2, step * 0.2) * (band % 2 ? -1 : 1);
    const beside = (gap / 2) * Math.hypot(1, (2 * lean) / depth);
    const [near, far] = [band * depth + gap / 2, (band + 1) * depth - gap / 2];
    // Where a line that crosses the middle of the band at `middle` is, that far across.
    const at = (middle: number, across: number) => middle + lean * (1 - (2 * (across - band * depth)) / depth);
    return Array.from({ length: inBand }, (_, index) => {
      const start = (across: number) => (index === 0 ? gap / 2 : at(index * step, across) + beside);
      const end = (across: number) =>
        index === inBand - 1 ? length - gap / 2 : at((index + 1) * step, across) - beside;
      const outline = [
        [start(near), near],
        [end(near), near],
        [end(far), far],
        [start(far), far],
      ].map(([along, across]) =>
        isHigh ? { x: box.x + across, y: box.y + along } : { x: box.x + along, y: box.y + across },
      );
      return { ...boundsOf(outline), outline, isSquare: true };
    });
  });
};

/** A round photo over the others: in their middle, or in a corner when there is only one other. */
export const centerpiece = (others: Frame[], room: Size, gap: number): Frame[] => {
  const side = Math.min(room.width, room.height) * 0.46;
  const place = others.length > 1 ? { x: 0.5, y: 0.5 } : { x: 0.9, y: 0.92 };
  return [
    ...others,
    {
      x: (room.width - side) * place.x,
      y: (room.height - side) * place.y,
      width: side,
      height: side,
      isRound: true,
      rim: Math.max(10, gap),
    },
  ];
};

/** Columns that start at different heights. */
export const steps = (count: number, room: Size, gap: number): Frame[] => {
  const box = inner(room, gap);
  const columns = box.width > box.height ? Math.min(count, 3) : count < 5 ? 2 : 3;
  const drop = box.height * 0.1;
  const width = box.width / columns;
  return Array.from({ length: columns }, (_, column) => {
    const inColumn = Math.ceil((count - column) / columns);
    const height = (box.height - drop) / inColumn;
    return Array.from({ length: inColumn }, (_, row) =>
      inset({ x: box.x + column * width, y: box.y + (column % 2 ? drop : 0) + row * height, width, height }, gap),
    );
  }).flat();
};

/** One large photo, with the others in a strip under it, or beside it on a wide page where they fit. */
export const bigAndStrip = (count: number, room: Size, gap: number): Frame[] => {
  const box = inner(room, gap);
  const isWide = box.width > box.height && count < 5;
  const big = isWide ? 0.7 : 0.74;
  const small = 1 / (count - 1);
  const parts = [
    { x: 0, y: 0, width: 1, height: big },
    ...Array.from({ length: count - 1 }, (_, index) => ({ x: index * small, y: big, width: small, height: 1 - big })),
  ];
  return parts.map((part) => {
    const { x, y, width, height } = isWide ? { x: part.y, y: part.x, width: part.height, height: part.width } : part;
    return inset(
      {
        x: box.x + x * box.width,
        y: box.y + y * box.height,
        width: width * box.width,
        height: height * box.height,
      },
      gap,
    );
  });
};

/** By number of photos: middle and radius of each circle, on a page 1 wide and 1.16 high. */
const CIRCLES: Record<number, [x: number, y: number, radius: number][]> = {
  2: [
    [0.33, 0.36, 0.31],
    [0.71, 0.86, 0.27],
  ],
  3: [
    [0.31, 0.32, 0.29],
    [0.76, 0.64, 0.22],
    [0.31, 0.88, 0.25],
  ],
  4: [
    [0.29, 0.31, 0.27],
    [0.77, 0.27, 0.2],
    [0.23, 0.82, 0.2],
    [0.71, 0.81, 0.27],
  ],
  5: [
    [0.27, 0.28, 0.25],
    [0.76, 0.24, 0.21],
    [0.62, 0.62, 0.17],
    [0.23, 0.79, 0.21],
    [0.73, 0.97, 0.17],
  ],
  6: [
    [0.25, 0.25, 0.23],
    [0.7, 0.21, 0.18],
    [0.79, 0.61, 0.19],
    [0.36, 0.67, 0.18],
    [0.18, 1, 0.14],
    [0.68, 0.97, 0.17],
  ],
};

/** Circles of different sizes. */
export const bubbles = (count: number, room: Size, gap: number): Frame[] => {
  const isWide = room.width > room.height;
  const [width, height] = isWide ? [room.height, room.width] : [room.width, room.height];
  const scale = Math.min(width, height / 1.16);
  return CIRCLES[count].map(([x, y, radius]) => {
    // Longer pages spread them out, each as far from the edges as before in proportion.
    const middle = {
      x: scale * radius + ((x - radius) / (1 - 2 * radius)) * (width - 2 * scale * radius),
      y: scale * radius + ((y - radius) / (1.16 - 2 * radius)) * (height - 2 * scale * radius),
    };
    const half = scale * radius - gap / 2;
    const { x: left, y: top } = isWide ? { x: middle.y, y: middle.x } : middle;
    return { x: left - half, y: top - half, width: 2 * half, height: 2 * half, isRound: true };
  });
};
