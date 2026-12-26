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
import { lookAdjust, type LookId } from '#lib/gallery/edit/looks.ts';
import { PORTRAIT_KEYS, hasPortrait, type PortraitKey } from '#lib/gallery/edit/portrait.ts';
import type { Channel } from '#lib/gallery/edit/tones.ts';
import type { EditActions, EditToolManager } from '#lib/managers/edit/edit-manager.svelte.ts';
import { waitForWebsocketEvent } from '#lib/stores/websocket.ts';
import {
  editAsset,
  getAssetAdjust,
  removeAssetAdjust,
  removeAssetEdits,
  updateAssetAdjust,
  type AssetImageAdjustResponseDto,
  type AssetResponseDto,
} from '@immich/sdk';

/** What a step in the history was made with. */
export type AdjustControl =
  | AdjustValue
  | Exclude<PortraitKey, 'lightX' | 'lightY' | 'lightSize'>
  | 'invert'
  | 'straighten'
  | 'look'
  | 'auto'
  | 'reset'
  | 'opened';
export type AdjustStep = { control: AdjustControl; look?: LookId; strength?: number; state: ImageAdjust };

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
  /** Which part of the transform panel shows: the Adjust sliders, the blur and lights, or Immich's crop grid. */
  mode = $state<'edit' | 'portrait' | 'crop'>('edit');
  assetId = $state<string>();
  /** Faces are found in the photo as it is shown, so they are only where the original has them without a crop. */
  isUncropped = $state(false);

  current = $state<ImageAdjust>({ ...NEUTRAL_IMAGE_ADJUST });

  /** The adjustment the server holds, so an unchanged panel saves nothing. */
  #saved = $state<ImageAdjust>({ ...NEUTRAL_IMAGE_ADJUST });

  steps = $state<AdjustStep[]>([{ control: 'opened', state: { ...NEUTRAL_IMAGE_ADJUST } }]);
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

  hasChanges = $derived(!isSameImageAdjust(this.current, this.#saved));
  canReset = $derived(!isNeutralImageAdjust(this.current));
  hasColors = $derived(!hasNeutralColors(this.current));
  hasPortrait = $derived(hasPortrait(this.current));
  canUndo = $derived(this.position > 0);
  canRedo = $derived(this.position < this.steps.length - 1);
  step = $derived(this.steps[this.position]);

  needsPixels = $derived(needsPixels(this.current) || Object.values(this.channels).includes(false));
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
    this.#open(NEUTRAL_IMAGE_ADJUST);
    try {
      this.#open(complete(await getAssetAdjust({ id: assetId })));
    } catch (error) {
      console.error('Failed to load the image adjustment', error);
    }
  }

  /** Writes the adjustment if it changed; resolves once the server has stored it (the edit job runs after). */
  async save(assetId: string): Promise<boolean> {
    if (!this.hasChanges) {
      return false;
    }

    const adjust = { ...this.current };
    await (isNeutralImageAdjust(adjust)
      ? removeAssetAdjust({ id: assetId })
      : updateAssetAdjust({ id: assetId, assetImageAdjustDto: adjust }));
    this.#saved = adjust;
    return true;
  }

  /**
  Adds what is on screen to the history. Moving the same control again changes its step instead of adding one, and a
  new step after an undo drops the steps that were undone.
  */
  commit(control: AdjustControl, details: Pick<AdjustStep, 'look' | 'strength'> = {}) {
    this.isShowingDepth = false;
    if (isSameImageAdjust(this.step.state, this.current)) {
      return;
    }
    const step = { control, ...details, state: { ...this.current } };
    const isSame = this.position > 0 && this.step.control === control && this.step.look === details.look;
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
    this.#open(NEUTRAL_IMAGE_ADJUST);
  }

  /** Colors that are chosen as a whole leave the photo as straight as it is, and its blur and light. */
  #recolored(colors: ImageAdjust): ImageAdjust {
    const portrait = Object.fromEntries(PORTRAIT_KEYS.map((key) => [key, this.current[key]]));
    return { ...colors, ...portrait, straighten: this.current.straighten };
  }

  #open(adjust: ImageAdjust) {
    this.current = { ...adjust };
    this.#saved = { ...adjust };
    this.steps = [{ control: 'opened', state: { ...adjust } }];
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
Saving writes the adjustment first and, when crop/rotate/mirror changed too, waits for its edit job before saving
those, so the two jobs never render the same asset at once. EditManager waits for the first edit-ready event, so
this resolves only after the last job is done.
*/
export const withImageAdjust = (transform: EditToolManager, adjust = imageAdjustManager): EditToolManager => {
  // `hasChanges` alone misses "Reset changes", which reverts the tool without counting as a change.
  let opened = editsKey([]);
  const transformChanged = () => transform.hasChanges || editsKey(transform.edits) !== opened;

  return {
    async onActivate(asset: AssetResponseDto, edits: EditActions) {
      opened = editsKey(edits);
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
      const saveAdjust = adjust.hasChanges;
      // Immich's own path whenever the adjustment alone did not change, as an unchanged Save did before.
      const saveTransform = !saveAdjust || transformChanged();

      if (saveAdjust) {
        const adjusted = saveTransform ? editReady(assetId) : undefined;
        // Handled below; without this a failed save would leave the timeout as an unhandled rejection.
        adjusted?.catch(() => {});
        await adjust.save(assetId);
        await adjusted;
      }

      if (saveTransform) {
        // EditManager's own listener has already seen the adjustment's event, so wait for this job here.
        const edited = saveAdjust ? editReady(assetId) : undefined;
        edited?.catch(() => {});
        const { edits } = transform;
        await (edits.length === 0
          ? removeAssetEdits({ id: assetId })
          : editAsset({ id: assetId, assetEditsCreateDto: { edits } }));
        await edited;
        opened = editsKey(edits);
      }
    },
  };
};
