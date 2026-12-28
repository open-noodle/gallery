import { imageAdjustManager } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
import { currentView } from '#lib/gallery/edit/markup-drawing.ts';
import { MarkupTools, type MarkupTarget } from '#lib/gallery/edit/markup-tools.svelte.ts';
import { transformManager } from '#lib/managers/edit/transform-manager.svelte.ts';

/** The photo in the editor. What is drawn belongs to `imageAdjustManager`, whose history it is part of. */
const photo: MarkupTarget = {
  get marks() {
    return imageAdjustManager.marks;
  },
  set marks(marks) {
    imageAdjustManager.marks = marks;
  },
  get selectedMark() {
    return imageAdjustManager.selectedMark;
  },
  set selectedMark(index) {
    imageAdjustManager.selectedMark = index;
  },
  commitMarks: (mark, group) => imageAdjustManager.commitMarks(mark, group),
  get view() {
    return currentView(imageAdjustManager.current.straighten);
  },
  get isLenses() {
    return imageAdjustManager.mode === 'lenses';
  },
  /** What the crop keeps. */
  get region() {
    return transformManager.region;
  },
  // The page turns and moves the frame with CSS.
  positionOf(event) {
    const { mouseX, mouseY } = transformManager.getMousePosition(event);
    return [mouseX, mouseY];
  },
  get magnifier() {
    if (imageAdjustManager.isPixelsBlocked) {
      return 'blocked';
    }
    return imageAdjustManager.hasPixels ? 'ready' : 'waiting';
  },
};

export const markupTools = new MarkupTools(photo);
