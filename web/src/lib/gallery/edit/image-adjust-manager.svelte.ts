import { autoAdjust } from '#lib/gallery/edit/auto-adjust.ts';
import {
  NEUTRAL_IMAGE_ADJUST,
  hasNeutralColors,
  imageAdjustFilter,
  isNeutralImageAdjust,
  isSameImageAdjust,
  needsPixels,
  type AdjustValue,
  type ImageAdjust,
} from '#lib/gallery/edit/image-adjust.ts';
import { isBending, isLensId } from '#lib/gallery/edit/lens.ts';
import { lookAdjust, type LookId } from '#lib/gallery/edit/looks.ts';
import { addStickerPictures } from '#lib/gallery/edit/mark-pictures.ts';
import { drawMarkup } from '#lib/gallery/edit/markup-drawing.ts';
import { isKnown, isLens, isMagnifier } from '#lib/gallery/edit/markup.ts';
import { PORTRAIT_KEYS, hasPortrait, type PortraitKey } from '#lib/gallery/edit/portrait.ts';
import type { Channel } from '#lib/gallery/edit/tones.ts';
import type { EditActions, EditToolManager } from '#lib/managers/edit/edit-manager.svelte.ts';
import { waitForWebsocketEvent } from '#lib/stores/websocket.ts';
import {
  editAsset,
  getAssetAdjust,
  getAssetMarkup,
  removeAssetAdjust,
  removeAssetEdits,
  removeAssetMarkup,
  updateAssetAdjust,
  updateAssetMarkup,
  type AssetImageAdjustResponseDto,
  type AssetResponseDto,
  type MarkupKind,
  type MarkupMark,
} from '@immich/sdk';

/** What a step in the history was made with. */
export type AdjustControl =
  | AdjustValue
  | Exclude<PortraitKey, 'lightX' | 'lightY' | 'lightSize'>
  | 'invert'
  | 'straighten'
  | 'markup'
  | 'look'
  | 'auto'
  | 'reset'
  | 'opened';
/** What was drawn, or what happened to something that was. */
export type MarkStep = MarkupKind | 'sticker' | 'changed' | 'erased';
type StepDetails = {
  look?: LookId;
  strength?: number;
  mark?: MarkStep;
  /** Changing the same thing of the same mark again changes its step. */
  group?: string;
};
export type AdjustStep = StepDetails & { control: AdjustControl; state: ImageAdjust; marks: MarkupMark[] };

const isSameMarks = (a: MarkupMark[], b: MarkupMark[]) => a === b || JSON.stringify(a) === JSON.stringify(b);

const complete = (adjust: AssetImageAdjustResponseDto): ImageAdjust => ({
  ...NEUTRAL_IMAGE_ADJUST,
  ...Object.fromEntries(Object.entries(adjust).filter(([, value]) => value !== undefined && value !== null)),
});

/**
The Adjust panel's state: the slider values, saved through `PUT /assets/{id}/adjust` (stored beside asset_edit, not in
it, so stock Immich clients never see an action they cannot decode), and the steps that led to them. The steps last as
long as the editor is open: the server keeps only the result.
*/
export class ImageAdjustManager {
  /** Which part of the transform panel shows: the Adjust sliders, the blur and lights, the lenses, Markup or Crop. */
  mode = $state<'edit' | 'portrait' | 'lenses' | 'markup' | 'crop'>('edit');
  assetId = $state<string>();
  /** Faces are found in the photo as it is shown, so they are only where the original has them without a crop. */
  isUncropped = $state(false);

  current = $state<ImageAdjust>({ ...NEUTRAL_IMAGE_ADJUST });

  /** The adjustment the server holds, so an unchanged panel saves nothing. */
  #saved = $state<ImageAdjust>({ ...NEUTRAL_IMAGE_ADJUST });

