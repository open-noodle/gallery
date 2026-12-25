import { lensArt, type LensArt } from '#lib/gallery/edit/mark-pictures.ts';
import { photoToFrame, toFrame, unitOf, type Layer, type Point, type View } from '#lib/gallery/edit/markup.ts';
import type { MarkupLensBend, MarkupMark } from '@immich/sdk';

/**
The lenses. One sits on two eyes, and everything about it is measured from between them, in the distance from one eye to
the other: x towards the right eye, y down the face. It is drawn on the untouched photo, so it turns and mirrors with
the face. A mood is drawn over the whole photo, once, however many faces have the lens.
*/
type Context = CanvasRenderingContext2D | OffscreenCanvasRenderingContext2D;
type Part = [art: LensArt, x: number, y: number, width: number, turn?: number];
type Mood = {
  /** Darkens and colors everything, like a filter in front of the camera. */
  tint?: string;
  /** Lies over everything, which lifts the darkest parts. */
  haze?: [color: string, alpha: number];
  grain?: number;
  scratches?: boolean;
  /** Evening sun through a blind. */
  blinds?: boolean;
};
export type Lens = {
  parts?: Part[];
  /** Scattered over the face, clear of the eyes and the mouth. */
  spots?: LensArt;
  blush?: boolean;
  mood?: Mood;
  /** Under the face, upright however the head is held. */
  below?: LensArt | 'text';
  /** Parts of the photo that are bent: the middle, how far, and how much is shown there across and down the face. */
  bends?: [x: number, y: number, radius: number, across: number, down: number][];
};

