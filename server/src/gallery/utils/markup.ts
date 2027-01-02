import type { Loupe, MarkupDrawing } from '@immich/native-core';
import { BadRequestException } from '@nestjs/common';
import { MAX_DRAWING_EDGE, type AssetMarkupDto, type Markup, type MarkupMark } from 'src/gallery/dtos/markup.dto.js';
import type { ImageDimensions } from 'src/types.js';

const PNG_SIGNATURE = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
/** The signature, then the length, name and first two values of the header, which always comes first. */
const HEADER_LENGTH = 24;

/** Reads the size from the file's own header, so that a small file cannot ask for a huge picture. */
const readDrawing = (name: 'highlight' | 'ink', base64: string | undefined): Buffer | null => {
  if (!base64) {
    return null;
  }
  const png = Buffer.from(base64, 'base64');
  const isPng =
    png.length > HEADER_LENGTH &&
    png.subarray(0, PNG_SIGNATURE.length).equals(PNG_SIGNATURE) &&
    png.toString('latin1', 12, 16) === 'IHDR';
  if (!isPng) {
    throw new BadRequestException(`${name} must be a PNG image`);
  }
  const [width, height] = [png.readUInt32BE(16), png.readUInt32BE(20)];
  if (width < 1 || height < 1 || Math.max(width, height) > MAX_DRAWING_EDGE) {
    throw new BadRequestException(`${name} must be at most ${MAX_DRAWING_EDGE} pixels wide and high`);
  }
  return png;
};

const isHighlighter = ({ kind }: MarkupMark) => kind === 'highlighter';

/** What a request drew, or nothing when it has no marks. */
export const readMarkup = ({ marks, highlight, ink }: AssetMarkupDto): Markup | undefined => {
  if (marks.length === 0) {
    return;
  }
  const markup = { marks, highlight: readDrawing('highlight', highlight), ink: readDrawing('ink', ink) };
  // Without its picture a mark would be stored and never seen.
  if (
    (marks.some((mark) => isHighlighter(mark)) && !markup.highlight) ||
    (marks.some((mark) => !isHighlighter(mark)) && !markup.ink)
  ) {
    throw new BadRequestException('The marks need the picture they are drawn in');
  }
  return markup;
};

/** Where the magnifiers are: the server draws what they show, because that is the photo itself. */
const getLoupes = (marks: MarkupMark[], { width, height }: ImageDimensions): Loupe[] =>
  marks
    .filter(({ kind, points }) => kind === 'magnifier' && points.length >= 4)
    .map(({ points: [x, y, edgeX, edgeY] }) => ({
      x,
      y,
      radius: Math.hypot((edgeX - x) * width, (edgeY - y) * height) / Math.max(width, height),
    }));

/** `size` is that of the photo before its crop. */
export const getMarkupDrawing = (
  { marks, highlight, ink }: Markup,
  size: ImageDimensions,
  straighten: number,
): MarkupDrawing => ({
  loupes: getLoupes(marks, size),
  highlight: highlight ?? undefined,
  ink: ink ?? undefined,
  straighten,
});
