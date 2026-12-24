import type { ImageAdjust } from '#lib/gallery/edit/image-adjust.ts';
import { straightenZoom } from '#lib/gallery/edit/straighten.ts';
import { PortraitLight, type AssetFaceResponseDto } from '@immich/sdk';

/** What the Portrait tab changes. `focus` and the three places of the light only matter with one of the others. */
export type PortraitKey = 'blur' | 'backdrop' | 'focus' | 'light' | 'lightStrength' | 'lightX' | 'lightY' | 'lightSize';
export type Portrait = Pick<ImageAdjust, PortraitKey>;

/** A grey picture, 255 is nearest. */
export type Depth = { data: Uint8ClampedArray; width: number; height: number };

export const PORTRAIT_KEYS = [
  'blur',
  'backdrop',
  'focus',
  'light',
  'lightStrength',
  'lightX',
  'lightY',
  'lightSize',
] as const satisfies PortraitKey[];

export const hasPortrait = ({ blur, backdrop, light, lightStrength }: Portrait) =>
  blur !== 0 || backdrop !== 0 || (light !== PortraitLight.Natural && lightStrength > 0);

/** A blur as the opening of a lens, which is how cameras and phones name it. */
export const aperture = (blur: number) => `ƒ/${(16 * (1.4 / 16) ** (blur / 100)).toFixed(1)}`;

const WORK_EDGE = 640;
const REACH = 0.026;
const LEVELS = [0.25, 0.5, 1];

type Planes = [Float32Array, Float32Array, Float32Array];
/** Finds a place of the picture on screen, in parts of its size, in the photo before it was straightened. */
type Place = { matrix: number[]; width: number; height: number };

const smoothstep = (from: number, to: number, value: number) => {
  const t = Math.min(Math.max((value - from) / (to - from), 0), 1);
  return t * t * (3 - 2 * t);
};
const mix = (from: number, to: number, amount: number) => from + (to - from) * amount;
const clamp = (value: number) => Math.min(Math.max(value, 0), 1);
const luma = (r: number, g: number, b: number) => 0.213 * r + 0.715 * g + 0.072 * b;

/** `place_of` in native/crates/native_core/src/gallery.rs, for a photo that is not cropped or turned. */
const placeOf = (width: number, height: number, degrees: number): Place => {
  const angle = (degrees * Math.PI) / 180;
  const zoom = straightenZoom({ width, height }, degrees);
  const cos = Math.cos(angle) / zoom;
  const sin = Math.sin(angle) / zoom;
  const across = (sin * height) / width;
  const down = (-sin * width) / height;
  return { matrix: [cos, across, 0.5 - (cos + across) / 2, down, cos, 0.5 - (down + cos) / 2], width, height };
};

/** The place in the photo as it was taken of a place in the straightened one, both in parts of its size. */
export const unstraightened = (
  { x, y }: { x: number; y: number },
  { width, height }: { width: number; height: number },
  degrees: number,
) => {
  const { matrix: m } = placeOf(width, height, degrees);
  return { x: m[0] * x + m[1] * y + m[2], y: m[3] * x + m[4] * y + m[5] };
};

const boxMean = (plane: Float32Array, width: number, height: number, radius: number) => {
  if (radius === 0) {
    return plane;
  }
  const pass = (from: Float32Array, to: Float32Array, start: number, step: number, length: number) => {
    let sum = 0;
    let count = Math.min(radius, length);
    for (let i = 0; i < count; i++) {
      sum += from[start + i * step];
    }
    for (let i = 0; i < length; i++) {
      if (i + radius < length) {
        sum += from[start + (i + radius) * step];
        count++;
      }
      if (i > radius) {
        sum -= from[start + (i - radius - 1) * step];
        count--;
      }
      to[start + i * step] = sum / count;
    }
  };
  const across = new Float32Array(plane.length);
  for (let y = 0; y < height; y++) {
    pass(plane, across, y * width, 1, width);
  }
  const both = new Float32Array(plane.length);
  for (let x = 0; x < width; x++) {
    pass(across, both, x, width, height);
  }
  return both;
};

