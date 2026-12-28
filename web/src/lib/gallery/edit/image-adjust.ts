import { PORTRAIT_KEYS, hasPortrait, type PortraitKey } from '#lib/gallery/edit/portrait.ts';
import { PortraitLight, type AssetImageAdjustResponseDto } from '@immich/sdk';

/** Every value of an adjustment. A server from before the newer ones leaves them out, which means zero. */
export type ImageAdjust = Required<AssetImageAdjustResponseDto>;
/** The values that change colors. Straightening (`straighten.ts`) and a portrait (`portrait.ts`) come before them. */
export type AdjustValue = Exclude<keyof ImageAdjust, 'invert' | 'straighten' | PortraitKey>;

/** In the order they are drawn, with the lowest and highest value of each. */
export const ADJUST_VALUES: Record<AdjustValue, { min: number; max: number }> = {
  exposure: { min: -100, max: 100 },
  contrast: { min: -100, max: 100 },
  saturation: { min: -100, max: 100 },
  highlights: { min: -100, max: 100 },
  shadows: { min: -100, max: 100 },
  warmth: { min: -100, max: 100 },
  tint: { min: -100, max: 100 },
  vibrance: { min: -100, max: 100 },
  fade: { min: 0, max: 100 },
  vignette: { min: -100, max: 100 },
};
const VALUES = Object.keys(ADJUST_VALUES) as AdjustValue[];
/** The values the browser can preview with a CSS filter. */
const CSS_VALUES = new Set<AdjustValue>(['exposure', 'contrast', 'saturation']);

export const NEUTRAL_IMAGE_ADJUST: Readonly<ImageAdjust> = Object.freeze({
  exposure: 0,
  contrast: 0,
  saturation: 0,
  invert: false,
  highlights: 0,
  shadows: 0,
  warmth: 0,
  tint: 0,
  vibrance: 0,
  fade: 0,
  vignette: 0,
  straighten: 0,
  blur: 0,
  backdrop: 0,
  focus: 0,
  light: PortraitLight.Natural,
  lightStrength: 0,
  lightX: 0.5,
  lightY: 0.5,
  lightSize: 0.25,
});

const hasSameColors = (a: ImageAdjust, b: ImageAdjust) =>
  a.invert === b.invert && VALUES.every((key) => a[key] === b[key]);

/** A focus or a place without a blur or a light changes nothing. */
const hasSamePortrait = (a: ImageAdjust, b: ImageAdjust) =>
  (!hasPortrait(a) && !hasPortrait(b)) || PORTRAIT_KEYS.every((key) => a[key] === b[key]);

export const isSameImageAdjust = (a: ImageAdjust, b: ImageAdjust) =>
  a.straighten === b.straighten && hasSameColors(a, b) && hasSamePortrait(a, b);

export const isNeutralImageAdjust = (adjust: ImageAdjust) => isSameImageAdjust(adjust, NEUTRAL_IMAGE_ADJUST);

/** Whether the photo keeps its own colors, straightened or not. */
export const hasNeutralColors = (adjust: ImageAdjust) => hasSameColors(adjust, NEUTRAL_IMAGE_ADJUST);

/** Whether an adjustment has a value no CSS filter can show, so its preview must be drawn pixel by pixel. */
export const needsPixels = (adjust: ImageAdjust) =>
  hasPortrait(adjust) || VALUES.some((key) => !CSS_VALUES.has(key) && adjust[key] !== 0);

/**
The CSS filter the editor previews exposure, contrast, saturation and invert with. The server renders the saved
thumbnails with the same functions in the same order, clamping between them as browsers do (`Adjust` in
native/crates/native_core/src/gallery.rs), so the preview is the saved result. Keep the two in step.

Invert runs before exposure and contrast so that, on a scanned film negative, they act on the positive the user
sees: a negative exposure darkens it.
*/
export const imageAdjustFilter = ({ exposure, contrast, saturation, invert }: ImageAdjust): string =>
  [
    saturation === 0 ? '' : `saturate(${1 + saturation / 100})`,
    invert ? 'invert(1)' : '',
    exposure === 0 ? '' : `brightness(${1 + exposure / 100})`,
    contrast === 0 ? '' : `contrast(${1 + contrast / 100})`,
  ]
    .filter(Boolean)
    .join(' ');

/** Part of a picture, in fractions of its size. */
export type Region = { x: number; y: number; width: number; height: number };

