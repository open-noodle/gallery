import type { MarkStep } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
import type { MarkupTarget } from '#lib/gallery/edit/markup-tools.svelte.ts';
import { appFont, drawMarks, type View } from '#lib/gallery/edit/markup.ts';
import type { MarkupMark } from '@immich/sdk';

/** A page is a photo that is not turned, mirrored or straightened. */
const pageView = (width: number, height: number): View => ({
  width,
  height,
  degrees: 0,
  mirrorHorizontal: false,
  mirrorVertical: false,
  rotation: 0,
});

type Step = { marks: MarkupMark[]; group?: string };

/** What is drawn on a collage, and the steps that led to it. Marks are kept in parts of the page. */
export class CollageMarkup implements MarkupTarget {
  marks = $state.raw<MarkupMark[]>([]);
  selectedMark = $state(-1);
  /** The page on screen, in pixels. */
  width = $state(0);
  #ratio: () => number;
  #steps = $state.raw<Step[]>([{ marks: [] }]);
  #position = $state(0);

  view = $derived.by(() => pageView(this.width, this.width / this.#ratio()));
  region = $derived.by(() => ({ x: 0, y: 0, width: this.view.width, height: this.view.height }));
  canUndo = $derived(this.#position > 0);
  canRedo = $derived(this.#position < this.#steps.length - 1);

  constructor(ratio: () => number) {
    this.#ratio = ratio;
  }

  commitMarks(_: MarkStep, group?: string) {
    const step = this.#steps[this.#position];
    if (step.marks === this.marks) {
      return;
    }
    // Changing the same thing of the same mark again changes its step.
    const isSame = group !== undefined && group === step.group;
    this.#steps = [...this.#steps.slice(0, this.#position + (isSame ? 0 : 1)), { marks: this.marks, group }];
    this.#position = this.#steps.length - 1;
  }

  undo() {
    this.#jumpTo(this.#position - 1);
  }

  redo() {
    this.#jumpTo(this.#position + 1);
  }

  #jumpTo(position: number) {
    const step = this.#steps[position];
    if (step) {
      this.#position = position;
      this.marks = step.marks;
      this.selectedMark = -1;
    }
  }
}

/** Draws what is on the page over a finished collage. */
export const drawOnCollage = (canvas: HTMLCanvasElement, marks: MarkupMark[]) => {
  const context = canvas.getContext('2d')!;
  const view = pageView(canvas.width, canvas.height);
  context.save();
  context.resetTransform();
  drawMarks(context, marks, view, 'highlight', appFont());
  drawMarks(context, marks, view, 'ink', appFont());
  context.restore();
};
