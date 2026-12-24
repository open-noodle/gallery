import {
  PAGE_WIDTH,
  cropFor,
  getFrames,
  pageHeight,
  titleBox,
  type Frame,
  type Page,
  type Size,
  type View,
} from '#lib/gallery/create/collage.ts';

export type CollageDesign = {
  layoutId: string;
  ratio: number;
  gap: number;
  /** Corner radius, in units of the page. */
  corners: number;
  background: string;
  title: string;
};
export type CollageImage = HTMLImageElement | HTMLCanvasElement;
export type CollagePhoto = { image?: CollageImage; view: View };

const sizeOf = (image: CollageImage): Size =>
  image instanceof HTMLCanvasElement
    ? { width: image.width, height: image.height }
    : { width: image.naturalWidth, height: image.naturalHeight };

export const pageOf = ({ ratio, gap, title }: CollageDesign): Page => ({ ratio, gap, hasTitle: !!title.trim() });

/** Black or white, whichever can be read on the background. */
export const inkOn = (background: string) => {
  const [red, green, blue] = [1, 3, 5].map((start) => Number.parseInt(background.slice(start, start + 2), 16));
  return red * 0.299 + green * 0.587 + blue * 0.114 > 140 ? '#18191c' : '#ffffff';
};

/** Puts the origin at the middle of a frame, turned with it. */
const moveTo = (context: CanvasRenderingContext2D, { x, y, width, height, turn = 0 }: Frame) => {
  context.translate(x + width / 2, y + height / 2);
  context.rotate((turn * Math.PI) / 180);
};

const drawPaper = (context: CanvasRenderingContext2D, frame: Frame) => {
  const { width, height, paper } = frame;
  if (!paper) {
    return;
  }
  // Shadows ignore the canvas's scale.
  const scale = context.canvas.width / PAGE_WIDTH;
  context.save();
  moveTo(context, frame);
  context.shadowColor = 'rgba(0, 0, 0, 0.28)';
  context.shadowBlur = 16 * scale;
  context.shadowOffsetY = 5 * scale;
  context.fillStyle = '#ffffff';
  context.fillRect(
    -width / 2 - paper.edge,
    -height / 2 - paper.edge,
    width + 2 * paper.edge,
    height + paper.edge + paper.bottom,
  );
  context.restore();
};

const drawPhoto = (context: CanvasRenderingContext2D, frame: Frame, corners: number, { image, view }: CollagePhoto) => {
  const { width, height, isRound, isSquare } = frame;
  context.save();
  moveTo(context, frame);
  const outline = new Path2D();
  if (isRound) {
    outline.arc(0, 0, width / 2, 0, 2 * Math.PI);
  } else {
    outline.roundRect(-width / 2, -height / 2, width, height, isSquare ? 0 : Math.min(corners, width / 2, height / 2));
  }
  context.clip(outline);
  if (image) {
    const crop = cropFor(sizeOf(image), frame, view);
    context.drawImage(image, crop.x, crop.y, crop.width, crop.height, -width / 2, -height / 2, width, height);
  } else {
    context.fillStyle = 'rgba(128, 128, 128, 0.3)';
    context.fill(outline);
  }
  context.restore();
};

const drawTitle = (context: CanvasRenderingContext2D, design: CollageDesign, font: string) => {
  const box = titleBox(pageOf(design));
  let size = 60;
  do {
    // eslint-disable-next-line tscompat/tscompat -- Safari lacks only the system font keywords
    context.font = `600 ${size}px ${font}`;
    size -= 2;
  } while (size > 18 && context.measureText(design.title.trim()).width > box.width);
  context.fillStyle = inkOn(design.background);
  context.textAlign = 'center';
  context.textBaseline = 'middle';
  context.fillText(design.title.trim(), box.x + box.width / 2, box.y + box.height / 2, box.width);
};

/** Draws the whole collage, `width` pixels wide. */
export const drawCollage = (
  canvas: HTMLCanvasElement,
  design: CollageDesign,
  photos: CollagePhoto[],
  { width, font }: { width: number; font: string },
) => {
  const page = pageOf(design);
  canvas.width = Math.round(width);
  canvas.height = Math.round(width / design.ratio);
  const context = canvas.getContext('2d')!;
  const scale = canvas.width / PAGE_WIDTH;
  context.scale(scale, scale);
  // eslint-disable-next-line tscompat/tscompat -- browsers without it draw the same collage a little softer
  context.imageSmoothingQuality = 'high';
  context.fillStyle = design.background;
  context.fillRect(0, 0, PAGE_WIDTH, pageHeight(page) + 1);
  const frames = getFrames(design.layoutId, photos.length, page);
  // All paper first: a strip's lies under several photos.
  for (const frame of frames) {
    drawPaper(context, frame);
  }
  for (const [index, frame] of frames.entries()) {
    drawPhoto(context, frame, design.corners, photos[index]);
  }
  if (page.hasTitle) {
    drawTitle(context, design, font);
  }
};

/** Pixels of the saved photo's longer side: sharp in print, and within what a phone's browser can draw. */
const SAVED_SIDE = 3200;
export const savedWidth = (ratio: number) => (ratio >= 1 ? SAVED_SIDE : SAVED_SIDE * ratio);

export const toJpeg = (canvas: HTMLCanvasElement) =>
  new Promise<Blob>((resolve, reject) =>
    canvas.toBlob((blob) => (blob ? resolve(blob) : reject(new Error('The collage is empty'))), 'image/jpeg', 0.92),
  );
