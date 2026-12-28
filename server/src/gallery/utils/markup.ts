import type { Bend, Loupe, MarkupDrawing } from '@immich/native-core';
import { BadRequestException } from '@nestjs/common';
import {
  MAX_DRAWING_EDGE,
  MAX_LENSES,
  type AssetMarkupDto,
  type Markup,
  type MarkupMark,
} from 'src/gallery/dtos/markup.dto.js';
import type { ImageDimensions } from 'src/types.js';

const PNG_SIGNATURE = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
/** The signature, then the length, name and first two values of the header, which always comes first. */
const HEADER_LENGTH = 24;

/** Reads the size from the file's own header, so that a small file cannot ask for a huge picture. */
export const readPng = (name: string, base64: string, maxEdge: number): Buffer => {
  const png = Buffer.from(base64, 'base64');
  const isPng =
    png.length > HEADER_LENGTH &&
    png.subarray(0, PNG_SIGNATURE.length).equals(PNG_SIGNATURE) &&
    png.toString('latin1', 12, 16) === 'IHDR';
  if (!isPng) {
    throw new BadRequestException(`${name} must be a PNG image`);
  }
  const [width, height] = [png.readUInt32BE(16), png.readUInt32BE(20)];
  if (width < 1 || height < 1 || Math.max(width, height) > maxEdge) {
    throw new BadRequestException(`${name} must be at most ${maxEdge} pixels wide and high`);
  }
  return png;
};

const readDrawing = (name: 'highlight' | 'ink', base64: string | undefined): Buffer | null =>
  base64 ? readPng(name, base64, MAX_DRAWING_EDGE) : null;

const isHighlighter = ({ kind }: MarkupMark) => kind === 'highlighter';

/** What a request drew, or nothing when it has no marks. */
export const readMarkup = ({ marks, highlight, ink }: AssetMarkupDto): Markup | undefined => {
  if (marks.length === 0) {
    return;
  }
  if (marks.some(({ kind, picture }) => kind === 'picture' && !picture)) {
    throw new BadRequestException('A picture needs its sticker');
  }
  const lenses = marks.filter(({ kind }) => kind === 'lens');
  if (lenses.length > MAX_LENSES || lenses.some(({ lens, points }) => !lens || points.length !== 4)) {
    throw new BadRequestException(`A lens needs its name and two eyes, and a photo has at most ${MAX_LENSES}`);
  }
  const markup = { marks, highlight: readDrawing('highlight', highlight), ink: readDrawing('ink', ink) };
  // Without its picture a mark would be stored and never seen.
  if (
    (marks.some((mark) => isHighlighter(mark)) && !markup.highlight) ||
    (marks.some((mark) => !isHighlighter(mark) && mark.kind !== 'lens') && !markup.ink) ||
    // A lens may draw in either picture, or only bend the photo.
    (!markup.highlight && !markup.ink && lenses.some(({ bends = [] }) => bends.length === 0))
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

/** What the lenses bend. Where they are comes from the client, which knows its lenses. */
const getBends = (marks: MarkupMark[]): Bend[] =>
  marks
    .filter(({ kind }) => kind === 'lens')
    .flatMap(({ bends = [] }) => bends)
    .filter(({ points }) => points.length === 4)
    .map(({ points: [x, y, edgeX, edgeY], across, down }) => ({ x, y, edgeX, edgeY, across, down }));

/** The stickers of people that are in the marks. */
export const pictureIdsOf = (marks: MarkupMark[]) => [
  ...new Set(marks.filter(({ kind }) => kind === 'picture').flatMap(({ picture }) => picture ?? [])),
];

/** `size` is that of the photo before its crop. */
export const getMarkupDrawing = (
  { marks, highlight, ink }: Markup,
  size: ImageDimensions,
  straighten: number,
): MarkupDrawing => ({
  bends: getBends(marks),
  loupes: getLoupes(marks, size),
  highlight: highlight ?? undefined,
  ink: ink ?? undefined,
  straighten,
});
