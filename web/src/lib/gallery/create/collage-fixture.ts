// Calls the collage's geometry by the names and in the shapes of gallery-android/fixtures/collage/collage.json, as the
// runners of the two native apps do.
import {
  arrange,
  cropFor,
  dragView,
  getFrames,
  getLines,
  suggestLayout,
  titleBox,
  type Box,
  type Frame,
  type Page,
  type Size,
} from './collage.ts';

type Pair = [number, number];
type FrameInput = { box: [number, number, number, number]; turn?: number };
type Input = {
  layout: string;
  count: number;
  page: Page;
  ratio: number;
  photo: Pair;
  photos: Pair[];
  frame: FrameInput;
  view: [number, number, number];
  by: Pair;
};

// Never -0, which is another number than the 0 in the file.
const thousandths = (value: number) => Math.round(value * 1000) + 0;
const millionths = (value: number) => Math.round(value * 1_000_000);
const toSize = ([width, height]: Pair): Size => ({ width, height });
const toFrame = ({ box: [x, y, width, height], turn }: FrameInput): Frame => ({ x, y, width, height, turn });
const boxOf = ({ x, y, width, height }: Box) => [x, y, width, height].map((value) => thousandths(value));
const frameOf = (frame: Frame) => ({
  box: boxOf(frame),
  ...(frame.turn && { turn: frame.turn }),
  ...(frame.isRound && { isRound: true }),
  ...(frame.isSquare && { isSquare: true }),
  ...(frame.outline && { outline: frame.outline.map(({ x, y }) => [thousandths(x), thousandths(y)]) }),
  ...(frame.rim && { rim: thousandths(frame.rim) }),
  ...(frame.paper && { paper: [thousandths(frame.paper.edge), thousandths(frame.paper.bottom)] }),
});

export const run = (fn: string, input: unknown): unknown => {
  const { layout, count, page, ratio, photo, photos, frame, view, by } = input as Input;
  const toView = () => ({ x: view[0], y: view[1], zoom: view[2] });
  switch (fn) {
    case 'getFrames': {
      return getFrames(layout, count, page).map((frame) => frameOf(frame));
    }
    case 'titleBox': {
      return boxOf(titleBox(page ?? { ratio, gap: 0, hasTitle: true }));
    }
    case 'getLines': {
      return getLines(layout, count, page).map(({ id, axis, at, start, min, max, length, box }) => ({
        id,
        axis,
        parts: [at, start, min, max].map((value) => millionths(value)),
        length: thousandths(length),
        box: boxOf(box),
      }));
    }
    case 'cropFor': {
      return boxOf(cropFor(toSize(photo), toFrame(frame), toView()));
    }
    case 'dragView': {
      const { x, y, zoom } = dragView(toSize(photo), toFrame(frame), toView(), { x: by[0], y: by[1] });
      return [x, y, zoom].map((value) => millionths(value));
    }
    case 'arrange': {
      return arrange(
        photos.map((photo) => toSize(photo)),
        getFrames(layout, photos.length, page),
      ).order;
    }
    case 'suggestLayout': {
      const { layoutId, order } = suggestLayout(
        photos.map((photo) => toSize(photo)),
        page,
      );
      return { layout: layoutId, order };
    }
    default: {
      throw new Error(`The collage has no function ${fn}`);
    }
  }
};
