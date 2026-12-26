import { markupTools } from '#lib/gallery/edit/editor-markup.svelte.ts';
import { imageAdjustManager } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
import { hasLensText, isLensId, type LensId } from '#lib/gallery/edit/lens.ts';
import { isLens, toPhoto } from '#lib/gallery/edit/markup.ts';
import { transformManager } from '#lib/managers/edit/transform-manager.svelte.ts';
import { MarkupKind, getAssetMarkupFaces, type MarkupMark } from '@immich/sdk';

/** The Lenses tab: one lens, on every face of the photo. */
export class LensTools {
  /** The eyes the server found, the largest face first. */
  faces = $state.raw<number[][]>([]);
  status = $state<'idle' | 'looking' | 'ready' | 'failed'>('idle');
  /** The lens that waits for the faces. */
  waiting = $state<LensId>();
  /** What a lens with a text says until someone changes it. */
  text = '';
  #assetId: string | undefined;
  #looking: Promise<void> | undefined;

  marks = $derived.by(() => imageAdjustManager.marks.filter((mark) => isLens(mark)));
  current = $derived(isLensId(this.marks[0]?.lens) ? this.marks[0].lens : undefined);
  strength = $derived(this.marks[0]?.opacity ?? 100);

  /** Looks for the faces once for each photo. */
  open() {
    const { assetId } = imageAdjustManager;
    if (!assetId || (assetId === this.#assetId && this.status !== 'failed')) {
      return this.#looking;
    }
    this.#assetId = assetId;
    this.faces = [];
    this.waiting = undefined;
    this.status = 'looking';
    this.#looking = getAssetMarkupFaces({ id: assetId })
      .then(({ faces }) => {
        if (this.#assetId === assetId) {
          this.faces = faces.map(({ eyes }) => eyes);
          this.status = 'ready';
        }
      })
      .catch((error: unknown) => {
        console.error('Failed to look for faces', error);
        if (this.#assetId === assetId) {
          this.status = 'failed';
        }
      });
    return this.#looking;
  }

  /** Forgets the photo: it may be edited again later, and its faces are quick to find. */
  close() {
    this.#assetId = undefined;
    this.#looking = undefined;
    this.waiting = undefined;
    this.faces = [];
    this.status = 'idle';
  }

  /** Another lens goes where the last one was, also when its eyes were moved. */
  async choose(lens?: LensId) {
    this.waiting = lens;
    if (lens && this.marks.length === 0) {
      await this.#looking;
      if (this.waiting !== lens) {
        return;
      }
    }
    this.waiting = undefined;
    const others = imageAdjustManager.marks.filter((mark) => !isLens(mark));
    const eyes = this.marks.length > 0 ? this.marks.map(({ points }) => points) : this.#eyes();
    const added = lens ? eyes.map((points) => this.#mark(lens, points)) : [];
    imageAdjustManager.marks = [...others, ...added];
    // On a face it needs no pulling, and the dots would hide what it looks like.
    imageAdjustManager.selectedMark = added.length > 0 && this.faces.length === 0 ? others.length : -1;
    imageAdjustManager.commitMarks(lens ? MarkupKind.Lens : 'erased');
  }

  setStrength(opacity: number, isDone = true) {
    this.#change({ opacity }, isDone);
  }

  setText(text: string, isDone = true) {
    this.text = text;
    this.#change({ text }, isDone);
  }

  #mark(lens: LensId, points: number[]): MarkupMark {
    const text = hasLensText(lens) ? { text: this.text } : {};
    return { kind: MarkupKind.Lens, lens, color: '#ffffff', width: 1, opacity: this.strength, points, ...text };
  }

  #change(values: Partial<MarkupMark>, isDone: boolean) {
    imageAdjustManager.marks = imageAdjustManager.marks.map((mark) => (isLens(mark) ? { ...mark, ...values } : mark));
    if (isDone) {
      imageAdjustManager.commitMarks('changed', `lens:${Object.keys(values).join(',')}`);
    }
  }

  /** Without a face it goes in the middle, for people to pull onto the eyes. */
  #eyes(): number[][] {
    if (this.faces.length > 0) {
      return this.faces;
    }
    const { view } = markupTools;
    const { x, y, width, height } = transformManager.region;
    const reach = Math.min(width, height) * 0.08;
    const angle = (-view.rotation * Math.PI) / 180;
    // What is mirrored on screen has its left eye on the right.
    const side = view.mirrorHorizontal === view.mirrorVertical ? 1 : -1;
    const [dx, dy] = [Math.cos(angle) * reach * side, Math.sin(angle) * reach * side];
    const [middleX, middleY] = [x + width / 2, y + height / 2];
    return [[...toPhoto(view, middleX - dx, middleY - dy), ...toPhoto(view, middleX + dx, middleY + dy)]];
  }
}

export const lensTools = new LensTools();
