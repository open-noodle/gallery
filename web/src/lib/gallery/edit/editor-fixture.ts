// Calls the editor's arithmetic by the names and in the shapes of gallery-android/fixtures/editor/editor.json, as the
// runners of the two native apps do.
import { autoAdjust } from '#lib/gallery/edit/auto-adjust.ts';
import { guidePath, type CropGuide } from '#lib/gallery/edit/crop-guides.ts';
import { NEUTRAL_IMAGE_ADJUST, adjustPixels, type ImageAdjust, type Region } from '#lib/gallery/edit/image-adjust.ts';
import { lookAdjust, type LookId } from '#lib/gallery/edit/looks.ts';
import { findStraighten, straightenZoom } from '#lib/gallery/edit/straighten.ts';
import { CHANNELS, countTones, highestCount, tonePath } from '#lib/gallery/edit/tones.ts';

type Rgb = [number, number, number];
type Picture = { kind: 'horizon' | 'walls' | 'texture' | 'flat'; width: number; height: number; lean: number };
type Input = {
  adjust: Partial<ImageAdjust>;
  width: number;
  height: number;
  pixels: number[];
  region?: [number, number, number, number];
  look: LookId;
  strength: number;
  invert: boolean;
  runs: [...Rgb, number][];
  degrees: number;
  picture: Picture;
  guide: CropGuide;
};

/** Only what is not neutral, so that a line of the fixture shows what a look or Auto does. */
export const changes = (adjust: ImageAdjust): Partial<ImageAdjust> =>
  Object.fromEntries(
    Object.entries(adjust).filter(([key, value]) => value !== NEUTRAL_IMAGE_ADJUST[key as keyof ImageAdjust]),
  );

const toRgba = (rgb: number[]) => {
  const data = new Uint8ClampedArray((rgb.length / 3) * 4).fill(255);
  for (const [i, value] of rgb.entries()) {
    data[Math.floor(i / 3) * 4 + (i % 3)] = value;
  }
  return data;
};

const toRuns = (runs: Input['runs']) =>
  toRgba(runs.flatMap(([r, g, b, n]) => Array.from({ length: n }, () => [r, g, b]).flat()));

/** Every tone that is there: which, how many pixels have it, and how high it stands of a thousand. */
const bars = (counts: Uint32Array, highest: number) => {
  const ys = [...tonePath(counts, 1000, highest).matchAll(/L\d+ ([\d.]+)/g)].map(
    ([, y]) => 1000 - Math.round(Number(y)),
  );
  return [...counts].flatMap((count, tone) => (count === 0 ? [] : [[tone, count, ys[tone]]]));
};

const clamp = (value: number) => Math.min(Math.max(value, 0), 1);

/** A grey picture by formula, leaning by some degrees: the runners draw it themselves instead of reading its pixels. */
const draw = ({ kind, width, height, lean }: Picture): ImageData => {
  const angle = (lean * Math.PI) / 180;
  const [cos, sin] = [Math.cos(angle), Math.sin(angle)];
  const data = new Uint8ClampedArray(width * height * 4).fill(255);
  let noise = 1;
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      noise = (noise * 16_807) % 2_147_483_647;
      const [cx, cy] = [x + 0.5 - width / 2, y + 0.5 - height / 2];
      let value = 128;
      switch (kind) {
        case 'horizon': {
          value = 60 + 140 * clamp(cy * cos - cx * sin + 0.5);

          break;
        }
        case 'walls': {
          const across = cx * cos + cy * sin + 4000;
          value = 60 + 140 * clamp(Math.abs((across % 40) - 20) - 9.5);

          break;
        }
        case 'texture': {
          value = noise % 256;

          break;
        }
        // No default
      }
      data.fill(Math.round(value), (y * width + x) * 4, (y * width + x) * 4 + 3);
    }
  }
  return { data, width, height } as ImageData;
};

/** Where a path goes, in thousandths. An arc is a quarter of an ellipse, so its end says it all. */
const steps = (path: string) =>
  [...path.matchAll(/([MLAZ])([^MLAZ]*)/g)].map(([, op, numbers]) => [
    op,
    ...numbers
      .trim()
      .split(' ')
      .filter(Boolean)
      .slice(-2)
      .map((value) => Math.round(Number(value) * 1000)),
  ]);

export const run = (fn: string, input: unknown): unknown => {
  const { adjust, width, height, pixels, region, look, strength, invert, runs, degrees, picture, guide } =
    input as Input;
  switch (fn) {
    case 'adjustPixels': {
      const data = toRgba(pixels);
      const [x, y, w, h] = region ?? [0, 0, 1, 1];
      const area: Region = { x, y, width: w, height: h };
      adjustPixels(data, width, { ...NEUTRAL_IMAGE_ADJUST, ...adjust }, area);
      return [...data].filter((_, index) => index % 4 !== 3);
    }
    case 'look': {
      return changes(lookAdjust(look, strength, invert));
    }
    case 'autoAdjust': {
      return changes(autoAdjust(toRuns(runs), invert));
    }
    case 'tones': {
      const tones = countTones(toRuns(runs));
      const highest = highestCount(CHANNELS.map((channel) => tones[channel]));
      return {
        ...Object.fromEntries(CHANNELS.map((channel) => [channel, bars(tones[channel], highest)])),
        brightness: bars(tones.brightness, highestCount([tones.brightness])),
      };
    }
    case 'straightenZoom': {
      return Math.round(straightenZoom({ width, height }, degrees) * 1_000_000);
    }
    case 'findStraighten': {
      return findStraighten(draw(picture)) ?? null;
    }
    case 'guide': {
      return steps(guidePath(guide, width, height));
    }
    default: {
      throw new Error(`The editor has no function ${fn}`);
    }
  }
};
