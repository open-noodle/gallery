import { magnify } from '#lib/gallery/edit/magnify.ts';
import {
  boxOf,
  cornersFor,
  drawMarks,
  extend,
  freePlace,
  markAt,
  neaten,
  photoMatrix,
  toFrame,
  toPhoto,
  type Point,
  type View,
} from '#lib/gallery/edit/markup.ts';
import { MarkupKind, type MarkupMark } from '@immich/sdk';
import cases from '../../../../../native/crates/native_core/tests/fixtures/magnify.csv?raw';

const view = (values: Partial<View> = {}): View => ({
  width: 600,
  height: 400,
  degrees: 0,
  mirrorHorizontal: false,
  mirrorVertical: false,
  rotation: 0,
  ...values,
});
const mark = (kind: MarkupKind, points: number[], values: Partial<MarkupMark> = {}): MarkupMark => ({
  kind,
  points,
  color: '#e5383b',
  width: 10,
  opacity: 100,
  ...values,
});
const VIEWS = {
  plain: view(),
  straightened: view({ degrees: 8 }),
  mirrored: view({ mirrorHorizontal: true }),
  'straightened, mirrored both ways and turned': view({
    degrees: -11,
    mirrorHorizontal: true,
    mirrorVertical: true,
    rotation: 90,
  }),
};

describe('magnify', () => {
  const rows = cases
    .split('\n')
    .filter((line) => line && !line.startsWith('#'))
    .map((line) => line.split(','));
  const pixels = (text: string) => {
    const bands = text.split(' ').map(Number);
    const data = new Uint8ClampedArray((bands.length / 3) * 4).fill(255);
    for (const [i, value] of bands.entries()) {
      data[Math.floor(i / 3) * 4 + (i % 3)] = value;
    }
    return data;
  };
  const [[, width, , photo], ...expected] = rows;

  it.each(expected)('draws "%s" as the server does', (_, degrees, places, result) => {
    const numbers = places ? places.split(' ').map(Number) : [];
    const loupes = Array.from({ length: numbers.length / 3 }, (_, i) => {
      const [x, y, radius] = numbers.slice(i * 3, i * 3 + 3);
      return { x, y, radius };
    });
    const data = pixels(photo);

    magnify(data, Number(width), loupes, Number(degrees));

    const wanted = pixels(result);
    expect(Math.max(...data.map((value, i) => Math.abs(value - wanted[i])))).toBeLessThanOrEqual(1);
  });
});

describe('the place of a mark', () => {
  it.each(Object.entries(VIEWS))('comes back from the frame as it went in: %s', (_, view) => {
    for (const [u, v] of [
      [0.5, 0.5],
      [0.1, 0.9],
      [0.8, 0.25],
    ]) {
      const [x, y] = toPhoto(view, ...toFrame(view, u, v));
      expect(x).toBeCloseTo(u, 4);
      expect(y).toBeCloseTo(v, 4);
    }
  });

  it.each(Object.entries(VIEWS))('is where it is drawn on the untouched photo: %s', (_, view) => {
    const [a, b, c, d, e, f] = photoMatrix(view, 1200);
    const [x, y] = toFrame(view, 0.3, 0.7);
    expect(a * x + c * y + e).toBeCloseTo(0.3 * 1200, 1);
    expect(b * x + d * y + f).toBeCloseTo(0.7 * 800, 1);
  });

  it.each(Object.entries(VIEWS))('keeps the box that was drawn: %s', (_, view) => {
    const box = { x: 150, y: 90, width: 220, height: 130 };
    const drawn = boxOf(mark(MarkupKind.Box, cornersFor(view, box)), view);
    for (const key of ['x', 'y', 'width', 'height'] as const) {
      expect(Math.abs(drawn[key] - box[key])).toBeLessThan(0.1);
    }
  });
});

