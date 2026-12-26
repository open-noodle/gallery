import { toFrame } from '#lib/gallery/edit/markup.ts';
import type { MarkupLensBend } from '@immich/sdk';

/**
Bends parts of the photo for the lenses, after its colors: `bend` in native/crates/native_core/src/bend.rs, which draws
the saved photo. Both run native/crates/native_core/tests/fixtures/bend.csv.
*/
export const bend = (data: Uint8ClampedArray, width: number, bends: MarkupLensBend[], degrees: number) => {
  const height = data.length / 4 / width;
  const view = { width, height, degrees, mirrorHorizontal: false, mirrorVertical: false, rotation: 0 };
  const edge = (value: number, end: number) => Math.min(Math.max(value, 0), end);
  for (const { points, across, down } of bends) {
    const [x, y] = toFrame(view, points[0], points[1]);
    const [edgeX, edgeY] = toFrame(view, points[2], points[3]);
    const radius = Math.hypot(edgeX - x, edgeY - y);
    if (!(radius >= 1)) {
      continue;
    }
    const [cos, sin] = [(edgeX - x) / radius, (edgeY - y) / radius];
    const [top, bottom] = [edge(Math.floor(y - radius), height), edge(Math.ceil(y + radius), height)];
    const [left, right] = [edge(Math.floor(x - radius), width), edge(Math.ceil(x + radius), width)];
    // Everything it shows comes from inside the circle, or from the pixel beside it.
    const first = Math.max(top - 1, 0);
    const before = data.slice(first * width * 4, Math.min(bottom + 1, height) * width * 4);
    const last = before.length / 4 / width - 1;
    for (let row = top; row < bottom; row++) {
      for (let column = left; column < right; column++) {
        const [dx, dy] = [column + 0.5 - x, row + 0.5 - y];
        const fromMiddle = Math.hypot(dx, dy) / radius;
        if (fromMiddle >= 1) {
          continue;
        }
        const fade = fromMiddle * fromMiddle * (3 - 2 * fromMiddle);
        const along = (dx * cos + dy * sin) * (across + (1 - across) * fade);
        const beside = (dy * cos - dx * sin) * (down + (1 - down) * fade);
        const fromX = x + along * cos - beside * sin - 0.5;
        const fromY = y + along * sin + beside * cos - 0.5;
        const [floorX, floorY] = [Math.floor(fromX), Math.floor(fromY)];
        const [partX, partY] = [fromX - floorX, fromY - floorY];
        const upper = edge(edge(floorY, height - 1) - first, last) * width;
        const lower = edge(edge(floorY + 1, height - 1) - first, last) * width;
        const [near, far] = [edge(floorX, width - 1), edge(floorX + 1, width - 1)];
        for (let band = 0; band < 3; band++) {
          const value =
            (before[(upper + near) * 4 + band] * (1 - partX) + before[(upper + far) * 4 + band] * partX) * (1 - partY) +
            (before[(lower + near) * 4 + band] * (1 - partX) + before[(lower + far) * 4 + band] * partX) * partY;
          data[(row * width + column) * 4 + band] = Math.floor(value + 0.5);
        }
      }
    }
  }
};
