// The lenses of the native apps: what they are and are made of, written from the web's, and the arithmetic they share with
// it, by the names and in the shapes of gallery-android/fixtures/lenses/lenses.json.
import { bend } from '#lib/gallery/edit/bend.ts';
import { LENS_ART } from '#lib/gallery/edit/lens-art.ts';
import { LENSES, SPOTS, belowOf, bendsOf, chance, lensBox, type Lens } from '#lib/gallery/edit/lens.ts';
import { markAt, type Point, type View } from '#lib/gallery/edit/markup.ts';
import { MarkupKind, type MarkupMark } from '@immich/sdk';

/** Width, height, degrees straightened, mirrored left to right, mirrored top to bottom, rotation. */
type ViewInput = [number, number, number, boolean, boolean, number];
type MarkInput = { kind?: MarkupKind; lens?: string; points: number[]; opacity?: number };
type Input = {
  view: ViewInput;
  mark: MarkInput;
  marks: MarkInput[];
  places: Point[];
  slack: number;
  isLenses: boolean;
  numbers: Point[];
  photo: { width: number; height: number; colors: number[] };
  degrees: number;
  /** x, y, x and y of a place on the edge, across, down. */
  bends: number[][];
};

const whole = (parts: number, ...values: number[]) => values.map((value) => Math.round(value * parts) + 0);
const toView = ([width, height, degrees, mirrorHorizontal, mirrorVertical, rotation]: ViewInput): View => ({
  width,
  height,
  degrees,
  mirrorHorizontal,
  mirrorVertical,
  rotation,
});
const toMark = ({ kind = MarkupKind.Lens, lens, points, opacity = 100 }: MarkInput): MarkupMark => ({
  kind,
  lens,
  points,
  opacity,
  width: 10,
  color: '#ffffff',
});

export const run = (fn: string, input: unknown): unknown => {
  const all = input as Input;
  switch (fn) {
    case 'bendsOf': {
      return bendsOf(toMark(all.mark), toView(all.view)).map(({ points, across, down }) => [
        ...whole(100_000, ...points),
        ...whole(1_000_000, across, down),
      ]);
    }
    case 'boxOf': {
      const { x, y, width, height } = lensBox(toMark(all.mark), toView(all.view));
      return whole(1000, x, y, width, height);
    }
    case 'belowOf': {
      const { x, y, size } = belowOf(toMark(all.mark), toView(all.view));
      return whole(1000, x, y, size);
    }
    case 'markAt': {
      const marks = all.marks.map((mark) => toMark(mark));
      return all.places.map(([x, y]) => markAt(marks, x, y, toView(all.view), all.slack, { isLenses: all.isLenses }));
    }
    case 'chance': {
      return all.numbers.map(([i, k]) => whole(1_000_000, chance(i, k))[0]);
    }
    case 'bend': {
      const { width, colors } = all.photo;
      const pixels = new Uint8ClampedArray(
        Array.from({ length: colors.length / 3 }, (_, i) => [...colors.slice(i * 3, i * 3 + 3), 255]).flat(),
      );
      const bends = all.bends.map(([x, y, edgeX, edgeY, across, down]) => ({
        points: [x, y, edgeX, edgeY],
        across,
        down,
      }));
      bend(pixels, width, bends, all.degrees);
      return [...pixels].filter((_, i) => i % 4 !== 3);
    }
    default: {
      throw new Error(`Unknown function: ${fn}`);
    }
  }
};

// The art. SVG is what a browser draws; the apps get the same shapes as plain paths: `M`, `L`, `C` and `Z` with places in the
// picture, each filled (`f color path`) or drawn as a line (`s color width cap join path`).

type Matrix = [number, number, number, number, number, number];
type Style = { fill: string; stroke: string; width: number; cap: string; join: string; fillOpacity: number };

const times = ([a, b, c, d, e, f]: Matrix, [g, h, i, j, k, l]: Matrix): Matrix => [
  a * g + c * h,
  b * g + d * h,
  a * i + c * j,
  b * i + d * j,
  a * k + c * l + e,
  b * k + d * l + f,
];
const matrixOf = (transform = ''): Matrix => {
  let matrix: Matrix = [1, 0, 0, 1, 0, 0];
  for (const [, name, list] of transform.matchAll(/(\w+)\(([^)]*)\)/g)) {
    const [x, y = 0, z = 0] = list
      .trim()
      .split(/[\s,]+/)
      .map(Number);
    if (name === 'translate') {
      matrix = times(matrix, [1, 0, 0, 1, x, y]);
    } else if (name === 'rotate') {
      const [cos, sin] = [Math.cos((x * Math.PI) / 180), Math.sin((x * Math.PI) / 180)];
      matrix = times(matrix, [cos, sin, -sin, cos, y - cos * y + sin * z, z - sin * y - cos * z]);
    } else {
      throw new Error(`Unknown transform: ${name}`);
    }
  }
  return matrix;
};

