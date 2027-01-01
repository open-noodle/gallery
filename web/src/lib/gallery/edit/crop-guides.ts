/** The lines that can lie over a crop. The names are the keys `editor_guide_<id>`. */
export const CROP_GUIDES = ['thirds', 'golden', 'squares', 'center', 'diagonal', 'triangle', 'spiral', 'none'] as const;
export type CropGuide = (typeof CROP_GUIDES)[number];

/** The guides that look different when they are turned over. */
export const canTurnGuide = (guide: CropGuide) => guide === 'triangle' || guide === 'spiral';

const GOLDEN = 0.618;
const line = (x1: number, y1: number, x2: number, y2: number) => `M${x1} ${y1}L${x2} ${y2}`;

/** Lines across and down at some parts of the crop. */
const both = (width: number, height: number, parts: number[]) =>
  parts.flatMap((part) => [line(part * width, 0, part * width, height), line(0, part * height, width, part * height)]);

/** Squares, counted from the middle so that a horizon in the center meets a line. */
const squares = (width: number, height: number) => {
  const side = Math.max(width, height) / 12;
  const lines: string[] = [];
  for (let x = (width / 2) % side; x < width; x += side) {
    lines.push(line(x, 0, x, height));
  }
  for (let y = (height / 2) % side; y < height; y += side) {
    lines.push(line(0, y, width, y));
  }
  return lines;
};

/** The golden spiral, stretched to the crop: each quarter turn fills the larger part of what is left. */
const spiral = (width: number, height: number) => {
  const rest = 1 - GOLDEN;
  let [x, y, across, down] = [0, 0, width, height];
  let path = `M0 ${height}`;
  const arc = (rx: number, ry: number, toX: number, toY: number) => {
    path += `A${rx} ${ry} 0 0 1 ${toX} ${toY}`;
  };
  for (let turn = 0; turn < 2; turn++) {
    arc(across * GOLDEN, down, x + across * GOLDEN, y);
    x += across * GOLDEN;
    across *= rest;
    arc(across, down * GOLDEN, x + across, y + down * GOLDEN);
    y += down * GOLDEN;
    down *= rest;
    arc(across * GOLDEN, down, x + across * rest, y + down);
    across *= rest;
    arc(across, down * GOLDEN, x, y + down * rest);
    down *= rest;
  }
  return [path];
};

/** A guide as an SVG path for a crop of this size. */
export const guidePath = (guide: CropGuide, width: number, height: number): string => {
  switch (guide) {
    case 'thirds': {
      return both(width, height, [1 / 3, 2 / 3]).join('');
    }
    case 'golden': {
      return both(width, height, [1 - GOLDEN, GOLDEN]).join('');
    }
    case 'squares': {
      return squares(width, height).join('');
    }
    case 'center': {
      return both(width, height, [0.5]).join('');
    }
    case 'diagonal': {
      const [x, y] = [width / 2, height / 2];
      return [
        line(0, 0, width, height),
        line(width, 0, 0, height),
        `M${x} 0L${width} ${y}L${x} ${height}L0 ${y}Z`,
      ].join('');
    }
    case 'triangle': {
      // Where a line from the other corners meets the diagonal at a right angle.
      const part = width ** 2 / (width ** 2 + height ** 2);
      return [
        line(0, height, width, 0),
        line(0, 0, (1 - part) * width, part * height),
        line(width, height, part * width, (1 - part) * height),
      ].join('');
    }
    case 'spiral': {
      return spiral(width, height).join('');
    }
    case 'none': {
      return '';
    }
  }
};