export const LENSES = {
  freckles: { spots: 'daisy', blush: true, mood: { tint: '#ffeedd', haze: ['#ffd9b8', 0.1] } },
  blinds: { blush: true, mood: { tint: '#c9b3b5', haze: ['#ffb27d', 0.05], blinds: true } },
  soft_heart: { below: 'drawnHeart', mood: { tint: '#efe6e2', haze: ['#d8cfcb', 0.2], grain: 0.13 } },
  smileys: {
    spots: 'smiley',
    blush: true,
    mood: { tint: '#ffefd9', haze: ['#e6cfae', 0.17], grain: 0.13, scratches: true },
  },
  heart_halo: {
    blush: true,
    mood: { tint: '#fff0ee', haze: ['#ffd7dd', 0.11], grain: 0.1 },
    parts: [
      ['sparklingHeart', -0.8, -2.05, 0.72, -0.25],
      ['sparklingHeart', 0, -2.3, 0.42],
      ['sparklingHeart', 0.75, -2.05, 0.7, 0.2],
      ['sparklingHeart', -1.35, -1.35, 0.85, -0.35],
      ['sparklingHeart', -0.1, -1.45, 0.92, 0.08],
      ['sparklingHeart', 1.05, -1.25, 0.9, 0.3],
      ['sparklingHeart', 1.75, -1.5, 0.5, 0.35],
    ],
  },
  retro: {
    mood: { tint: '#fff4e2', haze: ['#ffeccc', 0.09] },
    parts: [
      ['ovalShades', 0, 0.1, 2.75, 0.06],
      ['purpleHeart', -1.25, -1.1, 0.75, -0.1],
      ['purpleHeart', -0.7, -1.65, 0.5, 0.15],
      ['redHeart', 0.02, -1.4, 0.72],
      ['yellowHeart', 0.45, -2, 0.46, 0.2],
      ['pinkHeart', -0.6, -1.05, 0.3],
      ['redHeart', -0.38, -1.25, 0.26, -0.3],
      ['pinkHeart', 0.42, -1.05, 0.34, 0.2],
      ['greenHeart', 1.05, -1.2, 0.42, 0.25],
      ['pinkHeart', 1.45, -1.1, 0.24, 0.4],
      ['yellowHeart', 0.82, -0.62, 0.48, 0.3],
      ['greenHeart', 1.25, -0.68, 0.36, 0.1],
    ],
  },
  time: { below: 'text', mood: { tint: '#dccfc4', haze: ['#c8b299', 0.08] } },
  grin: {
    mood: { haze: ['#ffffff', 0.05] },
    bends: [
      [0, 0.75, 2.1, 0.72, 1.32],
      [0, 1.05, 0.95, 0.62, 0.62],
    ],
  },
  cat: {
    parts: [
      ['catEars', 0, -1.55, 3.3],
      ['whiskers', 0, 0.75, 3],
    ],
  },
  bunny: {
    parts: [
      ['bunnyEars', 0, -2.3, 2.6],
      ['bunnyNose', 0, 0.95, 1.5],
    ],
  },
  flower_crown: {
    parts: [
      ['flowers', 0, -1.35, 3.6],
      ['blossom', -2.1, -0.4, 0.5, 0.4],
      ['blossom', 2.2, 0.1, 0.42, 1.1],
      ['blossom', -1.8, 1.3, 0.38, 0.8],
      ['blossom', 1.7, 1.7, 0.5, 0.2],
    ],
  },
  heart_eyes: {
    parts: [
      ['heartEyes', 0, 0, 2.3],
      ['redHeart', -1.5, -1.3, 0.5, -0.3],
      ['redHeart', 1.4, -1.6, 0.62, 0.25],
      ['redHeart', 0.3, -2.1, 0.4, -0.1],
    ],
  },
  shades: { parts: [['shades', 0, 0.05, 2.5]] },
  moustache: { parts: [['moustache', 0, 1, 1.9]] },
  party: { parts: [['partyHat', 0, -2.15, 1.7, 0.08]] },
  crown: { parts: [['crown', 0, -1.6, 2]] },
  santa: {
    parts: [
      ['santaHat', 0.15, -1.75, 3.1],
      ['snowflake', -2.2, -1, 0.5],
      ['snowflake', 2.3, 0.5, 0.42, 0.3],
      ['snowflake', -1.9, 1.4, 0.36, 0.5],
    ],
  },
  reindeer: {
    parts: [
      ['antlers', 0, -1.9, 3.8],
      ['redNose', 0, 0.75, 0.75],
      ['snowflake', -2.2, 0, 0.42],
      ['snowflake', 2.2, 1, 0.5, 0.3],
    ],
  },
  astronaut: {
    parts: [
      ['helmet', 0, 0.3, 5],
      ['star', -2.7, -2, 0.5, 0.2],
      ['star', 2.8, -1.5, 0.4, -0.2],
    ],
  },
  big_eyes: {
    bends: [
      [-0.5, 0, 0.62, 0.42, 0.42],
      [0.5, 0, 0.62, 0.42, 0.42],
    ],
  },
  tiny_face: { bends: [[0, 0.4, 2.1, 2.1, 2.1]] },
  big_mouth: { bends: [[0, 1.05, 1.15, 0.42, 0.42]] },
} satisfies Record<string, Lens>;
export type LensId = keyof typeof LENSES;
export const LENS_IDS = Object.keys(LENSES) as LensId[];

export const isLensId = (id: string | undefined): id is LensId => id !== undefined && Object.hasOwn(LENSES, id);
const lensOf = ({ lens }: MarkupMark): Lens => (isLensId(lens) ? LENSES[lens] : {});
/** A lens that only does something to the pixels of the photo, which not every browser may read. */
export const isBending = (id: LensId) => 'bends' in LENSES[id];
export const hasLensText = (id: string | undefined) =>
  isLensId(id) && lensOf({ lens: id } as MarkupMark).below === 'text';
export const drawsHighlight = (mark: MarkupMark) => {
  const { blush, mood } = lensOf(mark);
  return !!blush || !!mood?.tint;
};

