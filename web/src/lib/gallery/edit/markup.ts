import { drawLens, drawMoods, drawsHighlight, isLensId, lensBox } from '#lib/gallery/edit/lens.ts';
import { hasLensArt, loadLensArt, loadStickerPictures, stickerPicture } from '#lib/gallery/edit/mark-pictures.ts';
import { straightenZoom } from '#lib/gallery/edit/straighten.ts';
import { MarkupFont, MarkupKind, type MarkupMark } from '@immich/sdk';

/**
What the Markup tab draws, and where. A mark is kept in parts of the untouched photo, so it stays on what it points at
through every crop and turn. It is drawn in the frame: the photo as the editor shows it, straightened and mirrored but
before its quarter turns, which the page makes with CSS.
*/
export type View = {
  /** The frame, in the units it is drawn in. */
  width: number;
  height: number;
  /** How far the photo is straightened. */
  degrees: number;
  mirrorHorizontal: boolean;
  mirrorVertical: boolean;
  /** The quarter turns that come after the frame: writing is upright once they are made. */
  rotation: number;
};
export type Point = [x: number, y: number];
export type Box = { x: number; y: number; width: number; height: number };
type Context = CanvasRenderingContext2D | OffscreenCanvasRenderingContext2D;

/** `plain` is the font of the app. The others fall back to what the device has. */
export const MARKUP_FONTS: Record<MarkupFont, { family: string; weight: number }> = {
  [MarkupFont.Plain]: { family: '', weight: 600 },
  [MarkupFont.Round]: { family: "ui-rounded, 'Arial Rounded MT Bold', 'Trebuchet MS', sans-serif", weight: 700 },
  [MarkupFont.Serif]: { family: "Georgia, 'Times New Roman', serif", weight: 700 },
  [MarkupFont.Hand]: { family: "'Bradley Hand', 'Segoe Print', 'Comic Sans MS', cursive", weight: 700 },
  [MarkupFont.Typed]: { family: "'GoogleSansCode', 'Courier New', monospace", weight: 600 },
};
export const markupFont = (id: MarkupFont | undefined, size: number, appFont = 'sans-serif') => {
  const { family, weight } = MARKUP_FONTS[id ?? MarkupFont.Plain] ?? MARKUP_FONTS.plain;
  return `${weight} ${size}px ${family || appFont}`;
};
export const appFont = () => getComputedStyle(document.body).fontFamily || 'sans-serif';

/** A canvas draws with another font while the wanted one is still loading. */
export const loadMarkupFonts = (marks: MarkupMark[]) => {
  const fonts = new Set(marks.filter(({ text }) => text !== undefined).map(({ font }) => font));
  const loads = [...fonts].map((font) => document.fonts.load(markupFont(font, 20, appFont())));
  // One that can't be loaded is drawn with what its family falls back to.
  return Promise.allSettled(loads);
};

const isPictureKind = (kind: MarkupKind) => kind === MarkupKind.Picture;

/** Loads what marks are drawn with: their fonts, and the pictures of stickers and lenses. */
export const loadMarkAssets = async (marks: MarkupMark[]) => {
  await Promise.all([
    loadMarkupFonts(marks),
    loadStickerPictures(marks.flatMap(({ kind, picture }) => (isPictureKind(kind) && picture ? picture : []))),
    marks.some((mark) => isLens(mark)) && !hasLensArt() ? loadLensArt() : undefined,
  ]);
};
export const FREEHAND: MarkupKind[] = [MarkupKind.Pen, MarkupKind.Highlighter, MarkupKind.Pencil];
/** Marks between two ends, or drawn by hand: every point of them turns with the photo. The others keep their shape. */
const LINES = new Set<MarkupKind>([...FREEHAND, MarkupKind.Line, MarkupKind.Arrow]);
/** Marks with a right way up. */
const UPRIGHT = new Set<MarkupKind>([
  MarkupKind.Text,
  MarkupKind.Star,
  MarkupKind.Bubble,
  MarkupKind.Signature,
  MarkupKind.Picture,
]);
/** Marks with a middle and a size. */
export const SIZED = new Set<MarkupKind>([MarkupKind.Text, MarkupKind.Picture]);
export const FILLABLE = new Set<MarkupKind>([
  MarkupKind.Box,
  MarkupKind.Oval,
  MarkupKind.Star,
  MarkupKind.Bubble,
  MarkupKind.Text,
]);
/** How large a text or a sticker can be made. */
export const TEXT_SIZE = { min: 15, max: 600 };
/** The server takes this many numbers for one line. */
const MAX_NUMBERS = 4000;
const LINE_HEIGHT = 1.2;