  /** What is drawn on the photo, the lowest first. Never changed in place: a step in the history keeps its own list. */
  marks = $state.raw<MarkupMark[]>([]);
  /** The mark that is being changed, by its place in the list; -1 for none. Another step can have others there. */
  selectedMark = $state(-1);
  #savedMarks = $state.raw<MarkupMark[]>([]);
  /** Saving would replace what is drawn already, so nothing can be drawn while that is not known. */
  canMarkUp = $state(false);

  steps = $state.raw<AdjustStep[]>([{ control: 'opened', state: { ...NEUTRAL_IMAGE_ADJUST }, marks: [] }]);
  position = $state(0);

  /** Shows the photo without the adjustment while the compare button is held. */
  isComparing = $state(false);
  /** Shows how near everything is instead of the photo, until something is changed. */
  isShowingDepth = $state(false);
  /** The colors the preview shows. This never changes the saved photo. */
  channels = $state<Record<Channel, boolean>>({ red: true, green: true, blue: true });
  /** A small copy of the untouched photo for the looks, the histogram and Auto; `null` until it has loaded. */
  sample = $state.raw<ImageData | null>(null);
  /** A larger copy, in which a horizon can still be found. */
  levelSample = $state.raw<ImageData | null>(null);
  /** The preview has the photo's pixels, so it can show what no CSS filter can. */
  hasPixels = $state(false);
  /** The browser may not read the pixels of a photo that a storage host serves without allowing it. */
  isPixelsBlocked = $state(false);