type Face = { x: number; y: number; /** Between the eyes. */ size: number; cos: number; sin: number };
/** The face under a lens, in the units of the view but on the untouched photo. */
const faceOf = ({ points: [x0, y0, x1, y1] }: MarkupMark, { width, height }: View): Face => {
  const [dx, dy] = [(x1 - x0) * width, (y1 - y0) * height];
  const size = Math.max(Math.hypot(dx, dy), 1e-6);
  return { x: ((x0 + x1) / 2) * width, y: ((y0 + y1) / 2) * height, size, cos: dx / size, sin: dy / size };
};
const place = ({ x, y, size, cos, sin }: Face, right: number, down: number): Point => [
  x + (right * cos - down * sin) * size,
  y + (right * sin + down * cos) * size,
];

/** What the selection shows around a lens, in the frame. */
export const lensBox = (mark: MarkupMark, view: View) => {
  const face = faceOf(mark, view);
  const [u, v] = place(face, 0, 0.35);
  const [x, y] = toFrame(view, u / view.width, v / view.height);
  const reach = (face.size * 1.7 * unitOf(view) * 1000) / Math.max(view.width, view.height);
  return { x: x - reach, y: y - reach, width: reach * 2, height: reach * 2 };
};

const round = (value: number) => Math.round(Math.min(Math.max(value, -4), 5) * 100_000) / 100_000;

/** What the lenses bend in a photo of this shape, as the server takes it. */
export const bendsOf = (mark: MarkupMark, view: View): MarkupLensBend[] => {
  const face = faceOf(mark, view);
  const strength = mark.opacity / 100;
  return (lensOf(mark).bends ?? []).map(([right, down, radius, across, along]) => ({
    points: [...place(face, right, down), ...place(face, right + radius, down)].map((value, i) =>
      round(value / (i % 2 === 0 ? view.width : view.height)),
    ),
    across: 1 + (across - 1) * strength,
    down: 1 + (along - 1) * strength,
  }));
};

/** Always the same numbers between 0 and 1, so that a lens looks the same each time it is drawn. */
export const chance = (i: number, k: number) => {
  const value = Math.sin(i * 127.1 + k * 311.7) * 43_758.5;
  return value - Math.floor(value);
};

export const SPOTS: [x: number, y: number, size: number][] = [
  [0, -1.4, 1],
  [-0.62, -1.12, 0.95],
  [0.52, -1.05, 1],
  [-0.1, -0.68, 1.1],
  [0.98, -0.62, 0.9],
  [-1.02, -0.72, 0.8],
  [-0.04, 0.36, 1.05],
  [-0.72, 0.5, 1],
  [0.66, 0.62, 1.1],
  [1.06, 0.2, 0.9],
  [-1.1, 0.05, 0.85],
  [-0.98, 0.95, 0.8],
  [0.98, 0.95, 0.85],
  [-0.6, 1.38, 0.9],
  [0.52, 1.45, 0.9],
  [0, 1.85, 1.05],
];

const put = (context: Context, art: LensArt, x: number, y: number, width: number, turn = 0, squeeze = 1) => {
  const image = lensArt(art);
  if (image) {
    const height = (width * image.naturalHeight) / image.naturalWidth;
    context.save();
    context.translate(x, y);
    context.scale(squeeze, 1);
    context.rotate(turn);
    context.drawImage(image, -width / 2, -height / 2, width, height);
    context.restore();
  }
};

const drawBlush = (context: Context, layer: Layer) => {
  if (layer === 'highlight') {
    for (const x of [-0.78, 0.78]) {
      const cheek = context.createRadialGradient(x, 0.62, 0, x, 0.62, 0.62);
      cheek.addColorStop(0, '#ff8a8a99');
      cheek.addColorStop(1, '#ff8a8a00');
      context.fillStyle = cheek;
      context.fillRect(x - 0.7, -0.1, 1.4, 1.4);
    }
    return;
  }
  context.fillStyle = '#7a3b2480';
  const freckles = new Path2D();
  for (let i = 0; i < 26; i++) {
    const [x, y] = [(chance(i, 7) - 0.5) * 2, 0.4 + chance(i, 8) * 0.42];
    freckles.moveTo(x, y);
    freckles.arc(x, y, 0.018, 0, 2 * Math.PI);
  }
  context.fill(freckles);
};

