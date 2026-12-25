import type { MarkStep } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
import {
  SIZED,
  TEXT_SIZE,
  appFont,
  boxOf,
  cornersFor,
  extend,
  markAt,
  neaten,
  pairs,
  toFrame,
  toPhoto,
  unitOf,
  type Box,
  type Point,
  type View,
} from '#lib/gallery/edit/markup.ts';
import { editorSignature } from '#lib/gallery/stores/preferences.store.ts';
import { MarkupFont, MarkupKind, type MarkupMark } from '@immich/sdk';
import { get } from 'svelte/store';

export const DRAWING_TOOLS = [MarkupKind.Pen, MarkupKind.Highlighter, MarkupKind.Pencil] as const;
export type DrawingTool = (typeof DRAWING_TOOLS)[number];
export type MarkupTool = DrawingTool | 'eraser' | 'select';
/** What Add puts in the middle of the photo. */
export const ADDED = [
  MarkupKind.Text,
  MarkupKind.Arrow,
  MarkupKind.Line,
  MarkupKind.Box,
  MarkupKind.Oval,
  MarkupKind.Star,
  MarkupKind.Bubble,
  MarkupKind.Magnifier,
  MarkupKind.Signature,
] as const;
export type AddedKind = (typeof ADDED)[number];

export const MARKUP_COLORS = {
  red: '#e5383b',
  orange: '#f77f00',
  yellow: '#ffd23f',
  green: '#2fa84f',
  blue: '#1d7afc',
  purple: '#8a4fff',
  white: '#ffffff',
  black: '#111111',
} as const;

export type Signature = { strokes: number[][]; ratio: number };

type Stroke = { start: Point; last: Point; path: Point[]; isNeat: boolean };

/** Milliseconds without moving after which a line becomes the shape it looks like. */
const HOLD = 550;
/** The ruler turns a line in steps of this many degrees. */
const RULER_STEP = 15;

/** Marks whose places are pulled one by one. */
const BY_PLACES = new Set<MarkupKind>([MarkupKind.Arrow, MarkupKind.Line, MarkupKind.Magnifier, MarkupKind.Lens]);

const isDrawing = (tool: MarkupTool): tool is DrawingTool => (DRAWING_TOOLS as readonly MarkupTool[]).includes(tool);

/** What is drawn on: a photo in the editor, or a collage. It owns the marks and their history. */
export type MarkupTarget = {
  marks: MarkupMark[];
  /** Which of the marks is selected, or -1. */
  selectedMark: number;
  commitMarks: (mark: MarkStep, group?: string) => void;
  readonly view: View;
  /** The part of the frame that can be seen: what is added goes in the middle of it. */
  readonly region: Box;
  /** Where a pointer is in the frame, if that is not simply where it is on the page. */
  positionOf?: (event: PointerEvent) => Point;
  /** The lenses are being changed, and nothing else. */
  readonly isLenses?: boolean;
  /** Whether a magnifier can show what is under it. Left out, there is none to add. */
  readonly magnifier?: 'ready' | 'waiting' | 'blocked';
};

/** The tools that draw on a target. */
export class MarkupTools {
  readonly target: MarkupTarget;
  #tool = $state<MarkupTool>(MarkupKind.Pen);
  isRuler = $state(false);
  color = $state<string>(MARKUP_COLORS.red);
  widths = $state<Record<DrawingTool, number>>({ pen: 6, highlighter: 28, pencil: 4 });
  opacities = $state<Record<DrawingTool, number>>({ pen: 100, highlighter: 45, pencil: 90 });
  isSigning = $state(false);
  isPickingSticker = $state(false);

  get tool(): MarkupTool {
    return this.target.isLenses ? 'select' : this.#tool;
  }
  set tool(tool: MarkupTool) {
    this.#tool = tool;
  }

  view = $derived.by(() => this.target.view);
  selected = $derived.by<MarkupMark | undefined>(() =>
    this.tool === 'select' ? this.target.marks[this.target.selectedMark] : undefined,
  );
  drawing = $derived(isDrawing(this.tool) ? this.tool : undefined);

  /** A line that is being drawn, or a mark that is being moved. */
  #stroke: Stroke | undefined;
  #move: { start: Point; mark: MarkupMark; handle?: number } | undefined;
  #before: MarkupMark[] = [];
  #hold: ReturnType<typeof setTimeout> | undefined;

  constructor(target: MarkupTarget) {
    this.target = target;
  }

