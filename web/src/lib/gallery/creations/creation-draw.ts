import {
  drawCollage,
  inkOn,
  pageOf,
  savedWidth,
  toJpeg,
  type CollageDesign,
  type CollageImage,
} from '#lib/gallery/create/collage-draw.ts';
import { START_VIEW, getFrames } from '#lib/gallery/create/collage.ts';
import { drawFrame } from '#lib/gallery/create/film-draw.ts';
import { FILM_SIZES, suggestShape } from '#lib/gallery/create/film.ts';
import { encodeGif } from '#lib/gallery/create/gif.ts';
import { loadImageForCanvas } from '#lib/gallery/create/load-image.ts';
import {
  FLIPBOOK_DELAY,
  PAPER,
  designOf,
  flipbookOrder,
  flipbookSize,
} from '#lib/gallery/creations/creation-design.ts';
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

/** The photos a drawing shows: of a film only the first. */
export const drawnPhotos = ({ make, photos }: Recipe) => (make === CreationMake.Film ? photos.slice(0, 1) : photos);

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

/** The photos of a flipbook, each cut to the shape of the first. */
export const flipbookFrames = ({ look }: Pick<Recipe, 'look'>, images: HTMLImageElement[]): HTMLCanvasElement[] => {
  const size = flipbookSize({ width: images[0].naturalWidth, height: images[0].naturalHeight });
  return images.map((image) => {
    const canvas = document.createElement('canvas');
    canvas.width = size.width;
    canvas.height = size.height;
    const context = canvas.getContext('2d', { willReadFrequently: true })!;
    const scale = Math.max(size.width / image.naturalWidth, size.height / image.naturalHeight);
    const [width, height] = [image.naturalWidth * scale, image.naturalHeight * scale];
    context.drawImage(image, (size.width - width) / 2, (size.height - height) / 2, width, height);
    if (look !== CreationLook.None) {
      const pixels = context.getImageData(0, 0, size.width, size.height);
      applyLook(pixels.data, look);
      context.putImageData(pixels, 0, 0);
    }
    return canvas;
  });
};

/** Shows a flipbook until the returned function is called; only its first photo when `isStill`. */
export const playFlipbook = (canvas: HTMLCanvasElement, frames: HTMLCanvasElement[], { isStill = false } = {}) => {
  canvas.width = frames[0].width;
  canvas.height = frames[0].height;
  const context = canvas.getContext('2d')!;
  context.drawImage(frames[0], 0, 0);
  if (isStill) {
    return () => {};
  }
  const order = flipbookOrder(frames.length);
  let at = 0;
  const timer = setInterval(() => context.drawImage(frames[order[++at % order.length]], 0, 0), FLIPBOOK_DELAY * 10);
  return () => clearInterval(timer);
};

/** The first picture of a film, in the shape the film maker will suggest, with the mark of something to play. */
const drawFilmPoster = (
  canvas: HTMLCanvasElement,
  photos: CreationPhotoDto[],
  image: HTMLImageElement,
  widthFor: (ratio: number) => number,
) => {
  const shape = FILM_SIZES[suggestShape(photos)];
  canvas.width = widthFor(shape.width / shape.height);
  canvas.height = Math.round((canvas.width * shape.height) / shape.width);
  drawFrame(image, canvas, canvas);
  const context = canvas.getContext('2d')!;
  const [x, y, radius] = [canvas.width / 2, canvas.height / 2, Math.min(canvas.width, canvas.height) * 0.13];
  context.fillStyle = 'rgba(0, 0, 0, 0.6)';
  context.beginPath();
  context.arc(x, y, radius, 0, Math.PI * 2);
  context.fill();
  context.fillStyle = PAPER;
  context.beginPath();
  // A little to the right, where a triangle looks centered.
  context.moveTo(x - radius * 0.3, y - radius * 0.48);
  context.lineTo(x + radius * 0.54, y);
  context.lineTo(x - radius * 0.3, y + radius * 0.48);
  context.fill();
};

/** Draws a creation from its loaded photos, which are in the order of `drawnPhotos`. */
export const drawCreation = (
  canvas: HTMLCanvasElement,
  recipe: Recipe,
  images: HTMLImageElement[],
  { width, font }: { width: number | ((ratio: number) => number); font: string },
) => {
  const { make, look, place } = recipe;
  const sizes = images.map(({ naturalWidth, naturalHeight }) => ({ width: naturalWidth, height: naturalHeight }));
  const widthFor = (ratio: number) => Math.round(typeof width === 'number' ? width : width(ratio));

  if (make === CreationMake.Film) {
    drawFilmPoster(canvas, recipe.photos, images[0], widthFor);
    return;
  }
  if (make === CreationMake.Flipbook) {
    playFlipbook(canvas, flipbookFrames(recipe, images), { isStill: true });
    return;
  }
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

/** Shows a creation on the page. The returned function ends what moves. */
export const showCreation = (
  canvas: HTMLCanvasElement,
  recipe: Recipe,
  images: HTMLImageElement[],
  { width, font, isStill }: { width: number; font: string; isStill: boolean },
): (() => void) => {
  if (recipe.make === CreationMake.Flipbook) {
    return playFlipbook(canvas, flipbookFrames(recipe, images), { isStill });
  }
  drawCreation(canvas, recipe, images, { width, font });
  return () => {};
};

/** The creation in full size, as a photo to upload. A film is made by the server instead. */
export const renderCreation = async (recipe: Recipe, font: string) => {
  const lastModified = Date.now();
  const name = `creation-${DateTime.now().toFormat('yyyy-MM-dd-HHmmss')}`;
  if (recipe.make === CreationMake.Flipbook) {
    // The previews have more pixels than it needs.
    const images = await Promise.all(recipe.photos.map((photo) => loadPhoto(photo, AssetMediaSize.Preview)));
    const frames = flipbookFrames(recipe, images).map((canvas) =>
      canvas.getContext('2d')!.getImageData(0, 0, canvas.width, canvas.height),
    );
    const file = encodeGif(frames, flipbookOrder(frames.length), FLIPBOOK_DELAY);
    return new File([file], `${name}.gif`, { type: 'image/gif', lastModified });
  }
  const images = await Promise.all(
    recipe.photos.map((photo) =>
      // A browser cannot show every format; the preview always works.
      loadPhoto(photo, AssetMediaSize.Fullsize).catch(() => loadPhoto(photo, AssetMediaSize.Preview)),
    ),
  );
  const canvas = document.createElement('canvas');
  drawCreation(canvas, recipe, images, { width: savedWidth, font });
  return new File([await toJpeg(canvas)], `${name}.jpg`, { type: 'image/jpeg', lastModified });
};