let grain: OffscreenCanvas | undefined;
const drawGrain = (context: Context, { width, height }: View, alpha: number) => {
  if (!grain) {
    const size = 128;
    grain = new OffscreenCanvas(size, size);
    const tile = new ImageData(size, size);
    for (let i = 0; i < size * size; i++) {
      const value = chance(i, 21);
      tile.data.fill(value > 0.5 ? 255 : 0, i * 4, i * 4 + 3);
      // Few steps, repeated: noise would otherwise make a picture too large to send.
      tile.data[i * 4 + 3] = [0, 128, 255][Math.floor(chance(i, 22) * 3)];
    }
    grain.getContext('2d')!.putImageData(tile, 0, 0);
  }
  const { a, b } = context.getTransform();
  const scale = Math.hypot(a, b) || 1;
  const cell = Math.max(Math.round((Math.max(width, height) * scale) / 1500), 1);
  const pattern = context.createPattern(grain, 'repeat')!;
  pattern.setTransform(new DOMMatrix().scale(cell / scale));
  context.save();
  context.globalAlpha *= alpha;
  context.imageSmoothingEnabled = false;
  context.fillStyle = pattern;
  context.fillRect(0, 0, width, height);
  context.restore();
};

const drawScratches = (context: Context, { width, height }: View) => {
  context.save();
  context.lineCap = 'round';
  for (let i = 0; i < 26; i++) {
    const [x, y] = [chance(i, 11) * width, chance(i, 12) * height];
    const length = width * (0.004 + chance(i, 13) ** 3 * 0.035);
    const angle = chance(i, 14) * 2 * Math.PI;
    context.strokeStyle = `rgba(255, 250, 240, ${0.45 + chance(i, 15) * 0.5})`;
    context.lineWidth = width * (0.0012 + chance(i, 16) * 0.0018);
    const scratch = new Path2D();
    scratch.moveTo(x, y);
    scratch.quadraticCurveTo(
      x + Math.cos(angle + 0.6) * length * 0.6,
      y + Math.sin(angle + 0.6) * length * 0.6,
      x + Math.cos(angle) * length,
      y + Math.sin(angle) * length,
    );
    context.stroke(scratch);
  }
  context.restore();
};

/** Bars of light, softer at their edges, with the darker frame of the window between them. */
const drawBlinds = (context: Context, { width, height }: View) => {
  const step = Math.max(width, height) / 13;
  context.save();
  context.translate(width / 2, height / 2);
  context.rotate(-0.06);
  const [left, reach] = [-width * 0.62, width * 1.24];
  for (let y = -height * 0.7; y < height * 0.7; y += step) {
    const bar = context.createLinearGradient(0, y, 0, y + step);
    bar.addColorStop(0.08, '#ffb77a00');
    bar.addColorStop(0.24, '#ffb77a80');
    bar.addColorStop(0.62, '#ffb77a80');
    bar.addColorStop(0.78, '#ffb77a00');
    context.fillStyle = bar;
    for (const [from, share] of [
      [0, 0.2],
      [0.22, 0.4],
      [0.64, 0.36],
    ]) {
      context.fillRect(left + from * reach, y, share * reach, step);
    }
  }
  context.restore();
};

const onPhoto = (context: Context, view: View, draw: () => void) => {
  context.save();
  context.transform(...photoToFrame(view));
  draw();
  context.restore();
};

