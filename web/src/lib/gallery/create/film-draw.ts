import { FILM_SIZES, fillsFrame, lightAt, linesOf, shotsAt, titleAt, type Size } from '#lib/gallery/create/film.ts';
import type { FilmShape } from '@immich/sdk';

const cover = (from: Size, to: Size) => {
  const scale = Math.max(to.width / from.width, to.height / from.height);
  return { width: from.width * scale, height: from.height * scale };
};
const contain = (from: Size, to: Size) => {
  const scale = Math.min(to.width / from.width, to.height / from.height);
  return { width: from.width * scale, height: from.height * scale };
};
const drawMiddle = (context: CanvasRenderingContext2D, image: CanvasImageSource, to: Size, frame: Size) =>
  context.drawImage(image, (frame.width - to.width) / 2, (frame.height - to.height) / 2, to.width, to.height);

const newCanvas = ({ width, height }: Size) => {
  const canvas = document.createElement('canvas');
  canvas.width = Math.round(width);
  canvas.height = Math.round(height);
  return { canvas, context: canvas.getContext('2d')! };
};

/** One photo in the frame of the film, before it moves. */
export const drawFrame = (image: HTMLImageElement, size: Size) => {
  const photo = { width: image.naturalWidth, height: image.naturalHeight };
  const { canvas, context } = newCanvas(size);
  if (fillsFrame(photo, size)) {
    drawMiddle(context, image, cover(photo, size), size);
    return canvas;
  }
  // A tiny copy made large again is blurred. Safari has no blur for a canvas.
  let small = newCanvas({ width: size.width / 8, height: size.height / 8 });
  drawMiddle(small.context, image, cover(photo, small.canvas), small.canvas);
  for (const side of [24, 12]) {
    const smaller = newCanvas({ width: side, height: (side * size.height) / size.width });
    smaller.context.drawImage(small.canvas, 0, 0, smaller.canvas.width, smaller.canvas.height);
    small = smaller;
  }
  context.drawImage(small.canvas, 0, 0, size.width, size.height);
  context.fillStyle = 'rgba(0, 0, 0, 0.25)';
  context.fillRect(0, 0, size.width, size.height);
  drawMiddle(context, image, contain(photo, size), size);
  return canvas;
};

/** The title on a transparent background, in the shape of the film. */
export const drawTitle = (title: string, size: Size, font: string) => {
  const { canvas, context } = newCanvas(size);
  const width = size.width * 0.84;
  let letter = Math.min(size.width, size.height) / 8;
  let lines: string[];
  do {
    // eslint-disable-next-line tscompat/tscompat -- Safari lacks only the system font keywords
    context.font = `700 ${letter}px ${font}`;
    lines = linesOf(title, width, (text) => context.measureText(text).width);
    letter *= 0.92;
  } while (lines.length > 3 && letter > size.height / 60);
  letter /= 0.92;

  // Whatever the photo, the letters can be read.
  const shade = context.createRadialGradient(
    size.width / 2,
    size.height / 2,
    0,
    size.width / 2,
    size.height / 2,
    Math.max(size.width, size.height) / 1.6,
  );
  shade.addColorStop(0, 'rgba(0, 0, 0, 0.45)');
  shade.addColorStop(1, 'rgba(0, 0, 0, 0.15)');
  context.fillStyle = shade;
  context.fillRect(0, 0, size.width, size.height);
  context.fillStyle = '#ffffff';
  context.textAlign = 'center';
  context.textBaseline = 'middle';
  for (const [index, line] of lines.entries()) {
    const y = size.height / 2 + (index - (lines.length - 1) / 2) * letter * 1.2;
    context.fillText(line, size.width / 2, y, width);
  }
  return canvas;
};

export const titlePicture = (title: string, shape: FilmShape, font: string) =>
  new Promise<Blob>((resolve, reject) =>
    drawTitle(title, FILM_SIZES[shape], font).toBlob((blob) =>
      blob ? resolve(blob) : reject(new Error('The title is empty')),
    ),
  );

export type FilmScene = { frames: (HTMLCanvasElement | undefined)[]; title?: HTMLCanvasElement; hold: number };

/** The film as it looks at `time`. */
export const drawFilm = (canvas: HTMLCanvasElement, { frames, title, hold }: FilmScene, time: number) => {
  const context = canvas.getContext('2d')!;
  const film = { count: frames.length, hold };
  context.globalAlpha = 1;
  context.fillStyle = '#000000';
  context.fillRect(0, 0, canvas.width, canvas.height);
  for (const { index, zoom, opacity } of shotsAt(time, film)) {
    const frame = frames[index];
    if (!frame) {
      continue;
    }
    context.globalAlpha = opacity;
    drawMiddle(context, frame, { width: canvas.width * zoom, height: canvas.height * zoom }, canvas);
  }
  if (title) {
    context.globalAlpha = titleAt(time, film);
    context.drawImage(title, 0, 0, canvas.width, canvas.height);
  }
  context.globalAlpha = 1 - lightAt(time, film);
  context.fillStyle = '#000000';
  context.fillRect(0, 0, canvas.width, canvas.height);
  context.globalAlpha = 1;
};
