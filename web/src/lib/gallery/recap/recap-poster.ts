import { recapPhotoUrl, spreadPhotos } from '#lib/gallery/recap/recap.ts';
import type { RecapResponseDto } from '@immich/sdk';

const WIDTH = 1200;
const HEIGHT = 1500;
const EDGE = 60;
const GAP = 20;
const CELL = (WIDTH - 2 * EDGE - 2 * GAP) / 3;

// [column, row, span]
const CELLS = [
  [0, 0, 2],
  [2, 0, 1],
  [2, 1, 1],
  [0, 2, 1],
  [1, 2, 1],
  [2, 2, 1],
];

const loadImage = async (url: string) => {
  const image = new Image();
  // S3 in redirect mode serves the photo from the bucket's origin; without CORS it would taint the canvas
  image.crossOrigin = 'anonymous';
  image.src = url;
  await image.decode();
  return image;
};

/** The source rectangle that fills a square, like `object-fit: cover`. */
export const coverSquare = (width: number, height: number) => {
  const side = Math.min(width, height);
  return { x: (width - side) / 2, y: (height - side) / 2, side };
};

/** Draws the last page as a picture and downloads it. */
export const saveRecapPoster = async (recap: RecapResponseDto, text: { title: string; lines: string[] }) => {
  const images = await Promise.all(spreadPhotos(recap, CELLS.length).map((asset) => loadImage(recapPhotoUrl(asset))));
  const canvas = document.createElement('canvas');
  canvas.width = WIDTH;
  canvas.height = HEIGHT;
  const context = canvas.getContext('2d')!;
  context.fillStyle = '#fff';
  context.fillRect(0, 0, WIDTH, HEIGHT);

  for (const [index, image] of images.entries()) {
    const [column, row, span] = CELLS[index];
    const [x, y] = [EDGE + column * (CELL + GAP), EDGE + row * (CELL + GAP)];
    const size = span * CELL + (span - 1) * GAP;
    const source = coverSquare(image.naturalWidth, image.naturalHeight);
    context.save();
    context.beginPath();
    context.roundRect(x, y, size, size, 24);
    context.clip();
    context.drawImage(image, source.x, source.y, source.side, source.side, x, y, size, size);
    context.restore();
  }

  const family = getComputedStyle(document.body).fontFamily;
  context.fillStyle = '#171717';
  context.textBaseline = 'alphabetic';
  // supported since Safari 3; the compat data only lacks a value for newer font syntax this does not use
  // eslint-disable-next-line tscompat/tscompat
  context.font = `800 130px ${family}`;
  context.fillText(text.title, EDGE, HEIGHT - EDGE - 10, WIDTH * 0.55);
  // eslint-disable-next-line tscompat/tscompat
  context.font = `700 40px ${family}`;
  context.textAlign = 'right';
  for (const [index, line] of [...text.lines].reverse().entries()) {
    context.fillText(line, WIDTH - EDGE, HEIGHT - EDGE - 10 - index * 54, WIDTH * 0.4);
  }

  const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, 'image/jpeg', 0.92));
  if (!blob) {
    throw new Error('The browser could not encode the picture');
  }
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = `recap-${recap.year ?? 'all-time'}.jpg`;
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 10_000);
};