const WHOLE: Region = { x: 0, y: 0, width: 1, height: 1 };
const STEPS = 4096;
const CURVE_PEAK = 27 / 256;
const clamp = (value: number) => Math.min(Math.max(value, 0), 1);

const toneOf = (adjust: ImageAdjust, gain: number) => {
  const brightness = 1 + adjust.exposure / 100;
  const contrast = 1 + adjust.contrast / 100;
  const shadows = (adjust.shadows / 100) * (adjust.shadows > 0 ? 0.2 : 0.1);
  const highlights = (adjust.highlights / 100) * (adjust.highlights < 0 ? 0.2 : 0.1);
  const fade = adjust.fade / 100;
  return (input: number) => {
    let value = adjust.invert ? 1 - input : input;
    value = clamp(value * brightness);
    value = clamp((value - 0.5) * contrast + 0.5);
    value = clamp(value * gain);
    const rest = 1 - value;
    value += (shadows * value * rest * rest * rest + highlights * value * value * value * rest) / CURVE_PEAK;
    return clamp(value * (1 - 0.25 * fade) + 0.12 * fade);
  };
};

/**
Applies an adjustment to RGBA pixels in place: the arithmetic of `Adjust::apply` in
native/crates/native_core/src/gallery.rs, which renders the saved photo. Both run the cases in
native/crates/native_core/tests/fixtures/image_adjust.csv. Tones come from a table, so a pixel can differ by one step.

The vignette sits in `region`: the crop, while the preview shows the whole photo.
*/
export const adjustPixels = (data: Uint8ClampedArray, width: number, adjust: ImageAdjust, region = WHOLE) => {
  const warmth = adjust.warmth / 100;
  const tint = adjust.tint / 100;
  const tables = [
    (1 + 0.2 * warmth) * (1 + 0.075 * tint),
    1 - 0.15 * tint,
    (1 - 0.2 * warmth) * (1 + 0.075 * tint),
  ].map((gain) => {
    const tone = toneOf(adjust, gain);
    // 4080 is 16 steps for each of the 255 codes, so an unmixed colour is looked up exactly.
    return Float64Array.from({ length: STEPS }, (_, step) => tone(Math.min(step / 4080, 1)));
  });
  const [red, green, blue] = tables;

  const mixes = adjust.saturation !== 0 || adjust.vibrance !== 0;
  const s = 1 + adjust.saturation / 100;
  const vibrance = adjust.vibrance / 100;
  const vignette = (adjust.vignette / 100) * 0.8;
  const height = data.length / 4 / width;
  const reach = (position: number, length: number, start: number, size: number) => {
    const offset = clamp(((position + 0.5) / length - start) / size) * 2 - 1;
    return (offset * offset) / 2;
  };
  const across = Float64Array.from({ length: width }, (_, x) => reach(x, width, region.x, region.width));

  let i = 0;
  for (let y = 0; y < height; y++) {
    const down = reach(y, height, region.y, region.height);
    for (let x = 0; x < width; x++, i += 4) {
      let r = data[i] / 255;
      let g = data[i + 1] / 255;
      let b = data[i + 2] / 255;
      if (mixes) {
        const luma = 0.213 * r + 0.715 * g + 0.072 * b;
        r = clamp(luma + (r - luma) * s);
        g = clamp(luma + (g - luma) * s);
        b = clamp(luma + (b - luma) * s);
        if (vibrance !== 0) {
          const amount = 1 + vibrance * (1 - (Math.max(r, g, b) - Math.min(r, g, b)));
          const middle = 0.213 * r + 0.715 * g + 0.072 * b;
          r = clamp(middle + (r - middle) * amount);
          g = clamp(middle + (g - middle) * amount);
          b = clamp(middle + (b - middle) * amount);
        }
      }
      r = red[Math.round(r * 4080)];
      g = green[Math.round(g * 4080)];
      b = blue[Math.round(b * 4080)];
      if (vignette !== 0) {
        const distance = down + across[x];
        const amount = vignette * distance * distance;
        if (amount > 0) {
          r *= 1 - amount;
          g *= 1 - amount;
          b *= 1 - amount;
        } else {
          r -= (1 - r) * amount;
          g -= (1 - g) * amount;
          b -= (1 - b) * amount;
        }
      }
      data[i] = Math.round(r * 255);
      data[i + 1] = Math.round(g * 255);
      data[i + 2] = Math.round(b * 255);
    }
  }
};