const round = (value: number) => Math.round(value * 100) / 100 + 0;
type Segment = [command: 'M' | 'L' | 'C' | 'Z', ...places: Point[]];

const NUMBER = /[a-z]|[+-]?(?:\d+\.?\d*|\.\d+)/gi;
const PLACES: Record<string, number | undefined> = { m: 2, l: 2, h: 1, v: 1, c: 6, q: 4, t: 2, z: 0 };
const segmentsOf = (d: string): Segment[] => {
  const tokens = d.match(NUMBER)!;
  const out: Segment[] = [];
  let command = '';
  let [x, y, startX, startY] = [0, 0, 0, 0];
  let control: Point | undefined;
  for (let i = 0; i < tokens.length;) {
    if (/[a-z]/i.test(tokens[i])) {
      command = tokens[i++];
    }
    const kind = command.toLowerCase();
    const count = PLACES[kind];
    if (count === undefined) {
      throw new Error(`Unknown command: ${command}`);
    }
    const isRelative = command === kind;
    const numbers = tokens.slice(i, i + count).map(Number);
    i += count;
    const at = (j: number): Point => (isRelative ? [x + numbers[j], y + numbers[j + 1]] : [numbers[j], numbers[j + 1]]);
    let quad: Point | undefined;
    switch (kind) {
      case 'm': {
        [x, y] = at(0);
        [startX, startY] = [x, y];
        out.push(['M', [x, y]]);
        command = isRelative ? 'l' : 'L';
        break;
      }
      case 'z': {
        [x, y] = [startX, startY];
        out.push(['Z']);
        break;
      }
      case 'l':
      case 'h':
      case 'v': {
        const [from, value] = [[x, y], numbers[0]];
        if (kind === 'l') {
          [x, y] = at(0);
        } else if (kind === 'h') {
          x = isRelative ? from[0] + value : value;
        } else {
          y = isRelative ? from[1] + value : value;
        }
        out.push(['L', [x, y]]);
        break;
      }
      case 'c': {
        const [first, second, end] = [at(0), at(2), at(4)];
        out.push(['C', first, second, end]);
        [x, y] = end;
        break;
      }
      case 'q':
      case 't': {
        const middle: Point = kind === 'q' ? at(0) : control ? [2 * x - control[0], 2 * y - control[1]] : [x, y];
        const end = kind === 'q' ? at(2) : at(0);
        out.push([
          'C',
          [x + ((middle[0] - x) * 2) / 3, y + ((middle[1] - y) * 2) / 3],
          [end[0] + ((middle[0] - end[0]) * 2) / 3, end[1] + ((middle[1] - end[1]) * 2) / 3],
          end,
        ]);
        [x, y] = end;
        quad = middle;
        break;
      }
      // Every other command was refused above.
      default:
    }
    control = quad;
  }
  return out;
};

/** How far the places that pull a curve are along a quarter of a circle. */
const ARC = 0.552285;
const ellipse = (x: number, y: number, rx: number, ry: number): Segment[] => {
  const [across, down] = [rx * ARC, ry * ARC];
  return [
    ['M', [x + rx, y]],
    ['C', [x + rx, y + down], [x + across, y + ry], [x, y + ry]],
    ['C', [x - across, y + ry], [x - rx, y + down], [x - rx, y]],
    ['C', [x - rx, y - down], [x - across, y - ry], [x, y - ry]],
    ['C', [x + across, y - ry], [x + rx, y - down], [x + rx, y]],
    ['Z'],
  ];
};
const rectangle = (x: number, y: number, width: number, height: number, corner: number): Segment[] => {
  const [right, bottom, pull] = [x + width, y + height, corner * (1 - ARC)];
  return [
    ['M', [x + corner, y]],
    ['L', [right - corner, y]],
    ['C', [right - pull, y], [right, y + pull], [right, y + corner]],
    ['L', [right, bottom - corner]],
    ['C', [right, bottom - pull], [right - pull, bottom], [right - corner, bottom]],
    ['L', [x + corner, bottom]],
    ['C', [x + pull, bottom], [x, bottom - pull], [x, bottom - corner]],
    ['L', [x, y + corner]],
    ['C', [x, y + pull], [x + pull, y], [x + corner, y]],
    ['Z'],
  ];
};