/** Draws what the lenses do to the whole photo, under every mark. */
export const drawMoods = (context: Context, marks: MarkupMark[], view: View, layer: Layer) => {
  const drawn = new Set<string | undefined>();
  for (const mark of marks) {
    const { mood } = lensOf(mark);
    if (!mood || drawn.has(mark.lens)) {
      continue;
    }
    drawn.add(mark.lens);
    onPhoto(context, view, () => {
      const { width, height } = view;
      context.globalAlpha = mark.opacity / 100;
      if (layer === 'highlight') {
        if (mood.tint) {
          context.globalCompositeOperation = 'multiply';
          context.fillStyle = mood.tint;
          context.fillRect(0, 0, width, height);
        }
        return;
      }
      if (mood.haze) {
        const [color, alpha] = mood.haze;
        context.save();
        context.globalAlpha *= alpha;
        context.fillStyle = color;
        context.fillRect(0, 0, width, height);
        context.restore();
      }
      if (mood.blinds) {
        drawBlinds(context, view);
      }
      if (mood.grain) {
        drawGrain(context, view, mood.grain);
      }
      if (mood.scratches) {
        drawScratches(context, view);
      }
    });
  }
};

/** Under the face as the screen shows it, and always on the photo: where, and what its size is counted in. */
export const belowOf = (mark: MarkupMark, view: View) => {
  const { width, height, rotation } = view;
  const face = faceOf(mark, view);
  const zoom = (unitOf(view) * 1000) / Math.max(width, height);
  const [x, y] = toFrame(view, face.x / width, face.y / height);
  const angle = (-rotation * Math.PI) / 180;
  const reach = face.size * zoom * 3;
  const within = (value: number, end: number) => Math.min(Math.max(value, end * 0.14), end * 0.86);
  return {
    x: within(x - Math.sin(angle) * reach, width),
    y: within(y + Math.cos(angle) * reach, height),
    angle,
    size: Math.min(width, height) * zoom,
  };
};

const drawBelow = (context: Context, mark: MarkupMark, view: View, below: LensArt | 'text') => {
  const { x, y, angle, size } = belowOf(mark, view);
  context.save();
  context.translate(x, y);
  context.rotate(angle);
  if (below === 'text') {
    context.font = `600 ${size * 0.12}px 'Avenir Next Condensed', 'Roboto Condensed', 'Arial Narrow', sans-serif`;
    context.textAlign = 'center';
    context.textBaseline = 'middle';
    context.lineJoin = 'round';
    context.lineWidth = size * 0.012;
    context.strokeStyle = '#00000040';
    context.fillStyle = '#ffffff';
    context.strokeText(mark.text ?? '', 0, 0);
    context.fillText(mark.text ?? '', 0, 0);
  } else {
    put(context, below, 0, 0, size * 0.16);
  }
  context.restore();
};

/** Draws one lens on its face. */
export const drawLens = (context: Context, mark: MarkupMark, view: View, layer: Layer) => {
  const { parts = [], spots, blush, below } = lensOf(mark);
  const { x, y, size, cos, sin } = faceOf(mark, view);
  context.save();
  context.globalAlpha = mark.opacity / 100;
  onPhoto(context, view, () => {
    context.transform(cos * size, sin * size, -sin * size, cos * size, x, y);
    if (blush) {
      drawBlush(context, layer);
    }
    if (layer === 'highlight') {
      return;
    }
    if (spots) {
      for (const [i, [right, down, scale]] of SPOTS.entries()) {
        // Narrower towards the side of the face, as if they were painted on it.
        const squeeze = Math.sqrt(Math.max(0.12, 1 - (right / 1.25) ** 2));
        put(context, spots, right, down, 0.36 * scale, (chance(i, 9) - 0.5) * 0.9, squeeze);
      }
    }
    for (const [art, right, down, width, turn] of parts) {
      put(context, art, right, down, width, turn);
    }
  });
  if (below && layer === 'ink') {
    drawBelow(context, mark, view, below);
  }
  context.restore();
};