/** The sum of all values in a disc around each one, a row of the disc at a time. */
const discSum = (plane: Float32Array, width: number, height: number, radius: number) => {
  const step = width + 1;
  const running = new Float64Array(step * height);
  for (let y = 0; y < height; y++) {
    let sum = 0;
    for (let x = 0; x < width; x++) {
      sum += plane[y * width + x];
      running[y * step + x + 1] = sum;
    }
  }
  const sums = new Float32Array(plane.length);
  for (let y = 0; y < height; y++) {
    for (let row = Math.max(y - radius, 0); row < Math.min(y + radius + 1, height); row++) {
      const reach = Math.floor(Math.sqrt((radius + 0.5) ** 2 - (row - y) ** 2));
      for (let x = 0; x < width; x++) {
        sums[y * width + x] +=
          running[row * step + Math.min(x + reach + 1, width)] - running[row * step + Math.max(x - reach, 0)];
      }
    }
  }
  return sums;
};

const sample = (plane: ArrayLike<number>, width: number, height: number, x: number, y: number) => {
  const left = Math.min(Math.max(x, 0), width - 1);
  const top = Math.min(Math.max(y, 0), height - 1);
  const x0 = Math.floor(left);
  const y0 = Math.floor(top);
  const x1 = Math.min(x0 + 1, width - 1);
  const y1 = Math.min(y0 + 1, height - 1);
  return mix(
    mix(plane[y0 * width + x0], plane[y0 * width + x1], left - x0),
    mix(plane[y1 * width + x0], plane[y1 * width + x1], left - x0),
    top - y0,
  );
};

/** How near a place in the photo is, 0 to 100, in the middle of a few values so that one odd pixel does not decide. */
export const depthAt = ({ data, width, height }: Depth, x: number, y: number) => {
  const near = [-1, 0, 1].flatMap((dy) =>
    [-1, 0, 1].map((dx) =>
      sample(data, width, height, (x + dx * 0.008) * width - 0.5, (y + dy * 0.008) * height - 0.5),
    ),
  );
  return Math.round((near.sort((a, b) => a - b)[4] / 255) * 100);
};

export type Aim = Pick<Portrait, 'focus' | 'lightX' | 'lightY' | 'lightSize'>;

/**
What a portrait is of until someone taps: the largest face, or else what stands out around the middle, with the light on
its upper part. The lower part of a photo does not count for that: the ground in front is always nearest.
*/
export const findAim = (depth: Depth, faces: AssetFaceResponseDto[] = []): Aim => {
  const height = (face: AssetFaceResponseDto) => (face.boundingBoxY2 - face.boundingBoxY1) / face.imageHeight;
  const largest = faces.filter((face) => height(face) > 0).sort((a, b) => height(b) - height(a))[0];
  if (largest) {
    const lightX = clamp((largest.boundingBoxX1 + largest.boundingBoxX2) / 2 / largest.imageWidth);
    const lightY = clamp((largest.boundingBoxY1 + largest.boundingBoxY2) / 2 / largest.imageHeight);
    return { focus: depthAt(depth, lightX, lightY), lightX, lightY, lightSize: clamp(height(largest)) };
  }

  const middle: { x: number; y: number; near: number }[] = [];
  for (let y = Math.floor(depth.height * 0.15); y < depth.height * 0.65; y++) {
    for (let x = Math.floor(depth.width * 0.25); x < depth.width * 0.75; x++) {
      middle.push({ x, y, near: depth.data[y * depth.width + x] });
    }
  }
  const nearest = middle.map(({ near }) => near).sort((a, b) => a - b)[Math.floor(middle.length * 0.75)];
  const subject = middle.filter(({ near }) => Math.abs(near - nearest) < 30);
  const rows = subject.map(({ y }) => y).sort((a, b) => a - b);
  const row = (share: number) => rows[Math.floor((rows.length - 1) * share)];
  return {
    focus: Math.round((nearest / 255) * 100),
    lightX: clamp((subject.reduce((sum, { x }) => sum + x, 0) / subject.length + 0.5) / depth.width),
    lightY: clamp((row(0.2) + 0.5) / depth.height),
    lightSize: Math.min(Math.max(((row(0.95) - row(0.05)) / depth.height) * 0.5, 0.18), 0.4),
  };
};