describe('markAt', () => {
  const marks = [
    mark(MarkupKind.Pen, [0.1, 0.5, 0.9, 0.5]),
    mark(MarkupKind.Box, [0.4, 0.4, 0.6, 0.6]),
    mark(MarkupKind.Magnifier, [0.8, 0.2, 0.85, 0.2]),
  ];

  it.each([
    ['the line', 100, 200, 0],
    ['near the line', 100, 210, 0],
    ['the box, which lies over the line', 300, 200, 1],
    ['the magnifier', 480, 60, 2],
    ['nothing', 100, 350, -1],
  ])('finds %s', (_, x, y, index) => {
    expect(markAt(marks, x, y, view(), 8)).toBe(index);
  });
});

describe('extend', () => {
  it('thins out a line that has all the places it may have', () => {
    let points = [0, 0];
    for (let i = 1; i <= 5000; i++) {
      points = extend(points, [i / 5000, 0]);
      expect(points.length).toBeLessThanOrEqual(4000);
    }
    expect(points.slice(0, 2)).toEqual([0, 0]);
    expect(points.slice(-2)).toEqual([1, 0]);
  });
});

describe('neaten', () => {
  const along = (from: Point, to: Point, wobble = 0): Point[] =>
    Array.from({ length: 21 }, (_, i) => [
      from[0] + ((to[0] - from[0]) * i) / 20 + Math.sin(i) * wobble,
      from[1] + ((to[1] - from[1]) * i) / 20 + Math.cos(i) * wobble,
    ]);
  const round = Array.from({ length: 41 }, (_, i): Point => {
    const angle = (i / 40) * 2 * Math.PI;
    return [200 + 80 * Math.cos(angle), 200 + 60 * Math.sin(angle)];
  });
  const square = [
    ...along([100, 100], [250, 102], 1),
    ...along([250, 100], [248, 200], 1),
    ...along([250, 200], [100, 199], 1),
    ...along([100, 200], [101, 104], 1),
  ];
  const zigzag: Point[] = Array.from({ length: 30 }, (_, i) => [100 + i * 6, i % 2 === 0 ? 100 : 170]);

  it.each<[string, Point[], MarkupKind | undefined]>([
    ['a shaky line', along([50, 50], [300, 120], 4), MarkupKind.Line],
    ['a line with a head', [...along([50, 200], [300, 200], 1), [280, 185], [270, 180]], MarkupKind.Arrow],
    ['a circle', round, MarkupKind.Oval],
    ['a square', square, MarkupKind.Box],
    ['a scribble', zigzag, undefined],
    ['a dot', along([50, 50], [55, 52]), undefined],
  ])('makes the right thing of %s', (_, points, kind) => {
    expect(neaten(points)?.kind).toBe(kind);
  });
});

