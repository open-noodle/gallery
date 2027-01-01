// Calls Markup's geometry by the names and in the shapes of gallery-android/fixtures/markup/markup.json, as the runners of
// the two native apps do.
import { loupesOf, magnify } from '#lib/gallery/edit/magnify.ts';
import {
  boxOf,
  cornersFor,
  freePlace,
  markAt,
  neaten,
  photoMatrix,
  toFrame,
  toPhoto,
  unitOf,
  type Point,
  type View,
} from '#lib/gallery/edit/markup.ts';
import type { MarkupMark } from '@immich/sdk';

/** Width, height, degrees straightened, mirrored left to right, mirrored top to bottom, rotation. */
type ViewInput = [number, number, number, boolean, boolean, number];
type MarkInput = { kind: MarkupMark['kind']; points: number[]; width?: number };
type Input = {
  view: ViewInput;
  places: Point[];
  across: number;
  box: [number, number, number, number];
  mark: MarkInput;
  marks: MarkInput[];
  slack: number;
  points: Point[];
  size: Point;
  photo: { width: number; height: number; colors: number[] };
  loupes: [number, number, number][];
  degrees: number;
};

// Never -0, which is another number than the 0 in the file.
const thousandths = (value: number) => Math.round(value * 1000) + 0;
const millionths = (value: number) => Math.round(value * 1_000_000) + 0;
/** What `toPhoto` rounds to. */
const places = (value: number) => Math.round(value * 100_000) + 0;
const toView = ([width, height, degrees, mirrorHorizontal, mirrorVertical, rotation]: ViewInput): View => ({
  width,
  height,
  degrees,
  mirrorHorizontal,
  mirrorVertical,
  rotation,
});
const toMark = ({ kind, points, width = 10 }: MarkInput): MarkupMark => ({
  kind,
  points,
  width,
  color: '#e5383b',
  opacity: 100,
});

export const run = (fn: string, input: unknown): unknown => {
  const all = input as Input;
  const view = () => toView(all.view);
  switch (fn) {
    case 'toFrame': {
      return all.places.map(([u, v]) => toFrame(view(), u, v).map((value) => thousandths(value)));
    }
    case 'toPhoto': {
      return all.places.map(([x, y]) => toPhoto(view(), x, y).map((value) => places(value)));
    }
    case 'photoMatrix': {
      return photoMatrix(view(), all.across).map((value) => millionths(value));
    }
    case 'unitOf': {
      return millionths(unitOf(view()));
    }
    case 'cornersFor': {
      const [x, y, width, height] = all.box;
      return cornersFor(view(), { x, y, width, height }).map((value) => places(value));
    }
    case 'boxOf': {
      const { x, y, width, height } = boxOf(toMark(all.mark), view());
      return [x, y, width, height].map((value) => thousandths(value));
    }
    case 'markAt': {
      const marks = all.marks.map((mark) => toMark(mark));
      return all.places.map(([x, y]) => markAt(marks, x, y, view(), all.slack));
    }
    case 'freePlace': {
      const [x, y, width, height] = all.box;
      const marks = all.marks.map((mark) => toMark(mark));
      return freePlace(marks, view(), { x, y, width, height }).map((value) => thousandths(value));
    }
    case 'neaten': {
      const shape = neaten(all.points);
      return shape ? { kind: shape.kind, from: shape.from, to: shape.to } : null;
    }
    case 'loupeOf': {
      const [loupe] = loupesOf([toMark(all.mark)], { width: all.size[0], height: all.size[1] });
      return [loupe.x, loupe.y, loupe.radius].map((value) => millionths(value));
    }
    case 'magnify': {
      const { width, colors } = all.photo;
      const data = new Uint8ClampedArray((colors.length / 3) * 4).fill(255);
      for (const [i, value] of colors.entries()) {
        data[Math.floor(i / 3) * 4 + (i % 3)] = value;
      }
      magnify(
        data,
        width,
        all.loupes.map(([x, y, radius]) => ({ x, y, radius })),
        all.degrees,
      );
      return [...data].filter((_, i) => i % 4 !== 3);
    }
    default: {
      throw new Error(`No such function: ${fn}`);
    }
  }
};