const refine = (depth: Float32Array, guide: Float32Array, width: number, height: number, radius: number) => {
  const mean = (plane: Float32Array) => boxMean(plane, width, height, radius);
  const timesGuide = (plane: Float32Array) => plane.map((value, i) => value * guide[i]);
  const guideMean = mean(guide);
  const depthMean = mean(depth);
  const guideSquare = mean(timesGuide(guide));
  const both = mean(timesGuide(depth));
  const slope = depth.map(
    (_, i) => (both[i] - guideMean[i] * depthMean[i]) / (guideSquare[i] - guideMean[i] * guideMean[i] + 0.0012),
  );
  const offset = depth.map((_, i) => depthMean[i] - slope[i] * guideMean[i]);
  const slopes = mean(slope);
  const offsets = mean(offset);
  return depth.map((_, i) => clamp(slopes[i] * guide[i] + offsets[i]));
};

export type PortraitWork = {
  width: number;
  height: number;
  planes: Planes;
  near: Float32Array;
  place: Place;
  longEdge: number;
  /** The blurs of the last focus and strength: moving the light does not draw them again. */
  blurs?: { blur: number; focus: number; away: Float32Array; levels: Planes[] };
};

/** What stays the same while the sliders move: the photo at the size depth is worked out at, and its refined depth. */
export const preparePortrait = (photo: ImageData, depth: Depth, degrees = 0): PortraitWork => {
  const scale = Math.min(WORK_EDGE / Math.max(photo.width, photo.height), 1);
  const width = Math.max(Math.floor(photo.width * scale + 0.5), 1);
  const height = Math.max(Math.floor(photo.height * scale + 0.5), 1);
  const size = width * height;
  const planes: Planes = [new Float32Array(size), new Float32Array(size), new Float32Array(size)];
  const span = (i: number, from: number, to: number) => {
    const start = Math.floor((i * from) / to);
    return [start, Math.max(Math.floor(((i + 1) * from) / to), start + 1)];
  };
  for (let y = 0; y < height; y++) {
    const [top, bottom] = span(y, photo.height, height);
    for (let x = 0; x < width; x++) {
      const [left, right] = span(x, photo.width, width);
      let [r, g, b] = [0, 0, 0];
      for (let row = top; row < bottom; row++) {
        for (let at = (row * photo.width + left) * 4; at < (row * photo.width + right) * 4; at += 4) {
          r += photo.data[at];
          g += photo.data[at + 1];
          b += photo.data[at + 2];
        }
      }
      const count = (bottom - top) * (right - left) * 255;
      const i = y * width + x;
      planes[0][i] = r / count;
      planes[1][i] = g / count;
      planes[2][i] = b / count;
    }
  }

  const place = placeOf(photo.width, photo.height, degrees);
  const m = place.matrix;
  const longEdge = Math.max(photo.width, photo.height) / (Math.hypot(m[0] * photo.width, m[3] * photo.height) / width);
  const guide = new Float32Array(size);
  const near = new Float32Array(size);
  for (let i = 0; i < size; i++) {
    const x = ((i % width) + 0.5) / width;
    const y = (Math.floor(i / width) + 0.5) / height;
    guide[i] = luma(planes[0][i], planes[1][i], planes[2][i]);
    near[i] =
      sample(
        depth.data,
        depth.width,
        depth.height,
        (m[0] * x + m[1] * y + m[2]) * depth.width - 0.5,
        (m[3] * x + m[4] * y + m[5]) * depth.height - 0.5,
      ) / 255;
  }
  const radius = Math.max(Math.floor(longEdge / 60 + 0.5), 2);
  return { width, height, planes, near: refine(near, guide, width, height, radius), place, longEdge };
};

