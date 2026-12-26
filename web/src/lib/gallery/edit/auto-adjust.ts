import { NEUTRAL_IMAGE_ADJUST, type ImageAdjust } from '#lib/gallery/edit/image-adjust.ts';
import { countTones } from '#lib/gallery/edit/tones.ts';

const between = (value: number, min: number, max: number) => Math.round(Math.min(Math.max(value, min), max)) + 0;

/**
The Auto button: values for the same sliders, worked out from the tones of the photo as it was taken. The rules follow
the auto adjustment of RapidRAW (https://github.com/CyberTimon/RapidRAW, AGPL-3.0): the middle tone decides about the
exposure, the range about the contrast, and nothing is done about a color cast, because evening light is meant to be
warm. Two things differ. A dark photo is brightened more, as far as its brightest parts allow. And white that has
nothing left in it stays white: darkening it only makes a grey sky.
*/
export const autoAdjust = (data: Uint8ClampedArray, invert = false): ImageAdjust => {
  const adjust: ImageAdjust = { ...NEUTRAL_IMAGE_ADJUST, invert };
  const count = data.length / 4;
  if (count === 0) {
    return adjust;
  }
  const pixels = invert ? data.map((value, index) => (index % 4 === 3 ? value : 255 - value)) : data;
  const { brightness } = countTones(pixels);
  /** The part of the photo from one tone up to another. */
  const share = (from: number, to: number) =>
    brightness.subarray(Math.max(Math.ceil(from), 0), Math.max(Math.ceil(to), 0)).reduce((sum, n) => sum + n, 0) /
    count;
  /** The tone below which a part of the pixels lie. */
  const tone = (part: number) => {
    let seen = 0;
    return brightness.findIndex((n) => (seen += n) >= count * part);
  };
  const [darkest, middle, brightest] = [tone(0.01), tone(0.5), tone(0.99)];
  const white = share(250, 256);
  const bright = share(240, 256);

  const wanted = 1 + (120 / Math.max(middle, 12) - 1) * 0.45;
  if (wanted > 1) {
    adjust.exposure = between((Math.min(wanted, 247 / Math.max(brightest, 12), 1.6) - 1) * 100, 0, 60);
  } else if (white < 0.005) {
    adjust.exposure = between((wanted - 1) * 40, -8, 0);
  }
  const lift = 1 + adjust.exposure / 100;

  const range = Math.max((brightest - darkest) * lift, 1);
  adjust.contrast = between((220 / range - 1) * (bright > 0.02 ? 10 : 20), 0, 22);

  const dark = share(0, 32 / lift);
  adjust.shadows = dark > 0.05 ? between(dark * 60, 0, 40) : 0;
  adjust.highlights = bright > 0.02 ? between((white - bright) * 92, -30, 0) : 0;

  let saturation = 0;
  let chroma = 0;
  let red = 0;
  let blue = 0;
  for (let i = 0; i < pixels.length; i += 4) {
    const [r, g, b] = [pixels[i], pixels[i + 1], pixels[i + 2]];
    const most = Math.max(r, g, b);
    const spread = most - Math.min(r, g, b);
    saturation += most === 0 ? 0 : spread / most;
    chroma += spread / 255;
    red += r;
    blue += b;
  }
  if (chroma / count > 0.02) {
    adjust.vibrance = between((0.2 - saturation / count) * 120, 0, 20);
    // The orange base of a film negative is a cast that nobody meant.
    adjust.warmth = invert ? between(((blue - red) / (red + blue)) * 250, -25, 25) : 0;
  }
  return adjust;
};