  hasAdjustChanges = $derived(!isSameImageAdjust(this.current, this.#saved));
  hasMarkupChanges = $derived(!isSameMarks(this.marks, this.#savedMarks));
  hasChanges = $derived(this.hasAdjustChanges || this.hasMarkupChanges);
  /** What is drawn upright has to be drawn again when the photo turns under it. */
  isStraightenChanged = $derived(this.current.straighten !== this.#saved.straighten);
  canReset = $derived(!isNeutralImageAdjust(this.current) || this.marks.length > 0);
  hasColors = $derived(!hasNeutralColors(this.current));
  hasPortrait = $derived(hasPortrait(this.current));
  canUndo = $derived(this.position > 0);
  canRedo = $derived(this.position < this.steps.length - 1);
  step = $derived(this.steps[this.position]);

  needsPixels = $derived(
    needsPixels(this.current) ||
      Object.values(this.channels).includes(false) ||
      this.marks.some((mark) => isMagnifier(mark) || (isLensId(mark.lens) && isBending(mark.lens))),
  );
  /** The drawn preview covers the photo; otherwise the CSS filter shows the adjustment. */
  isDrawn = $derived(this.hasPixels && (this.needsPixels || this.isShowingDepth) && !this.isComparing);
  filter = $derived.by(() => {
    if (this.isComparing) {
      return '';
    }
    return this.isDrawn ? 'opacity(0)' : imageAdjustFilter(this.current);
  });

  async load(assetId: string) {
    this.assetId = assetId;
    this.canMarkUp = false;
    this.#open(NEUTRAL_IMAGE_ADJUST, []);
    const [adjust, markup] = await Promise.all([
      getAssetAdjust({ id: assetId }).catch((error: unknown) => {
        console.error('Failed to load the image adjustment', error);
      }),
      getAssetMarkup({ id: assetId })
        .then(async (markup) => {
          await addStickerPictures(markup.pictures ?? []);
          return markup;
        })
        .catch((error: unknown) => {
          console.error('Failed to load what is drawn on the photo', error);
        }),
    ]);
    if (this.assetId === assetId) {
      this.canMarkUp = !!markup && markup.marks.every((mark) => isKnown(mark));
      this.#open(adjust ? complete(adjust) : NEUTRAL_IMAGE_ADJUST, markup?.marks ?? []);
    }
  }

  /** Writes the adjustment if it changed; resolves once the server has stored it (the edit job runs after). */
  async save(assetId: string): Promise<boolean> {
    if (!this.hasAdjustChanges) {
      return false;
    }

    const adjust = { ...this.current };
    await (isNeutralImageAdjust(adjust)
      ? removeAssetAdjust({ id: assetId })
      : updateAssetAdjust({ id: assetId, assetImageAdjustDto: adjust }));
    this.#saved = adjust;
    return true;
  }

  /** What is drawn, with the pictures of it; nothing when nothing is. */
  async drawMarkup() {
    // One that is still being typed can be empty.
    const marks = this.marks.filter((mark) => isLens(mark) || mark.text === undefined || mark.text.trim() !== '');
    return marks.length > 0 ? drawMarkup(marks, this.current.straighten) : undefined;
  }

  async saveMarkup(assetId: string) {
    const { marks } = this;
    const markup = await this.drawMarkup();
    await (markup ? updateAssetMarkup({ id: assetId, assetMarkupDto: markup }) : removeAssetMarkup({ id: assetId }));
    this.#savedMarks = marks;
  }

  /**
  Adds what is on screen to the history. Moving the same control again changes its step instead of adding one, and a
  new step after an undo drops the steps that were undone.
  */
  commit(control: AdjustControl, details: StepDetails = {}) {
    this.isShowingDepth = false;
    if (isSameImageAdjust(this.step.state, this.current) && isSameMarks(this.step.marks, this.marks)) {
      return;
    }
    const step = { control, ...details, state: { ...this.current }, marks: this.marks };
    const isSame =
      this.position > 0 &&
      this.step.control === control &&
      this.step.look === details.look &&
      (control !== 'markup' || (!!details.group && this.step.group === details.group));
    const kept = isSame ? this.position : this.position + 1;
    this.steps = [...this.steps.slice(0, kept), step];
    this.position = kept;
  }

  jumpTo(position: number) {
    if (position < 0 || position >= this.steps.length) {
      return;
    }
    this.isShowingDepth = false;
    this.position = position;
    this.current = { ...this.steps[position].state };
    this.marks = this.steps[position].marks;
    this.selectedMark = -1;
  }

  commitMarks(mark: MarkStep, group?: string) {
    this.commit('markup', { mark, group });
  }

  undo() {
    this.jumpTo(this.position - 1);
  }

  redo() {
    this.jumpTo(this.position + 1);
  }

  applyLook(look: LookId, strength = 100) {
    this.current = this.#recolored(lookAdjust(look, strength, this.current.invert));
    this.commit('look', { look, strength });
  }

  applyAuto() {
    if (this.sample) {
      this.current = this.#recolored(autoAdjust(this.sample.data, this.current.invert));
      this.commit('auto');
    }
  }

  /** Back to the photo's own colors. */
  removeLook() {
    this.current = this.#recolored(NEUTRAL_IMAGE_ADJUST);
    this.commit('reset');
  }

  resetAllChanges() {
    this.current = { ...NEUTRAL_IMAGE_ADJUST };
    this.marks = [];
    this.selectedMark = -1;
    this.commit('reset');
  }

  reset() {
    this.mode = 'edit';
    this.assetId = undefined;
    this.isUncropped = false;
    this.isShowingDepth = false;
    this.isComparing = false;
    this.channels = { red: true, green: true, blue: true };
    this.sample = null;
    this.levelSample = null;
    this.hasPixels = false;
    this.isPixelsBlocked = false;
    this.canMarkUp = false;
    this.#open(NEUTRAL_IMAGE_ADJUST, []);
  }

  /** Colors that are chosen as a whole leave the photo as straight as it is, and its blur and light. */
  #recolored(colors: ImageAdjust): ImageAdjust {
    const portrait = Object.fromEntries(PORTRAIT_KEYS.map((key) => [key, this.current[key]]));
    return { ...colors, ...portrait, straighten: this.current.straighten };
  }

  #open(adjust: ImageAdjust, marks: MarkupMark[]) {
    this.current = { ...adjust };
    this.#saved = { ...adjust };
    this.marks = marks;
    this.selectedMark = -1;
    this.#savedMarks = marks;
    this.steps = [{ control: 'opened', state: { ...adjust }, marks }];
    this.position = 0;
  }
}

export const imageAdjustManager = new ImageAdjustManager();

const EDIT_READY_TIMEOUT = 10_000;

const editReady = (assetId: string) =>
  waitForWebsocketEvent('AssetEditReadyV2', (event) => event.asset.id === assetId, EDIT_READY_TIMEOUT);

// Order-insensitive, and blind to the ids the server adds, so the edits the tool opened with compare equal to the
// same edits rebuilt from its state.
const editsKey = (edits: EditActions) =>
  JSON.stringify(
    edits.map(({ action, parameters }) => [action, Object.entries(parameters).sort(([a], [b]) => a.localeCompare(b))]),
  );

/**
The transform tool with the Adjust panel folded in, as EditManager sees it: changes, reset and save cover both.
Saving writes what is drawn, then the adjustment, then crop/rotate/mirror, each only if it changed, and waits for the
edit job of one before saving the next, so two jobs never render the same asset at once. EditManager waits for the first edit-ready event, so
this resolves only after the last job is done.
*/
export const withImageAdjust = (transform: EditToolManager, adjust = imageAdjustManager): EditToolManager => {
  // `hasChanges` alone misses "Reset changes", which reverts the tool without counting as a change.
  let opened = editsKey([]);
  let openedTurns = opened;
  const turnsKey = (edits: EditActions) => editsKey(edits.filter(({ action }) => action !== 'crop'));
  const transformChanged = () => transform.hasChanges || editsKey(transform.edits) !== opened;

  return {
    async onActivate(asset: AssetResponseDto, edits: EditActions) {
      opened = editsKey(edits);
      openedTurns = turnsKey(edits);
      adjust.isUncropped = edits.length === 0;
      await Promise.all([transform.onActivate(asset, edits), adjust.load(asset.id)]);
    },
    onDeactivate() {
      transform.onDeactivate();
      adjust.reset();
    },
    async resetAllChanges() {
      await transform.resetAllChanges();
      adjust.resetAllChanges();
    },
    get hasChanges() {
      return transform.hasChanges || adjust.hasChanges;
    },
    get canReset() {
      return transform.canReset || adjust.canReset;
    },
    get edits() {
      return transform.edits;
    },
    async save(assetId: string) {
      const hasTurned = adjust.isStraightenChanged || turnsKey(transform.edits) !== openedTurns;
      const saveMarkup = adjust.hasMarkupChanges || (adjust.marks.length > 0 && hasTurned);
      const saveAdjust = adjust.hasAdjustChanges;
      // Immich's own path whenever nothing of Gallery's changed, as an unchanged Save did before.
      const saveTransform = (!saveMarkup && !saveAdjust) || transformChanged();

      const saves: (() => Promise<unknown>)[] = [];
      if (saveMarkup) {
        saves.push(() => adjust.saveMarkup(assetId));
      }
      if (saveAdjust) {
        saves.push(() => adjust.save(assetId));
      }
      if (saveTransform) {
        const { edits } = transform;
        saves.push(async () => {
          await (edits.length === 0
            ? removeAssetEdits({ id: assetId })
            : editAsset({ id: assetId, assetEditsCreateDto: { edits } }));
          opened = editsKey(edits);
          openedTurns = turnsKey(edits);
        });
      }

      for (const save of saves) {
        // EditManager's own listener waits for the first job, so with more than one each has to be waited for here.
        const ready = saves.length > 1 ? editReady(assetId) : undefined;
        // Handled below; without this a failed save would leave the timeout as an unhandled rejection.
        ready?.catch(() => {});
        await save();
        await ready;
      }
    },
  };
};