const blursOf = (work: PortraitWork, blur: number, focus: number) => {
  if (work.blurs?.blur === blur && work.blurs.focus === focus) {
    return work.blurs;
  }
  const { width, height, planes, near, longEdge } = work;
  const away = near.map((value) => smoothstep(0.08, 0.4, Math.abs(value - focus)));
  const levels = LEVELS.map((level): Planes => {
    const radius = Math.max(Math.floor(REACH * longEdge * blur * level + 0.5), 1);
    const weights = away.map((value, i) => {
      const glow = 1 + 3 * luma(planes[0][i], planes[1][i], planes[2][i]) ** 5;
      return (smoothstep(0, level, value) + 0.001) * glow;
    });
    const total = discSum(weights, width, height, radius);
    const spread = (plane: Float32Array) => {
      const light = plane.map((value, i) => value * value * weights[i]);
      return discSum(light, width, height, radius).map((sum, i) => Math.sqrt(sum / total[i]));
    };
    return [spread(planes[0]), spread(planes[1]), spread(planes[2])];
  });
  work.blurs = { blur, focus, away, levels };
  return work.blurs;
};

/** Changes `rgb` in place. `subject` is 1 on the person and 0 behind; `dx`, `dy` lead away from the face, in faces. */
const light = (rgb: number[], kind: PortraitLight, strength: number, subject: number, dx: number, dy: number) => {
  const far = dx * dx + dy * dy;
  // What is bright already is lit less: a white shirt keeps its folds.
  const room = 1 - clamp(luma(rgb[0], rgb[1], rgb[2]));
  const spare = (gain: number) => (gain > 1 ? 1 + (gain - 1) * Math.min(1.5 * room, 1) : gain);
  if (kind === PortraitLight.Studio) {
    const on = Math.exp(-far * 0.16);
    const gain = spare(2 ** (0.75 * on));
    for (let band = 0; band < 3; band++) {
      const value = rgb[band] * gain;
      const bright = mix(value, 1 - (1 - clamp(value)) ** 1.35, 0.8 * on);
      rgb[band] = mix(rgb[band], bright, strength * subject) * (1 - 0.14 * strength * (1 - subject));
    }
    return;
  }
  if (kind === PortraitLight.Contour) {
    // From one side of the face to the other, and less of it further away.
    const side = (dx - 0.2) * 1.1;
    const shade = 0.5 + (0.5 * side) / Math.sqrt(1 + side * side);
    const gain = spare(mix(0.75, mix(1.4, 0.34, shade), Math.exp(-far * 0.03)));
    for (let band = 0; band < 3; band++) {
      const shaped = (rgb[band] * gain - 0.5) * 1.14 + 0.5;
      rgb[band] = mix(rgb[band], shaped, strength * subject) * (1 - 0.35 * strength * (1 - subject));
    }
    return;
  }
  const isHigh = kind === PortraitLight.HighKey;
  const gain = isHigh ? 2 ** (0.5 * Math.exp(-far * 0.16) + 0.12) : spare(mix(0.5, 1.5, Math.exp(-far * 0.05)));
  const grey = luma(clamp(rgb[0] * gain), clamp(rgb[1] * gain), clamp(rgb[2] * gain));
  const mono = isHigh ? 1 - (1 - grey) ** 1.3 : (grey - 0.5) * 1.25 + 0.5;
  const backdrop = isHigh ? 0.97 : 0.012;
  for (let band = 0; band < 3; band++) {
    const person = kind === PortraitLight.Stage ? rgb[band] * gain : mono;
    rgb[band] = mix(rgb[band], mix(backdrop, person, subject), strength);
  }
};