const pathOf = (tag: string, attributes: Record<string, string>): Segment[] => {
  const number = (name: string) => Number(attributes[name] ?? 0);
  switch (tag) {
    case 'path': {
      return segmentsOf(attributes.d);
    }
    case 'circle': {
      return ellipse(number('cx'), number('cy'), number('r'), number('r'));
    }
    case 'ellipse': {
      return ellipse(number('cx'), number('cy'), number('rx'), number('ry'));
    }
    case 'rect': {
      return rectangle(number('x'), number('y'), number('width'), number('height'), number('rx'));
    }
    default: {
      throw new Error(`Unknown element: ${tag}`);
    }
  }
};

/** `rrggbbaa` */
const colorOf = (color: string, opacity = 1) => {
  const digits = color.slice(1);
  const long = digits.length < 6 ? [...digits].map((digit) => digit + digit).join('') : digits;
  const alpha = Math.round((long.length === 8 ? Number.parseInt(long.slice(6), 16) : 255) * opacity);
  return long.slice(0, 6) + alpha.toString(16).padStart(2, '0');
};

/** The shapes of an SVG picture, the lowest first. */
export const shapesOf = (svg: string): string[] => {
  const shapes: string[] = [];
  const outer: { matrix: Matrix; style: Style }[] = [
    {
      matrix: [1, 0, 0, 1, 0, 0],
      style: { fill: '#000', stroke: 'none', width: 1, cap: 'butt', join: 'miter', fillOpacity: 1 },
    },
  ];
  for (const [, isEnd, tag, list, isClosed] of svg.matchAll(/<(\/?)(\w+)([^>]*?)(\/?)>/g)) {
    if (isEnd) {
      outer.pop();
      continue;
    }
    const attributes = Object.fromEntries(
      [...list.matchAll(/([\w-]+)="([^"]*)"/g)].map(([, name, value]) => [name, value]),
    );
    const { matrix: around, style: from } = outer.at(-1)!;
    const matrix = times(around, matrixOf(attributes.transform));
    const style: Style = {
      fill: attributes.fill ?? from.fill,
      stroke: attributes.stroke ?? from.stroke,
      width: Number(attributes['stroke-width'] ?? from.width),
      cap: attributes['stroke-linecap'] ?? from.cap,
      join: attributes['stroke-linejoin'] ?? from.join,
      fillOpacity: Number(attributes['fill-opacity'] ?? from.fillOpacity),
    };
    if (tag === 'g') {
      if (!isClosed) {
        outer.push({ matrix, style });
      }
      continue;
    }
    const [a, b, c, d, e, f] = matrix;
    const path = pathOf(tag, attributes)
      .map(([command, ...places]) =>
        [command, ...places.flatMap(([x, y]) => [round(a * x + c * y + e), round(b * x + d * y + f)])].join(' '),
      )
      .join(' ');
    if (style.fill !== 'none') {
      shapes.push(`f ${colorOf(style.fill, style.fillOpacity)} ${path}`);
    }
    if (style.stroke !== 'none') {
      shapes.push(`s ${colorOf(style.stroke)} ${style.width} ${style.cap} ${style.join} ${path}`);
    }
  }
  return shapes;
};

const NOTE = [
  'The lenses and the pictures they are made of, written by `web/src/lib/gallery/edit/export-lenses.ts` from those of the web.',
  'A picture is its width, its height and its shapes: `f` is filled and `s` a line, with its color, its width and its ends.',
];
const lenses = () => Object.entries(LENSES) as [string, Lens][];
const camel = (id: string) => id.replaceAll(/_(\w)/g, (_, letter: string) => letter.toUpperCase());
const pascal = (id: string) => camel(id)[0].toUpperCase() + camel(id).slice(1);
const arts = () =>
  Object.entries(LENS_ART).map(([id, [width, height, svg]]) => [
    id,
    [`${width} ${height}`, ...shapesOf(svg)].join('|'),
  ]);
const decimal = (value: number) => (Number.isSafeInteger(value) ? value.toFixed(1) : String(value));

