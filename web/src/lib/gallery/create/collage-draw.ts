import { drawWithLook, type Look } from '#lib/gallery/create/collage-looks.ts';
import {
  PAGE_WIDTH,
  TITLE_SIZE,
  cropFor,
  getFrames,
  pageHeight,
  titleBox,
  type Box,
  type Cuts,
  type Frame,
  type Page,
  type Point,
  type TitlePlace,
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
  titlePlace?: TitlePlace;
  /** The middle of a title that is anywhere, in parts of the page. */
  titleAt?: Point;
  titleSize?: number;
  titleFont?: TitleFont;
  /** Whatever can be read there when there is none. */
  titleColor?: string;
  cuts?: Cuts;
};
export type CollagePhoto = { image?: HTMLImageElement; view: View; look?: Look };

/** `plain` is the font of the app. The others fall back to what the device has. */
export const TITLE_FONTS = {
  plain: { family: '', weight: 600 },
  serif: { family: "Georgia, 'Times New Roman', serif", weight: 700 },
  hand: { family: "'Bradley Hand', 'Segoe Print', 'Comic Sans MS', cursive", weight: 700 },
  typed: { family: "'GoogleSansCode', 'Courier New', monospace", weight: 600 },
} as const;
export type TitleFont = keyof typeof TITLE_FONTS;

export const titleFont = (id: TitleFont | undefined, size: number, appFont: string) => {
  const { family, weight } = TITLE_FONTS[id ?? 'plain'];
  return `${weight} ${size}px ${family || appFont}`;
};

export const TITLE_START: Point = { x: 0.5, y: 0.82 };

export const pageOf = ({ ratio, gap, title, titlePlace, titleSize, cuts }: CollageDesign): Page => ({
  ratio,
  gap,
  hasTitle: !!title.trim(),
  ...(titlePlace && { titlePlace }),
  ...(titleSize && { titleSize }),
  ...(cuts && { cuts }),
});

const isLight = (color: string) => {
  const [red, green, blue] = [1, 3, 5].map((start) => Number.parseInt(color.slice(start, start + 2), 16));
  return red * 0.299 + green * 0.587 + blue * 0.114 > 140;
};

/** Black or white, whichever can be read on the background. */
export const inkOn = (background: string) => (isLight(background) ? '#18191c' : '#ffffff');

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

const outlineOf = ({ x, y, width, height, isRound, isSquare, outline }: Frame, corners: number) => {
  const path = new Path2D();
  if (outline) {
    const [middleX, middleY] = [x + width / 2, y + height / 2];
    for (const point of outline) {
      path.lineTo(point.x - middleX, point.y - middleY);
    }
    path.closePath();
  } else if (isRound) {
    path.arc(0, 0, width / 2, 0, 2 * Math.PI);
  } else {
    path.roundRect(-width / 2, -height / 2, width, height, isSquare ? 0 : Math.min(corners, width / 2, height / 2));
  }
  return path;
};

const drawRim = (context: CanvasRenderingContext2D, frame: Frame, background: string) => {
  if (!frame.rim) {
    return;
  }
  context.save();
  moveTo(context, frame);
  context.fillStyle = background;
  context.beginPath();
  context.arc(0, 0, frame.width / 2 + frame.rim, 0, 2 * Math.PI);
  context.fill();
  context.restore();
};

const drawPhoto = (
  context: CanvasRenderingContext2D,
  frame: Frame,
  corners: number,
  { image, view, look }: CollagePhoto,
) => {
  const { width, height } = frame;
  context.save();
  moveTo(context, frame);
  const outline = outlineOf(frame, corners);
  context.clip(outline);
  if (image) {
    const crop = cropFor({ width: image.naturalWidth, height: image.naturalHeight }, frame, view);
    if (look) {
      const scale = context.canvas.width / PAGE_WIDTH;
      const picture = drawWithLook(image, crop, { width: width * scale, height: height * scale }, look);
      context.drawImage(picture, -width / 2, -height / 2, width, height);
    } else {
      context.drawImage(image, crop.x, crop.y, crop.width, crop.height, -width / 2, -height / 2, width, height);
    }
  } else {
    context.fillStyle = 'rgba(128, 128, 128, 0.3)';
    context.fill(outline);
  }
  context.restore();
};

/** Draws the title and returns where it is, in units of the page. */
const drawTitle = (context: CanvasRenderingContext2D, design: CollageDesign, font: string): Box => {
  const page = pageOf(design);
  const text = design.title.trim();
  const isFree = design.titlePlace === 'free';
  const box = titleBox(page);
  const at = design.titleAt ?? TITLE_START;
  const middle = isFree
    ? { x: at.x * PAGE_WIDTH, y: at.y * pageHeight(page) }
    : { x: box.x + box.width / 2, y: box.y + box.height / 2 };
  let size = design.titleSize ?? TITLE_SIZE.start;
  if (!isFree) {
    // Its band is not as high as the largest letters on a low page.
    size = Math.min(size, (box.height * 2) / 3);
  }
  context.save();
  // eslint-disable-next-line tscompat/tscompat -- Safari lacks only the system font keywords
  context.font = titleFont(design.titleFont, size, font);
  const wide = context.measureText(text).width;
  if (wide > box.width) {
    size *= box.width / wide;
    // eslint-disable-next-line tscompat/tscompat -- as above
    context.font = titleFont(design.titleFont, size, font);
  }
  const color = design.titleColor ?? (isFree ? '#ffffff' : inkOn(design.background));
  if (isFree && isLight(color)) {
    // Light letters have to be readable on a light photo. Shadows ignore the canvas's scale.
    const scale = context.canvas.width / PAGE_WIDTH;
    context.shadowColor = 'rgba(0, 0, 0, 0.55)';
    context.shadowBlur = size * 0.25 * scale;
    context.shadowOffsetY = size * 0.03 * scale;
  }
  context.fillStyle = color;
  context.textAlign = 'center';
  context.textBaseline = 'middle';
  context.fillText(text, middle.x, middle.y);
  context.restore();
  const width = Math.min(wide, box.width);
  return { x: middle.x - width / 2, y: middle.y - size * 0.65, width, height: size * 1.3 };
};

/** Draws the whole collage, `width` pixels wide, and returns where its title is. */
export const drawCollage = (
  canvas: HTMLCanvasElement,
  design: CollageDesign,
  photos: CollagePhoto[],
  { width, font }: { width: number; font: string },
): Box | undefined => {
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
    drawRim(context, frame, design.background);
    drawPhoto(context, frame, design.corners, photos[index]);
  }
  return page.hasTitle ? drawTitle(context, design, font) : undefined;
};

/** Pixels of the saved photo's longer side: sharp in print, and within what a phone's browser can draw. */
const SAVED_SIDE = 3200;
export const savedWidth = (ratio: number) => (ratio >= 1 ? SAVED_SIDE : SAVED_SIDE * ratio);

export const toJpeg = (canvas: HTMLCanvasElement) =>
  new Promise<Blob>((resolve, reject) =>
    canvas.toBlob((blob) => (blob ? resolve(blob) : reject(new Error('The collage is empty'))), 'image/jpeg', 0.92),
  );