  /** Ends typing. A text without a word would be a mark nobody can see. */
  finishText() {
    if (this.selected?.text === undefined || this.selected.kind === MarkupKind.Lens) {
      return;
    }
    if (this.selected.text.trim()) {
      this.target.commitMarks('changed', `${this.target.selectedMark}:text`);
    } else {
      this.removeSelected();
    }
  }

  choose(tool: MarkupTool) {
    this.finishText();
    this.tool = tool;
    this.target.selectedMark = -1;
    this.isSigning = false;
    this.isPickingSticker = false;
    if (!isDrawing(tool)) {
      this.isRuler = false;
    }
  }

  toggleRuler() {
    if (!isDrawing(this.tool)) {
      this.choose(MarkupKind.Pen);
    }
    this.isRuler = !this.isRuler;
  }

  /** Changes the selected mark. `isDone` ends the change: it becomes a step in the history. */
  change(values: Partial<MarkupMark>, isDone = true) {
    if (!this.selected) {
      return;
    }
    const changed = { ...this.selected, ...values };
    this.target.marks = this.target.marks.map((mark, i) => (i === this.target.selectedMark ? changed : mark));
    if (isDone) {
      this.target.commitMarks('changed', `${this.target.selectedMark}:${Object.keys(values).join(',')}`);
    }
  }

  setColor(color: string, isDone = true) {
    this.color = color;
    this.change({ color }, isDone);
  }

  removeSelected() {
    if (this.selected) {
      this.target.marks = this.target.marks.filter((_, i) => i !== this.target.selectedMark);
      this.target.selectedMark = -1;
      this.target.commitMarks('erased');
    }
  }

  /** Puts something in the middle of what the crop keeps. */
  add(kind: AddedKind, text = '', step: MarkStep = kind) {
    const signature = get(editorSignature);
    if (kind === MarkupKind.Signature && !signature) {
      this.choose('select');
      this.isSigning = true;
      return;
    }
    const { view } = this;
    const { region } = this.target;
    const size = Math.min(region.width, region.height);
    const [x, y] = [region.x + region.width / 2, region.y + region.height / 2];
    const isQuarter = view.rotation % 180 !== 0;
    const box = (width: number, height: number) => {
      const [across, down] = isQuarter ? [height, width] : [width, height];
      return cornersFor(view, { x: x - across / 2, y: y - down / 2, width: across, height: down });
    };
    const base = { kind, color: this.color, width: 8, opacity: 100 };
    let mark: MarkupMark;
    switch (kind) {
      case MarkupKind.Text: {
        const width = Math.round((size * (step === 'sticker' ? 0.28 : 0.12)) / unitOf(view));
        mark = { ...base, width, text, font: MarkupFont.Plain, points: toPhoto(view, x, y) };
        break;
      }
      case MarkupKind.Arrow:
      case MarkupKind.Line: {
        const reach = size * 0.2;
        // Up to the right on screen, however the photo is turned.
        const angle = ((-45 - view.rotation) * Math.PI) / 180;
        const [dx, dy] = [Math.cos(angle) * reach, Math.sin(angle) * reach];
        mark = { ...base, points: [...toPhoto(view, x - dx, y - dy), ...toPhoto(view, x + dx, y + dy)] };
        break;
      }
      case MarkupKind.Magnifier: {
        const points = [...toPhoto(view, x, y), ...toPhoto(view, x + size * 0.2, y)];
        mark = { ...base, color: MARKUP_COLORS.white, points };
        break;
      }
      case MarkupKind.Signature: {
        const { strokes, ratio } = signature!;
        const width = Math.min(size * 0.6, size * 0.4 * ratio);
        mark = { ...base, width: 6, strokes, points: box(width, width / ratio) };
        break;
      }
      case MarkupKind.Bubble: {
        mark = { ...base, points: box(size * 0.5, size * 0.36) };
        break;
      }
      default: {
        mark = { ...base, points: box(size * 0.4, size * 0.4) };
      }
    }
    this.#put(mark, step);
  }

  /** Opens or closes the stickers to choose from. */
  toggleStickers() {
    const isOpening = !this.isPickingSticker;
    this.choose('select');
    this.isPickingSticker = isOpening;
  }

  addSticker(emoji: string) {
    this.add(MarkupKind.Text, emoji, 'sticker');
  }

