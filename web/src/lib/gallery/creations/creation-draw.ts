import {
  drawCollage,
  inkOn,
  pageOf,
  savedWidth,
  toJpeg,
  type CollageDesign,
  type CollageImage,
} from '#lib/gallery/create/collage-draw.ts';
import { START_VIEW, getFrames, suggestLayout, type Size } from '#lib/gallery/create/collage.ts';
import { loadImageForCanvas } from '#lib/gallery/create/load-image.ts';
import { applyLook } from '#lib/gallery/creations/looks.ts';
import { getAssetMediaUrl } from '#lib/utils.ts';
import {
  AssetMediaSize,
  CreationLook,
  CreationMake,
  type CreationPhotoDto,
  type CreationResponseDto,
} from '@immich/sdk';
import { DateTime } from 'luxon';

/** What is needed to draw a creation, or the preview of a rule. */
export type Recipe = Pick<CreationResponseDto, 'make' | 'look' | 'photos' | 'place'>;

const PAPER = '#ffffff';
const page = (design: Partial<CollageDesign>): CollageDesign => ({
  layoutId: 'grid-1',
  ratio: 4 / 5,
  gap: 14,
  corners: 0,
  background: PAPER,
  title: '',
  ...design,
});

const isWide = ({ width, height }: Size) => width > height;

/** How the photos are laid out: the design, and the photos in the order of its frames. */
export const designOf = (
  { make, place }: { make: Exclude<CreationMake, CreationMake.Styled>; place: string | null },
  sizes: Size[],
) => {
  const order = sizes.map((_, index) => index);
  switch (make) {
    case CreationMake.Strip: {
      return { design: page({ layoutId: 'booth', background: '#f6c9c4' }), order };
    }
    case CreationMake.ThenAndNow: {
      // Wide photos above each other, others side by side: the page stays about square.
      const isStacked = sizes.every((size) => isWide(size));
      return { design: page({ layoutId: isStacked ? 'grid-2' : 'grid-1', ratio: isStacked ? 4 / 5 : 6 / 5 }), order };
    }
    case CreationMake.Collage: {
      const design = page({ title: place ?? '' });
      const { layoutId, order } = suggestLayout(sizes, pageOf(design));
      return { design: { ...design, layoutId }, order };
    }
  }
};

export const loadPhoto = ({ id, thumbhash }: CreationPhotoDto, size: AssetMediaSize) =>
  loadImageForCanvas(getAssetMediaUrl({ id, size, cacheKey: thumbhash }));

/** No larger than it is drawn, so a look has fewer pixels to change. */
const withLook = (image: HTMLImageElement, look: CreationLook, maxSide: number): CollageImage => {
  if (look === CreationLook.None) {
    return image;
  }
  const scale = Math.min(1, maxSide / Math.max(image.naturalWidth, image.naturalHeight));
  const canvas = document.createElement('canvas');
  canvas.width = Math.max(1, Math.round(image.naturalWidth * scale));
  canvas.height = Math.max(1, Math.round(image.naturalHeight * scale));
  const context = canvas.getContext('2d', { willReadFrequently: true })!;
  context.drawImage(image, 0, 0, canvas.width, canvas.height);
  const pixels = context.getImageData(0, 0, canvas.width, canvas.height);
  applyLook(pixels.data, look);
  context.putImageData(pixels, 0, 0);
  return canvas;
};

/** The year on each photo of a then and now. `takenAt` is a local time written as UTC. */
const drawYears = (canvas: HTMLCanvasElement, design: CollageDesign, photos: CreationPhotoDto[], font: string) => {
  const context = canvas.getContext('2d')!;
  // eslint-disable-next-line tscompat/tscompat -- Safari lacks only the system font keywords
  context.font = `600 44px ${font}`;
  context.textAlign = 'center';
  context.textBaseline = 'middle';
  for (const [index, { x, y, height }] of getFrames(design.layoutId, photos.length, pageOf(design)).entries()) {
    const year = DateTime.fromISO(photos[index].takenAt, { zone: 'utc' }).toFormat('yyyy');
    const width = context.measureText(year).width + 48;
    const top = y + height - 92;
    context.fillStyle = PAPER;
    context.beginPath();
    context.roundRect(x + 24, top, width, 68, 34);
    context.fill();
    context.fillStyle = inkOn(PAPER);
    context.fillText(year, x + 24 + width / 2, top + 36);
  }
};

/** Draws a creation from its loaded photos, which are in the order of `recipe.photos`. */
export const drawCreation = (
  canvas: HTMLCanvasElement,
  recipe: Recipe,
  images: HTMLImageElement[],
  { width, font }: { width: number | ((ratio: number) => number); font: string },
) => {
  const { make, look, place } = recipe;
  const sizes = images.map(({ naturalWidth, naturalHeight }) => ({ width: naturalWidth, height: naturalHeight }));
  const widthFor = (ratio: number) => Math.round(typeof width === 'number' ? width : width(ratio));

  if (make === CreationMake.Styled) {
    const ratio = sizes[0].width / sizes[0].height;
    canvas.width = widthFor(ratio);
    canvas.height = Math.round(canvas.width / ratio);
    const photo = withLook(images[0], look, Math.max(canvas.width, canvas.height));
    canvas.getContext('2d')!.drawImage(photo, 0, 0, canvas.width, canvas.height);
    return;
  }

  const { design, order } = designOf({ make, place }, sizes);
  const pixels = widthFor(design.ratio);
  const side = Math.max(pixels, pixels / design.ratio);
  const photos = order.map((index) => ({ image: withLook(images[index], look, side), view: START_VIEW }));
  drawCollage(canvas, design, photos, { width: pixels, font });
  if (make === CreationMake.ThenAndNow) {
    drawYears(
      canvas,
      design,
      order.map((index) => recipe.photos[index]),
      font,
    );
  }
};

/** The creation in full size, as a photo to upload. */
export const renderCreation = async (recipe: Recipe, font: string) => {
  const images = await Promise.all(
    recipe.photos.map((photo) =>
      // A browser cannot show every format; the preview always works.
      loadPhoto(photo, AssetMediaSize.Fullsize).catch(() => loadPhoto(photo, AssetMediaSize.Preview)),
    ),
  );
  const canvas = document.createElement('canvas');
  drawCreation(canvas, recipe, images, { width: savedWidth, font });
  const name = `creation-${DateTime.now().toFormat('yyyy-MM-dd-HHmmss')}.jpg`;
  return new File([await toJpeg(canvas)], name, { type: 'image/jpeg', lastModified: Date.now() });
};
