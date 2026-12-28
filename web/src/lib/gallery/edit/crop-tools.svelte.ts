import { imageAdjustManager } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
import { findStraighten } from '#lib/gallery/edit/straighten.ts';
import { transformManager } from '#lib/managers/edit/transform-manager.svelte.ts';

type Point = { mouseX: number; mouseY: number };

/** As small as Immich lets the crop's corners be dragged. */
const MIN_SIDE = 50;
/** A tap is not a box. */
const MIN_DRAG = 8;
/** Less than this is not worth softening the photo for. */
const STRAIGHT = 0.4;

const clamp = (value: number, max: number) => Math.min(Math.max(value, 0), max);

/** One side of a drawn box: from where the pointer went down to where it is, never too small and never outside. */
const side = (from: number, to: number, length: number) => {
  const size = Math.min(Math.max(Math.abs(to - from), MIN_SIDE), length);
  return { start: clamp(to < from ? from - size : from, length - size), size };
};

/**
What Gallery adds to Immich's crop: straightening, guide lines and a box drawn by hand. The straightening is one of the
values of the adjustment; the box is Immich's own crop region.
*/
class CropTools {
  /** The next drag over the photo draws the crop. */
  isDrawing = $state(false);
  /** The straighten slider is being moved, which is when lines to compare with help most. */
  isTurning = $state(false);
  autoResult = $state<'straight' | 'unclear'>();

  /** A mirrored photo turns the other way on screen than the original that is stored turned. */
  #sign = $derived(transformManager.mirrorHorizontal === transformManager.mirrorVertical ? 1 : -1);
  /** As the photo is seen: a higher number turns it clockwise. */
  degrees = $derived(this.toShown(imageAdjustManager.current.straighten));

  // `+ 0` because -0 would show, and count, as a change.
  toShown(degrees: number) {
    return degrees * this.#sign + 0;
  }

  straighten(shown: number) {
    this.autoResult = undefined;
    imageAdjustManager.current.straighten = shown * this.#sign + 0;
  }

  straightenAutomatically() {
    const sample = imageAdjustManager.levelSample;
    if (!sample) {
      return;
    }
    const degrees = findStraighten(sample);
    if (degrees === undefined) {
      this.autoResult = 'unclear';
      return;
    }
    const isStraight = Math.abs(degrees) < STRAIGHT;
    this.autoResult = isStraight ? 'straight' : undefined;
    imageAdjustManager.current.straighten = isStraight ? 0 : degrees;
    imageAdjustManager.commit('straighten');
  }

  /** Makes the box between two points the crop. A tap leaves the crop as it is. */
  drawBox(from: Point, to: Point) {
    const { width, height } = transformManager.previewImageSize;
    if (Math.hypot(to.mouseX - from.mouseX, to.mouseY - from.mouseY) < MIN_DRAG) {
      return false;
    }
    const across = side(clamp(from.mouseX, width), clamp(to.mouseX, width), width);
    const down = side(clamp(from.mouseY, height), clamp(to.mouseY, height), height);
    transformManager.hasChanges = true;
    transformManager.cropAspectRatio = 'free';
    transformManager.region = { x: across.start, y: down.start, width: across.size, height: down.size };
    // Immich eases the frame after a rotation; a drawn one has to keep up with the finger.
    transformManager.cropFrame?.classList.remove('transition');
    transformManager.draw();
    return true;
  }

  reset() {
    this.isDrawing = false;
    this.isTurning = false;
    this.autoResult = undefined;
  }
}

export const cropTools = new CropTools();
