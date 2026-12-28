import type { Box } from '#lib/gallery/create/collage.ts';
import { adjustPixels } from '#lib/gallery/edit/image-adjust.ts';
import { lookAdjust, type LookId } from '#lib/gallery/edit/looks.ts';

export type Look = { id: LookId; strength: number };

/** The last picture made of each photo: a collage is drawn again for every small change of one of them. */
const made = new WeakMap<HTMLImageElement, { key: string; canvas: OffscreenCanvas }>();

/** The part of a photo that its frame shows, with a look, `width` by `height` pixels large. */
export const drawWithLook = (
  image: HTMLImageElement,
  crop: Box,
  { width, height }: { width: number; height: number },
  look: Look,
) => {
  const [across, down] = [Math.max(Math.round(width), 1), Math.max(Math.round(height), 1)];
  const key = JSON.stringify([crop, across, down, look]);
  const last = made.get(image);
  if (last?.key === key) {
    return last.canvas;
  }
  const canvas = new OffscreenCanvas(across, down);
  const context = canvas.getContext('2d', { willReadFrequently: true })!;
  // eslint-disable-next-line tscompat/tscompat -- browsers without it draw the same photo a little softer
  context.imageSmoothingQuality = 'high';
  context.drawImage(image, crop.x, crop.y, crop.width, crop.height, 0, 0, across, down);
  const pixels = context.getImageData(0, 0, across, down);
  adjustPixels(pixels.data, across, lookAdjust(look.id, look.strength));
  context.putImageData(pixels, 0, 0);
  made.set(image, { key, canvas });
  return canvas;
};

const SAMPLE = 96;
/** The middle of a photo, small: what the buttons of the looks show. */
export const lookSample = (image: HTMLImageElement) => {
  const context = new OffscreenCanvas(SAMPLE, SAMPLE).getContext('2d', { willReadFrequently: true })!;
  const [width, height] = [image.naturalWidth, image.naturalHeight];
  const edge = Math.min(width, height);
  context.drawImage(image, (width - edge) / 2, (height - edge) / 2, edge, edge, 0, 0, SAMPLE, SAMPLE);
  return context.getImageData(0, 0, SAMPLE, SAMPLE);
};