const isHighlighter = ({ kind }: MarkupMark) => kind === MarkupKind.Highlighter;
export const isLens = ({ kind }: MarkupMark) => kind === MarkupKind.Lens;
/** Whether a mark needs the layer that darkens. */
export const isHighlight = (mark: MarkupMark) => isHighlighter(mark) || (isLens(mark) && drawsHighlight(mark));
/** One from a newer Gallery cannot be drawn, so saving would take it off the photo. */
export const isKnown = ({ kind, lens }: MarkupMark) =>
  Object.values(MarkupKind).includes(kind) && (kind !== MarkupKind.Lens || isLensId(lens));
export const isMagnifier = ({ kind }: MarkupMark) => kind === MarkupKind.Magnifier;

/** One emoji: a flag, a key, or a picture with its skin tone and whatever is joined to it. */
const EMOJI =
  /^(?:\p{RI}{2}|[\d#*]\u{FE0F}?\u{20E3}|\p{ExtPict}[\p{EMod}\u{FE0F}]?[\u{E0020}-\u{E007F}]*(?:\u{200D}\p{ExtPict}[\p{EMod}\u{FE0F}]?)*)$/u;
/** A sticker is a text of one emoji, so nothing that reads marks has to know stickers. */
export const isSticker = ({ kind, text = '' }: MarkupMark) => kind === MarkupKind.Text && EMOJI.test(text);

const factors = ({ width, height, degrees }: View) => {
  const zoom = straightenZoom({ width, height }, degrees);
  const angle = (degrees * Math.PI) / 180;
  return { zoom, cos: Math.cos(angle), sin: Math.sin(angle) };
};

/** Where a place of the photo is in the frame. */
export const toFrame = (view: View, u: number, v: number): Point => {
  const { width, height, mirrorHorizontal, mirrorVertical } = view;
  const { zoom, cos, sin } = factors(view);
  const [dx, dy] = [(u - 0.5) * width, (v - 0.5) * height];
  const x = (cos * dx - sin * dy) * zoom + width / 2;
  const y = (sin * dx + cos * dy) * zoom + height / 2;
  return [mirrorHorizontal ? width - x : x, mirrorVertical ? height - y : y];
};

/** The transform that draws the untouched photo, in the units of the view, in the frame. */
export const photoToFrame = (view: View): [number, number, number, number, number, number] => {
  const { width, height, mirrorHorizontal, mirrorVertical } = view;
  const { zoom, cos, sin } = factors(view);
  const [flipX, flipY] = [mirrorHorizontal ? -zoom : zoom, mirrorVertical ? -zoom : zoom];
  const [a, b, c, d] = [flipX * cos, flipY * sin, -flipX * sin, flipY * cos];
  return [a, b, c, d, (width - a * width - c * height) / 2, (height - b * width - d * height) / 2];
};

/** The transform that draws the frame on a picture of the whole untouched photo, `across` pixels wide. */
export const photoMatrix = (view: View, across: number): [number, number, number, number, number, number] => {
  const { width, height, mirrorHorizontal, mirrorVertical } = view;
  const { zoom, cos, sin } = factors(view);
  const scale = across / width;
  const [flipX, flipY] = [mirrorHorizontal ? -1 : 1, mirrorVertical ? -1 : 1];
  const [left, top] = [mirrorHorizontal ? width / 2 : -width / 2, mirrorVertical ? height / 2 : -height / 2];
  return [
    (cos / zoom) * flipX * scale,
    (-sin / zoom) * flipX * scale,
    (sin / zoom) * flipY * scale,
    (cos / zoom) * flipY * scale,
    ((cos * left + sin * top) / zoom + width / 2) * scale,
    ((cos * top - sin * left) / zoom + height / 2) * scale,
  ];
};

const round = (value: number) => Math.round(Math.min(Math.max(value, -4), 5) * 100_000) / 100_000;

/** The place of the photo that is at `x`, `y` in the frame. */
export const toPhoto = (view: View, x: number, y: number): Point => {
  const [a, b, c, d, e, f] = photoMatrix(view, view.width);
  return [round((a * x + c * y + e) / view.width), round((b * x + d * y + f) / view.height)];
};

/** A thousandth of the photo's long edge, in the frame: what a thickness is counted in. */
export const unitOf = (view: View) => (Math.max(view.width, view.height) * factors(view).zoom) / 1000;

export const pairs = (points: number[]): Point[] =>
  Array.from({ length: Math.floor(points.length / 2) }, (_, i) => [points[i * 2], points[i * 2 + 1]]);

const isQuarter = ({ rotation }: View) => rotation % 180 !== 0;

/** The points of a mark with two opposite corners, for a box in the frame. */
export const cornersFor = (view: View, { x, y, width, height }: Box): number[] => {
  const [u, v] = toPhoto(view, x + width / 2, y + height / 2);
  const { zoom } = factors(view);
  const [across, down] = [Math.abs(width) / 2 / zoom / view.width, Math.abs(height) / 2 / zoom / view.height];
  return [u - across, v - down, u + across, v + down].map((value) => round(value));
};

let measuring: OffscreenCanvasRenderingContext2D | undefined;
const setFont = (context: Context, font: string) => {
  context.font = font;
};
/** How far a text reaches from where it is drawn. The line an emoji is on has much more room under it than over it. */
const inkOf = (context: Context, text: string) => {
  const ink = context.measureText(text);
  return {
    left: ink.actualBoundingBoxLeft,
    right: ink.actualBoundingBoxRight,
    top: ink.actualBoundingBoxAscent,
    bottom: ink.actualBoundingBoxDescent,
  };
};
/** How much room a text takes, upright. */
const textSize = ({ text = '', font, width }: MarkupMark, view: View, appFont?: string): Point => {
  measuring ??= new OffscreenCanvas(1, 1).getContext('2d')!;
  const size = width * unitOf(view);
  setFont(measuring, markupFont(font, size, appFont));
  if (EMOJI.test(text)) {
    const { left, right, top, bottom } = inkOf(measuring, text);
    return [left + right, top + bottom];
  }
  const lines = text.split('\n');
  return [Math.max(...lines.map((line) => measuring!.measureText(line).width)), lines.length * size * LINE_HEIGHT];
};

/** `width` is the longer side of an uploaded sticker. */
const pictureSize = ({ picture, width }: MarkupMark, view: View): Point => {
  const { naturalWidth, naturalHeight } = stickerPicture(picture) ?? { naturalWidth: 1, naturalHeight: 1 };
  const scale = (width * unitOf(view)) / Math.max(naturalWidth, naturalHeight);
  return [naturalWidth * scale, naturalHeight * scale];
};

/** What a mark covers in the frame, without the thickness of its lines. */
export const boxOf = (mark: MarkupMark, view: View, appFont?: string): Box => {
  if (isLens(mark)) {
    return lensBox(mark, view);
  }
  const points = pairs(mark.points);
  if (LINES.has(mark.kind)) {
    const places = points.map(([u, v]) => toFrame(view, u, v));
    const [xs, ys] = [places.map(([x]) => x), places.map(([, y]) => y)];
    const [x, y] = [Math.min(...xs), Math.min(...ys)];
    return { x, y, width: Math.max(...xs) - x, height: Math.max(...ys) - y };
  }
  const [[u0, v0], [u1, v1] = [u0, v0]] = points;
  let middle = toFrame(view, (u0 + u1) / 2, (v0 + v1) / 2);
  const { zoom } = factors(view);
  let [width, height] = [Math.abs(u1 - u0) * view.width * zoom, Math.abs(v1 - v0) * view.height * zoom];
  if (SIZED.has(mark.kind)) {
    [width, height] = isPictureKind(mark.kind) ? pictureSize(mark, view) : textSize(mark, view, appFont);
    if (isQuarter(view)) {
      [width, height] = [height, width];
    }
  } else if (mark.kind === MarkupKind.Magnifier) {
    middle = toFrame(view, u0, v0);
    width = height = 2 * Math.hypot(width, height);
  }
  return { x: middle[0] - width / 2, y: middle[1] - height / 2, width, height };
};

/** Draws a smooth line through places. */
const drawTrace = (context: Context, points: Point[]) => {
  const path = new Path2D();
  path.moveTo(...points[0]);
  if (points.length === 1) {
    // A dot: a line without a length is not drawn.
    path.lineTo(points[0][0] + 0.01, points[0][1]);
  }
  for (let i = 1; i < points.length - 1; i++) {
    const [[x, y], [nextX, nextY]] = [points[i], points[i + 1]];
    path.quadraticCurveTo(x, y, (x + nextX) / 2, (y + nextY) / 2);
  }
  path.lineTo(...points.at(-1)!);
  context.stroke(path);
};

const isDark = (color: string) => {
  const value = Number.parseInt(color.slice(1), 16);
  return (value >> 16) * 0.3 + ((value >> 8) & 255) * 0.59 + (value & 255) * 0.11 < 150;
};

/** Around the middle: a shape's outline, `width` by `height`. */
const outline = (context: Context, kind: MarkupKind, width: number, height: number, line: number) => {
  const [left, top] = [-width / 2, -height / 2];
  context.beginPath();
  switch (kind) {
    case MarkupKind.Box: {
      context.roundRect(left, top, width, height, Math.min(line, width / 4, height / 4));
      break;
    }
    case MarkupKind.Oval: {
      context.ellipse(0, 0, width / 2, height / 2, 0, 0, 2 * Math.PI);
      break;
    }
    case MarkupKind.Star: {
      for (let i = 0; i < 10; i++) {
        const [reach, angle] = [i % 2 === 0 ? 0.5 : 0.21, (i * Math.PI) / 5 - Math.PI / 2];
        context.lineTo(Math.cos(angle) * reach * width, Math.sin(angle) * reach * height);
      }
      context.closePath();
      break;
    }
    case MarkupKind.Bubble: {
      const [right, bottom, corner] = [left + width, top + height * 0.8, Math.min(width, height) * 0.24];
      context.moveTo(left + corner, top);
      context.arcTo(right, top, right, bottom, corner);
      context.arcTo(right, bottom, left, bottom, corner);
      context.lineTo(left + width * 0.42, bottom);
      context.lineTo(left + width * 0.16, top + height);
      context.lineTo(left + width * 0.22, bottom);
      context.arcTo(left, bottom, left, top, corner);
      context.arcTo(left, top, right, top, corner);
      context.closePath();
      break;
    }
    // No other mark has an outline.
    default:
  }
};

const drawText = (context: Context, mark: MarkupMark, view: View, appFont?: string) => {
  const size = mark.width * unitOf(view);
  const [width, height] = textSize(mark, view, appFont);
  if (mark.filled) {
    context.beginPath();
    context.roundRect(
      -width / 2 - size * 0.35,
      -height / 2 - size * 0.1,
      width + size * 0.7,
      height + size * 0.2,
      size * 0.3,
    );
    context.fill();
    context.fillStyle = isDark(mark.color) ? '#ffffff' : '#111111';
  }
  setFont(context, markupFont(mark.font, size, appFont));
  if (isSticker(mark)) {
    const { left, right, top, bottom } = inkOf(context, mark.text!);
    context.fillText(mark.text!, (left - right) / 2, (top - bottom) / 2);
    return;
  }
  context.textAlign = 'center';
  context.textBaseline = 'middle';
  const lines = (mark.text ?? '').split('\n');
  for (const [i, line] of lines.entries()) {
    context.fillText(line, 0, (i - (lines.length - 1) / 2) * size * LINE_HEIGHT);
  }
};

const drawFreehand = (context: Context, { kind, opacity }: MarkupMark, points: Point[], line: number) => {
  if (kind !== MarkupKind.Pencil) {
    drawTrace(context, points);
    return;
  }
  // Four thin lines that wander a little apart look like graphite.
  for (let layer = 0; layer < 4; layer++) {
    context.globalAlpha = (opacity / 100) * 0.42;
    context.lineWidth = line * (0.7 - layer * 0.1);
    drawTrace(
      context,
      points.map(([x, y], i) => [
        x + Math.sin(i * 12.9 + layer * 78) * line * 0.22,
        y + Math.cos(i * 7.7 + layer * 37) * line * 0.22,
      ]),
    );
  }
};

/** `highlight` darkens what is under it, like a real highlighter, so that writing stays readable; `ink` lies on it. */
export type Layer = 'highlight' | 'ink';
/** What only darkens cannot be seen on a dark photo, so a highlighter also leaves this much of its color as ink. */
const HIGHLIGHTER_INK = 0.5;

const drawMark = (context: Context, mark: MarkupMark, view: View, layer: Layer, appFont?: string) => {
  const { kind, color, opacity, filled } = mark;
  const unit = unitOf(view);
  const line = Math.max(mark.width * unit, 0.5);
  context.save();
  context.globalAlpha = opacity / 100;
  context.strokeStyle = color;
  context.fillStyle = color;
  context.lineWidth = line;
  context.lineCap = 'round';
  context.lineJoin = 'round';

  if (LINES.has(kind)) {
    const points = pairs(mark.points).map(([u, v]) => toFrame(view, u, v));
    if (kind === MarkupKind.Highlighter) {
      // One stroke over another gets darker, as on paper.
      context.globalCompositeOperation = layer === 'highlight' ? 'multiply' : 'source-over';
      context.lineCap = points.length === 1 ? 'square' : 'butt';
    }
    if (kind === MarkupKind.Arrow && points.length > 1) {
      const [from, to] = points;
      const angle = Math.atan2(to[1] - from[1], to[0] - from[0]);
      const head = Math.max(line * 3.4, 9 * unit);
      const path = new Path2D();
      path.moveTo(...from);
      path.lineTo(...to);
      for (const side of [-0.55, 0.55]) {
        path.moveTo(...to);
        path.lineTo(to[0] - head * Math.cos(angle + side), to[1] - head * Math.sin(angle + side));
      }
      context.stroke(path);
    } else {
      drawFreehand(context, mark, points, line);
    }
    context.restore();
    return;
  }

  const box = boxOf(mark, view, appFont);
  let { width, height } = box;
  context.translate(box.x + width / 2, box.y + height / 2);
  if (UPRIGHT.has(kind)) {
    context.rotate((-view.rotation * Math.PI) / 180);
    if (isQuarter(view)) {
      [width, height] = [height, width];
    }
  }
  switch (kind) {
    case MarkupKind.Text: {
      drawText(context, mark, view, appFont);
      break;
    }
    case MarkupKind.Picture: {
      const image = stickerPicture(mark.picture);
      if (image) {
        context.drawImage(image, -width / 2, -height / 2, width, height);
      }
      break;
    }
    case MarkupKind.Magnifier: {
      // Only its ring: what it shows is worked out from the pixels of the photo.
      context.beginPath();
      context.arc(0, 0, width / 2, 0, 2 * Math.PI);
      context.stroke();
      break;
    }
    case MarkupKind.Signature: {
      for (const stroke of mark.strokes ?? []) {
        drawTrace(
          context,
          pairs(stroke).map(([x, y]) => [(x - 0.5) * width, (y - 0.5) * height]),
        );
      }
      break;
    }
    default: {
      outline(context, kind, width, height, line);
      if (filled) {
        context.fill();
      }
      context.stroke();
    }
  }
  context.restore();
};

/** Draws one layer of the marks, in the units of the frame. The context's own transform decides where that goes. */
export const drawMarks = (context: Context, marks: MarkupMark[], view: View, layer: Layer, appFont?: string) => {
  drawMoods(context, marks, view, layer);
  for (const mark of marks) {
    if (isLens(mark)) {
      drawLens(context, mark, view, layer);
    } else if (!isHighlighter(mark)) {
      if (layer === 'ink') {
        drawMark(context, mark, view, layer, appFont);
      }
    } else if (layer === 'highlight') {
      drawMark(context, mark, view, layer, appFont);
    } else {
      drawMark(context, { ...mark, opacity: mark.opacity * HIGHLIGHTER_INK }, view, layer, appFont);
    }
  }
};

/** Whether `x`, `y` in the frame is on a mark, or nearer to it than `slack`. */
const isOn = (mark: MarkupMark, x: number, y: number, view: View, slack: number, appFont?: string) => {
  if (!LINES.has(mark.kind)) {
    const box = boxOf(mark, view, appFont);
    return x > box.x - slack && x < box.x + box.width + slack && y > box.y - slack && y < box.y + box.height + slack;
  }
  const reach = (mark.width * unitOf(view)) / 2 + slack;
  const points = pairs(mark.points).map(([u, v]) => toFrame(view, u, v));
  return points.some(([fromX, fromY], i) => {
    const [toX, toY] = points[i + 1] ?? points[i];
    const length = (toX - fromX) ** 2 + (toY - fromY) ** 2;
    const along = length === 0 ? 0 : ((x - fromX) * (toX - fromX) + (y - fromY) * (toY - fromY)) / length;
    const near = Math.min(Math.max(along, 0), 1);
    return Math.hypot(fromX + near * (toX - fromX) - x, fromY + near * (toY - fromY) - y) < reach;
  });
};

/** The highest mark at a place of the frame, or -1. Lenses are changed by themselves, or they would be over all others. */
export const markAt = (
  marks: MarkupMark[],
  x: number,
  y: number,
  view: View,
  slack: number,
  { font, isLenses = false }: { font?: string; isLenses?: boolean } = {},
) => marks.findLastIndex((mark) => isLens(mark) === isLenses && isOn(mark, x, y, view, slack, font));

/** Adds a place to a line. One that has all the places it may have keeps every other of them. */
export const extend = (points: number[], place: Point): number[] => {
  const kept =
    points.length + 2 > MAX_NUMBERS
      ? pairs(points)
          .filter((_, i) => i % 2 === 0)
          .flat()
      : points;
  return [...kept, ...place];
};

/** The neat shape that a line drawn by hand looks like, in the frame. Nothing when it looks like none. */
export const neaten = (points: Point[]): { kind: MarkupKind; from: Point; to: Point } | undefined => {
  const [start, end] = [points[0], points.at(-1)!];
  const [xs, ys] = [points.map(([x]) => x), points.map(([, y]) => y)];
  const [left, top, right, bottom] = [Math.min(...xs), Math.min(...ys), Math.max(...xs), Math.max(...ys)];
  const size = Math.hypot(right - left, bottom - top);
  const distance = (a: Point, b: Point) => Math.hypot(a[0] - b[0], a[1] - b[1]);
  if (points.length < 3 || size < 24) {
    return;
  }

  if (distance(start, end) < size * 0.25) {
    let area = 0;
    for (const [i, [x, y]] of points.entries()) {
      const [nextX, nextY] = points[(i + 1) % points.length];
      area += x * nextY - nextX * y;
    }
    const share = Math.abs(area / 2) / ((right - left) * (bottom - top) || 1);
    // Something that folds back on itself, like a crossed out word, is no shape.
    if (share < 0.5) {
      return;
    }
    // A circle fills 79% of the box around it.
    return { kind: share > 0.87 ? MarkupKind.Box : MarkupKind.Oval, from: [left, top], to: [right, bottom] };
  }

  let tip = 0;
  for (const [i, point] of points.entries()) {
    if (distance(start, point) > distance(start, points[tip])) {
      tip = i;
    }
  }
  const [far, length] = [points[tip], distance(start, points[tip])];
  const strays = points
    .slice(0, tip)
    .some(
      ([x, y]) =>
        Math.abs((far[0] - start[0]) * (start[1] - y) - (start[0] - x) * (far[1] - start[1])) / length > length * 0.12,
    );
  if (strays) {
    return;
  }
  // The head of an arrow goes back from its tip.
  const hasHead = tip < points.length - 1 && distance(far, end) > size * 0.05;
  return { kind: hasHead ? MarkupKind.Arrow : MarkupKind.Line, from: start, to: far };
};
