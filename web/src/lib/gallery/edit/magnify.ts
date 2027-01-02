import { toFrame } from '#lib/gallery/edit/markup.ts';
import { straightenZoom } from '#lib/gallery/edit/straighten.ts';
import type { MarkupMark } from '@immich/sdk';

/** How much larger a magnifier shows what is under it. */
const ZOOM = 2;

/** A magnifier: its middle as parts of the untouched photo, and its radius as part of the photo's long edge. */
export type Loupe = { x: number; y: number; radius: number };

/** Where the magnifiers of `marks` are, for a photo of this shape. */
export const loupesOf = (
  marks: Pick<MarkupMark, 'points'>[],
  { width, height }: { width: number; height: number },
): Loupe[] =>
  marks.map(({ points: [x, y, edgeX, edgeY] }) => ({
    x,
    y,
    radius: Math.hypot((edgeX - x) * width, (edgeY - y) * height) / Math.max(width, height),
  }));

/**
Magnifies parts of the photo, after its colors: `magnify` in native/crates/native_core/src/markup.rs, which draws the
saved photo. Both run native/crates/native_core/tests/fixtures/magnify.csv.
*/
export const magnify = (data: Uint8ClampedArray, width: number, loupes: Loupe[], degrees: number) => {
  const height = data.length / 4 / width;
  const view = { width, height, degrees, mirrorHorizontal: false, mirrorVertical: false, rotation: 0 };
  const longEdge = Math.max(width, height) * straightenZoom({ width, height }, degrees);
  const edge = (value: number, end: number) => Math.min(Math.max(value, 0), end);
  for (const loupe of loupes) {
    const [x, y] = toFrame(view, loupe.x, loupe.y);
    const radius = loupe.radius * longEdge;
    const before = data.slice();
    const at = (column: number, row: number, band: number) =>
      before[(edge(row, height - 1) * width + edge(column, width - 1)) * 4 + band];
    for (let row = edge(Math.floor(y - radius), height); row < edge(Math.ceil(y + radius), height); row++) {
      for (let column = edge(Math.floor(x - radius), width); column < edge(Math.ceil(x + radius), width); column++) {
        const [dx, dy] = [column + 0.5 - x, row + 0.5 - y];
        if (dx * dx + dy * dy >= radius * radius) {
          continue;
        }
        const [fromX, fromY] = [x + dx / ZOOM - 0.5, y + dy / ZOOM - 0.5];
        const [left, top] = [Math.floor(fromX), Math.floor(fromY)];
        const [across, down] = [fromX - left, fromY - top];
        for (let band = 0; band < 3; band++) {
          const value =
            (at(left, top, band) * (1 - across) + at(left + 1, top, band) * across) * (1 - down) +
            (at(left, top + 1, band) * (1 - across) + at(left + 1, top + 1, band) * across) * down;
          data[(row * width + column) * 4 + band] = Math.floor(value + 0.5);
        }
      }
    }
  }
};