/** A lens as the call that makes it. The two languages differ in how they name an argument and a case. */
const call = (lens: Lens, is: string, art: (id: string) => string, list: (all: string[]) => string) => {
  const { parts, spots, blush, mood, below, bends } = lens;
  const args: string[] = [];
  const add = (name: string, value: string | undefined | false) => {
    if (value) {
      args.push(`${name}${is}${value}`);
    }
  };
  add(
    'parts',
    parts &&
      list(parts.map(([id, ...numbers]) => `LensPart(${[art(id), ...numbers.map((n = 0) => decimal(n))].join(', ')})`)),
  );
  add('spots', spots && art(spots));
  add('hasBlush', blush && 'true');
  if (mood) {
    const moods: string[] = [];
    const put = (name: string, value: string | undefined | false) => {
      if (value) {
        moods.push(`${name}${is}${value}`);
      }
    };
    put('tint', mood.tint && `"${mood.tint}"`);
    put('haze', mood.haze && `"${mood.haze[0]}"`);
    put('hazeOpacity', mood.haze && decimal(mood.haze[1]));
    put('grain', mood.grain !== undefined && decimal(mood.grain));
    put('hasScratches', mood.scratches && 'true');
    put('hasBlinds', mood.blinds && 'true');
    add('mood', `LensMood(${moods.join(', ')})`);
  }
  add('below', below && below !== 'text' && art(below));
  add('hasText', below === 'text' && 'true');
  add('bends', bends && list(bends.map((numbers) => `LensPull(${numbers.map((n) => decimal(n)).join(', ')})`)));
  return `Lens(${args.join(', ')})`;
};

export const swiftLenses = () =>
  [
    ...NOTE.map((line) => `/// ${line}`),
    'public enum LensId: String, CaseIterable, Hashable, Sendable {',
    ...lenses().map(([id]) => `  case ${camel(id)}${camel(id) === id ? '' : ` = "${id}"`}`),
    '}',
    '',
    'public enum LensArt: String, CaseIterable, Hashable, Sendable {',
    ...arts().map(([id]) => `  case ${id}`),
    '}',
    '',
    'enum LensList {',
    '  static let lenses: [LensId: Lens] = [',
    ...lenses().map(
      ([id, lens]) =>
        `    .${camel(id)}: ${call(
          lens,
          ': ',
          (art) => `.${art}`,
          (all) => `[${all.join(', ')}]`,
        )},`,
    ),
    '  ]',
    '',
    '  /// Where they are on a face, and how large.',
    '  static let spots: [LensSpot] = [',
    ...SPOTS.map((spot) => `    LensSpot(${spot.map((n) => decimal(n)).join(', ')}),`),
    '  ]',
    '',
    '  static let art: [LensArt: String] = [',
    ...arts().map(([id, shapes]) => `    .${id}: "${shapes}",`),
    '  ]',
    '}',
    '',
  ].join('\n');

export const kotlinLenses = () =>
  [
    'package de.opennoodle.gallery.core.rest.editor',
    '',
    '/**',
    ...NOTE.map((line) => ` * ${line}`),
    ' */',
    'enum class LensId(val wire: String) {',
    lenses()
      .map(([id]) => `  ${pascal(id)}("${id}")`)
      .join(',\n') + ';',
    '',
    '  val lens: Lens get() = LensList.lenses.getValue(this)',
    '',
    '  companion object {',
    '    fun of(wire: String?): LensId? = entries.firstOrNull { it.wire == wire }',
    '  }',
    '}',
    '',
    'enum class LensArt {',
    ...arts().map(([id]) => `  ${pascal(id)},`),
    '}',
    '',
    'internal object LensList {',
    '  val lenses: Map<LensId, Lens> = mapOf(',
    ...lenses().map(
      ([id, lens]) =>
        `    LensId.${pascal(id)} to ${call(
          lens,
          ' = ',
          (art) => `LensArt.${pascal(art)}`,
          (all) => `listOf(${all.join(', ')})`,
        )},`,
    ),
    '  )',
    '',
    '  /** Where they are on a face, and how large. */',
    '  val spots: List<LensSpot> = listOf(',
    ...SPOTS.map((spot) => `    LensSpot(${spot.map((n) => decimal(n)).join(', ')}),`),
    '  )',
    '',
    '  val art: Map<LensArt, String> = mapOf(',
    ...arts().map(([id, shapes]) => `    LensArt.${pascal(id)} to "${shapes}",`),
    '  )',
    '}',
    '',
  ].join('\n');
