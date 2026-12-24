import { NEUTRAL_IMAGE_ADJUST, type ImageAdjust } from '#lib/gallery/edit/image-adjust.ts';
import { countTones } from '#lib/gallery/edit/tones.ts';

const between = (value: number, min: number, max: number) => Math.round(Math.min(Math.max(value, min), max)) + 0;

/** The tone below which `share` of the pixels lie, 0 to 1. */
const percentile = (counts: Uint32Array, share: number) => {
  const total = counts.reduce((sum, count) => sum + count, 0);
  let seen = 0;
  for (const [code, count] of counts.entries()) {
    seen += count;
    if (seen >= total * share) {
      return code / 255;
    }
  }
  return 1;
};

/**
The Auto button: values for the same sliders, worked out from the tones of the photo as it was taken. It is careful on
purpose. A photo that already uses the whole range is hardly touched, and a black and white one stays without color.
*/
export const autoAdjust = (data: Uint8ClampedArray, invert = false): ImageAdjust => {
  const pixels = invert ? data.map((value, index) => (index % 4 === 3 ? value : 255 - value)) : data;
  const { brightness } = countTones(pixels);
  const adjust: ImageAdjust = { ...NEUTRAL_IMAGE_ADJUST, invert };

  const gain = Math.min(0.97 / Math.max(percentile(brightness, 0.99), 0.05), 1.6);
  adjust.exposure = gain > 1.03 ? between((gain - 1) * 100, 0, 60) : 0;
  const lift = 1 + adjust.exposure / 100;

  const darkest = Math.min(percentile(brightness, 0.01) * lift, 0.4);
  adjust.contrast = darkest > 0.06 ? between((0.47 / (0.5 - darkest) - 1) * 100, 0, 22) : 0;

  const middle = percentile(brightness, 0.5) * lift;
  adjust.shadows = middle < 0.42 ? between(((0.42 - middle) / 0.42) * 110, 0, 60) : 0;

  let bright = 0;
  let count = 0;
  let chroma = 0;
  let red = 0;
  let blue = 0;
  for (let i = 0; i < pixels.length; i += 4) {
    const [r, g, b] = [pixels[i] / 255, pixels[i + 1] / 255, pixels[i + 2] / 255];
    const spread = Math.max(r, g, b) - Math.min(r, g, b);
    const luma = 0.213 * r + 0.715 * g + 0.072 * b;
    count++;
    chroma += spread;
    bright += luma * lift > 0.92 ? 1 : 0;
    // Only colors close to gray say something about the light; a red wall is just red.
    if (spread >= 0.25 || luma <= 0.2 || luma >= 0.9) {
      continue;
    }
    red += r;
    blue += b;
  }
  if (count === 0) {
    return adjust;
  }
  adjust.highlights = bright / count > 0.03 ? between((-bright / count) * 200, -40, 0) : 0;
  chroma /= count;
  if (chroma > 0.02) {
    adjust.vibrance = between((0.25 - chroma) * 120, 0, 25);
    // Half of what would make the grays neutral: evening light is meant to be warm.
    const cast = red + blue > 0 ? (blue - red) / (red + blue) : 0;
    adjust.warmth = Math.abs(cast) > 0.02 ? between(cast * 250, -25, 25) : 0;
  }
  return adjust;
};