  /** Puts a sticker someone uploaded in the middle. */
  addPicture(picture: string) {
    const { view } = this;
    const { x, y, width, height } = this.target.region;
    const size = Math.round((Math.min(width, height) * 0.35) / unitOf(view));
    this.#put(
      {
        kind: MarkupKind.Picture,
        picture,
        color: MARKUP_COLORS.black,
        width: Math.min(Math.max(size, TEXT_SIZE.min), TEXT_SIZE.max),
        opacity: 100,
        points: toPhoto(view, x + width / 2, y + height / 2),
      },
      'sticker',
    );
  }

  #put(mark: MarkupMark, step: MarkStep) {
    this.choose('select');
    this.target.marks = [...this.target.marks, mark];
    this.target.selectedMark = this.target.marks.length - 1;
    this.target.commitMarks(step);
  }

  /** Keeps a signature on this device, and puts it on the photo. */
  sign(signature: Signature) {
    editorSignature.set(signature);
    this.isSigning = false;
    this.add(MarkupKind.Signature);
  }

  /** Where the selected mark can be pulled into another shape, in the frame. */
  handles = $derived.by((): { index: number; x: number; y: number }[] => {
    const { selected: mark, view } = this;
    if (!mark || this.drawing) {
      return [];
    }
    if (SIZED.has(mark.kind)) {
      const { x, y, width, height } = boxOf(mark, view, appFont());
      return [{ index: 1, x: x + width, y: y + height }];
    }
    const points = pairs(mark.points);
    if (BY_PLACES.has(mark.kind)) {
      return points
        .map(([u, v], index) => ({ index, place: toFrame(view, u, v) }))
        .filter(({ index }) => mark.kind !== MarkupKind.Magnifier || index === 1)
        .map(({ index, place: [x, y] }) => ({ index, x, y }));
    }
    if (points.length !== 2 || isDrawing(mark.kind as MarkupTool)) {
      return [];
    }
    const { x, y, width, height } = boxOf(mark, view);
    return [
      { index: 0, x, y },
      { index: 1, x: x + width, y: y + height },
    ];
  });

  press(x: number, y: number, slack: number, handle?: number) {
    this.finishText();
    this.#before = this.target.marks;
    if (this.tool === 'eraser') {
      this.#erase(x, y, slack);
      return;
    }
    if (this.tool === 'select') {
      if (handle === undefined) {
        this.target.selectedMark = markAt(this.target.marks, x, y, this.view, slack, {
          font: appFont(),
          isLenses: this.target.isLenses,
        });
      }
      if (this.selected) {
        this.#move = { start: [x, y], mark: this.selected, handle };
      }
      return;
    }
    const tool = this.tool as DrawingTool;
    const mark = {
      kind: tool,
      color: this.color,
      width: this.widths[tool],
      opacity: this.opacities[tool],
      points: toPhoto(this.view, x, y),
    };
    this.#stroke = { start: [x, y], last: [x, y], path: [[x, y]], isNeat: false };
    this.target.marks = [...this.target.marks, mark];
  }

  drag(x: number, y: number, slack: number) {
    if (this.tool === 'eraser') {
      this.#erase(x, y, slack);
    } else if (this.#move) {
      this.#moveTo(x, y);
    } else if (this.#stroke && !this.#stroke.isNeat) {
      this.#draw(this.#stroke, x, y);
    }
  }

  release() {
    clearTimeout(this.#hold);
    const { marks } = this.target;
    const difference = marks.length - this.#before.length;
    if (difference > 0) {
      this.target.commitMarks(marks.at(-1)!.kind);
    } else if (difference < 0) {
      this.target.commitMarks('erased');
    } else if (marks !== this.#before) {
      this.target.commitMarks('changed');
    }
    this.#stroke = undefined;
    this.#move = undefined;
  }

  /** What is being drawn or moved goes back: a second finger came down, or the browser took over. */
  cancel() {
    clearTimeout(this.#hold);
    if (this.#stroke || this.#move || this.tool === 'eraser') {
      this.target.marks = this.#before;
    }
    this.#stroke = undefined;
    this.#move = undefined;
  }

  /** Moves the selected mark with the keys, as the screen shows it. */
  nudge(right: number, down: number) {
    if (!this.selected) {
      return;
    }
    const angle = (-this.view.rotation * Math.PI) / 180;
    const [cos, sin] = [Math.cos(angle), Math.sin(angle)];
    this.change({ points: this.#shifted(this.selected.points, cos * right - sin * down, sin * right + cos * down) });
  }

  reset() {
    this.cancel();
    this.choose(MarkupKind.Pen);
  }

  #shifted(points: number[], dx: number, dy: number) {
    const [from, to] = [toPhoto(this.view, 0, 0), toPhoto(this.view, dx, dy)];
    return points.map((value, i) => value + to[i % 2] - from[i % 2]);
  }

  #erase(x: number, y: number, slack: number) {
    const index = markAt(this.target.marks, x, y, this.view, slack, {
      font: appFont(),
      isLenses: this.target.isLenses,
    });
    if (index !== -1) {
      this.target.marks = this.target.marks.filter((_, i) => i !== index);
    }
  }

  #moveTo(x: number, y: number) {
    const { start, mark, handle } = this.#move!;
    const { points, kind } = mark;
    const [dx, dy] = [x - start[0], y - start[1]];
    if (!this.selected || (dx === 0 && dy === 0)) {
      return;
    }
    if (handle === undefined) {
      this.change({ points: this.#shifted(points, dx, dy) }, false);
      return;
    }
    if (SIZED.has(kind)) {
      // It grows around its middle, as far as its corner is pulled.
      const { width, height, ...corner } = boxOf(mark, this.view, appFont());
      const [middleX, middleY] = [corner.x + width / 2, corner.y + height / 2];
      const size = (mark.width * Math.hypot(x - middleX, y - middleY) * 2) / (Math.hypot(width, height) || 1);
      this.change({ width: Math.min(Math.max(Math.round(size), TEXT_SIZE.min), TEXT_SIZE.max) }, false);
      return;
    }
    if (BY_PLACES.has(kind)) {
      this.change(
        { points: pairs(points).flatMap((point, i) => (i === handle ? toPhoto(this.view, x, y) : point)) },
        false,
      );
      return;
    }
    const box = boxOf(mark, this.view);
    // The other corner stays where it is.
    const [fixedX, fixedY] = handle === 0 ? [box.x + box.width, box.y + box.height] : [box.x, box.y];
    const across = handle === 0 ? Math.min(x, fixedX - 4) : Math.max(x, fixedX + 4);
    const down = handle === 0 ? Math.min(y, fixedY - 4) : Math.max(y, fixedY + 4);
    const moved = {
      x: Math.min(across, fixedX),
      y: Math.min(down, fixedY),
      width: Math.abs(across - fixedX),
      height: Math.abs(down - fixedY),
    };
    this.change({ points: cornersFor(this.view, moved) }, false);
  }

  #setLast(values: Partial<MarkupMark>) {
    const { marks } = this.target;
    this.target.marks = [...marks.slice(0, -1), { ...marks.at(-1)!, ...values }];
  }

  #draw(stroke: Stroke, x: number, y: number) {
    const { start, last } = stroke;
    if (this.isRuler) {
      const step = (RULER_STEP * Math.PI) / 180;
      const angle = Math.round(Math.atan2(y - start[1], x - start[0]) / step) * step;
      const length = Math.hypot(x - start[0], y - start[1]);
      const end = toPhoto(this.view, start[0] + Math.cos(angle) * length, start[1] + Math.sin(angle) * length);
      this.#setLast({ points: [...toPhoto(this.view, ...start), ...end] });
      return;
    }
    if (Math.hypot(x - last[0], y - last[1]) <= 2) {
      return;
    }
    stroke.last = [x, y];
    stroke.path.push([x, y]);
    this.#setLast({ points: extend(this.target.marks.at(-1)!.points, toPhoto(this.view, x, y)) });
    clearTimeout(this.#hold);
    this.#hold = setTimeout(() => this.#neaten(stroke), HOLD);
  }

  #neaten(stroke: Stroke) {
    const shape = neaten(stroke.path);
    const tool = this.tool as DrawingTool;
    // A highlighter only gets straight: a box or an arrow would not be drawn with one.
    if (!shape || (tool === MarkupKind.Highlighter && shape.kind !== MarkupKind.Line)) {
      return;
    }
    stroke.isNeat = true;
    const { from, to, kind } = shape;
    const isLine = kind === MarkupKind.Line || kind === MarkupKind.Arrow;
    this.#setLast({
      // A straight line of a pen, highlighter or pencil still looks like one.
      kind: kind === MarkupKind.Line ? tool : kind,
      points: isLine
        ? [...toPhoto(this.view, ...from), ...toPhoto(this.view, ...to)]
        : cornersFor(this.view, { x: from[0], y: from[1], width: to[0] - from[0], height: to[1] - from[1] }),
    });
  }
}