/**
Blurs and lights RGBA pixels in place, before the color adjustment: the arithmetic of `Portrait::apply` in
native/crates/native_core/src/portrait.rs, which draws the saved photo. Both run the cases in
native/crates/native_core/tests/fixtures/portrait.csv.
*/
export const drawPortrait = (data: Uint8ClampedArray, width: number, work: PortraitWork, portrait: Portrait) => {
  if (!hasPortrait(portrait)) {
    return;
  }
  const height = data.length / 4 / width;
  const focus = portrait.focus / 100;
  const { away, levels } =
    portrait.blur > 0 ? blursOf(work, portrait.blur / 100, focus) : { away: work.near, levels: [] };
  const behind = (portrait.backdrop / 100) * 2.4;
  const strength = portrait.lightStrength / 100;
  const hasLight = portrait.light !== PortraitLight.Natural && strength > 0;
  const { matrix: m } = work.place;
  const face = work.place.height * Math.max(portrait.lightSize, 0.02);
  const rgb = [0, 0, 0];

  let i = 0;
  for (let row = 0; row < height; row++) {
    const y = Math.min(Math.max(((row + 0.5) * work.height) / height - 0.5, 0), work.height - 1);
    const y0 = Math.floor(y);
    const top = y0 * work.width;
    const bottom = Math.min(y0 + 1, work.height - 1) * work.width;
    for (let column = 0; column < width; column++, i += 4) {
      // `sample`, written out: this runs for every plane of every pixel.
      const x = Math.min(Math.max(((column + 0.5) * work.width) / width - 0.5, 0), work.width - 1);
      const x0 = Math.floor(x);
      const x1 = Math.min(x0 + 1, work.width - 1);
      const [dx, dy] = [x - x0, y - y0];
      const [a, b, c, d] = [(1 - dx) * (1 - dy), dx * (1 - dy), (1 - dx) * dy, dx * dy];
      const from = (plane: Float32Array) =>
        plane[top + x0] * a + plane[top + x1] * b + plane[bottom + x0] * c + plane[bottom + x1] * d;

      rgb[0] = data[i] / 255;
      rgb[1] = data[i + 1] / 255;
      rgb[2] = data[i + 2] / 255;
      if (levels.length > 0) {
        const far = from(away);
        let start = 0;
        for (let index = 0; index < LEVELS.length && far > start; index++) {
          const amount = Math.min((far - start) / (LEVELS[index] - start), 1);
          rgb[0] = mix(rgb[0], from(levels[index][0]), amount);
          rgb[1] = mix(rgb[1], from(levels[index][1]), amount);
          rgb[2] = mix(rgb[2], from(levels[index][2]), amount);
          start = LEVELS[index];
        }
      }
      if (behind !== 0 || hasLight) {
        const near = from(work.near);
        if (behind !== 0) {
          const gain = 2 ** (behind * smoothstep(0.04, 0.24, focus - near));
          rgb[0] *= gain;
          rgb[1] *= gain;
          rgb[2] *= gain;
        }
        if (hasLight) {
          const [u, v] = [(column + 0.5) / width, (row + 0.5) / height];
          light(
            rgb,
            portrait.light,
            strength,
            smoothstep(0.48, 0.7, near / Math.max(focus, 0.05)),
            ((m[0] * u + m[1] * v + m[2] - portrait.lightX) * work.place.width) / face,
            ((m[3] * u + m[4] * v + m[5] - portrait.lightY) * work.place.height) / face,
          );
        }
      }
      data[i] = Math.round(clamp(rgb[0]) * 255);
      data[i + 1] = Math.round(clamp(rgb[1]) * 255);
      data[i + 2] = Math.round(clamp(rgb[2]) * 255);
    }
  }
};