describe('drawMarks', () => {
  const draw = (marks: MarkupMark[], at: View) => {
    const canvas = new OffscreenCanvas(at.width, at.height);
    const context = canvas.getContext('2d')!;
    drawMarks(context, marks, at, 'ink');
    const { data } = context.getImageData(0, 0, at.width, at.height);
    const covered: Point[] = [];
    for (let i = 3; i < data.length; i += 4) {
      if (data[i] > 60) {
        covered.push([((i - 3) / 4) % at.width, Math.floor((i - 3) / 4 / at.width)]);
      }
    }
    const [xs, ys] = [covered.map(([x]) => x), covered.map(([, y]) => y)];
    const [x, y] = [Math.min(...xs), Math.min(...ys)];
    return { count: covered.length, x, y, width: Math.max(...xs) - x, height: Math.max(...ys) - y };
  };
  const signature = { strokes: [[0, 0, 0.5, 1, 1, 0]] };
  const kinds: [MarkupKind, number[], Partial<MarkupMark>?][] = [
    [MarkupKind.Pen, [0.2, 0.2, 0.8, 0.7]],
    [MarkupKind.Highlighter, [0.2, 0.2, 0.8, 0.7]],
    [MarkupKind.Pencil, [0.2, 0.2, 0.8, 0.7]],
    [MarkupKind.Line, [0.2, 0.2, 0.8, 0.7]],
    [MarkupKind.Arrow, [0.2, 0.2, 0.8, 0.7]],
    [MarkupKind.Box, [0.2, 0.2, 0.8, 0.7]],
    [MarkupKind.Oval, [0.2, 0.2, 0.8, 0.7]],
    [MarkupKind.Star, [0.2, 0.2, 0.8, 0.7]],
    [MarkupKind.Bubble, [0.2, 0.2, 0.8, 0.7]],
    [MarkupKind.Signature, [0.2, 0.2, 0.8, 0.7], signature],
    [MarkupKind.Magnifier, [0.5, 0.5, 0.7, 0.5]],
    [MarkupKind.Text, [0.5, 0.5], { text: 'Hello\nthere', width: 120 }],
  ];

  it.each(kinds)('draws a %s inside the box that selects it', (kind, points, values) => {
    const drawn = mark(kind, points, values);
    const box = boxOf(drawn, view());
    const seen = draw([drawn], view());
    expect(seen.count).toBeGreaterThan(100);
    expect(seen.x).toBeGreaterThan(box.x - 25);
    expect(seen.y).toBeGreaterThan(box.y - 25);
    expect(seen.x + seen.width).toBeLessThan(box.x + box.width + 25);
    expect(seen.y + seen.height).toBeLessThan(box.y + box.height + 25);
  });

  it('shows a highlighter on a dark photo too, and darkens with it so that writing under it stays readable', () => {
    const line = [mark(MarkupKind.Highlighter, [0.1, 0.5, 0.9, 0.5], { color: '#ffff00', width: 60, opacity: 50 })];
    const on = (background: string) => {
      const context = new OffscreenCanvas(600, 400).getContext('2d')!;
      context.fillStyle = background;
      context.fillRect(0, 0, 600, 400);
      for (const layer of ['highlight', 'ink'] as const) {
        const canvas = new OffscreenCanvas(600, 400);
        drawMarks(canvas.getContext('2d')!, line, view(), layer);
        context.globalCompositeOperation = layer === 'highlight' ? 'multiply' : 'source-over';
        context.drawImage(canvas, 0, 0);
      }
      return [...context.getImageData(300, 200, 1, 1).data];
    };
    const [paper, night] = [on('#ffffff'), on('#101010')];
    expect(paper[0]).toBeGreaterThan(250);
    expect(paper[2]).toBeLessThan(110);
    expect(night[0]).toBeGreaterThan(60);
    expect(night[0]).toBeLessThan(110);
  });

  it('turns writing back, so that it is upright once the photo is turned', () => {
    const text = mark(MarkupKind.Text, [0.5, 0.5], { text: 'Wide words', width: 80 });
    const upright = draw([text], view());
    const turned = draw([text], view({ rotation: 90 }));
    expect(upright.width).toBeGreaterThan(upright.height * 2);
    expect(turned.height).toBeGreaterThan(turned.width * 2);
  });
});

describe('freePlace', () => {
  const region = { x: 0, y: 0, width: 600, height: 400 };
  const star = ([x, y]: Point, on: View) => {
    const [u, v] = toPhoto(on, x, y);
    return mark(MarkupKind.Star, [u - 0.1, v - 0.1, u + 0.1, v + 0.1]);
  };

  it.each(Object.entries(VIEWS))('puts nothing on what was added before: %s', (_, on) => {
    const marks: MarkupMark[] = [];
    const places: Point[] = [];
    for (let i = 0; i < 6; i++) {
      const place = freePlace(marks, on, region);
      for (const other of places) {
        expect(Math.hypot(place[0] - other[0], place[1] - other[1])).toBeGreaterThan(20);
      }
      places.push(place);
      marks.push(star(place, on));
    }
    expect(places[0]).toEqual([300, 200]);
  });

  it('does not mind a line through the middle', () => {
    expect(freePlace([mark(MarkupKind.Pen, [0.4, 0.4, 0.6, 0.6])], view(), region)).toEqual([300, 200]);
  });
});
