import type { Encode, MarkupDrawing, Pixels, PortraitDrawing, Transform } from '@immich/native-core';
import { hasPortrait, isNeutralColor, type ImageAdjust } from 'src/gallery/dtos/image-adjust.dto.js';
import type { Markup } from 'src/gallery/dtos/markup.dto.js';
import { getMarkupDrawing } from 'src/gallery/utils/markup.js';
import type { Bitmap } from 'src/types.js';

/** Everything Gallery draws on a photo besides Immich's edits. */
export type RenderedAdjust = ImageAdjust & { depthMap?: Buffer; markup?: Markup };

/** Nothing for a photo without a blur or light, or whose depth map is gone: the rest of the edit is still drawn. */
const portraitOf = (adjust: RenderedAdjust): PortraitDrawing | undefined =>
  adjust.depthMap && hasPortrait(adjust)
    ? { portrait: adjust, depth: adjust.depthMap, straighten: adjust.straighten }
    : undefined;

const isDrawn = (adjust?: RenderedAdjust): adjust is RenderedAdjust =>
  !!adjust && (!isNeutralColor(adjust) || !!adjust.markup);

const drawingsOf = (adjust: RenderedAdjust, image: Bitmap): [PortraitDrawing?, MarkupDrawing?] => {
  const portrait = portraitOf(adjust);
  if (adjust.markup) {
    return [portrait, getMarkupDrawing(adjust.markup, image, adjust.straighten)];
  }
  return portrait ? [portrait] : [];
};

/**
The colour adjustment of an already edited and resized image, applied exactly as the web editor previews it. The
arithmetic is in native/crates/native_core/src/gallery.rs; keep it in step with `imageAdjustFilter` and `adjustPixels`
in web/src/lib/gallery/edit/image-adjust.ts, and portrait.rs beside it with portrait.ts. An adjusted image is SDR.
What is drawn with Markup comes last (markup.rs), so its colours stay what they are.
*/
export const saveBitmap = (
  image: Bitmap,
  output: string,
  encode: Encode,
  transform: Transform,
  adjust?: RenderedAdjust,
): Promise<void> =>
  isDrawn(adjust)
    ? image.saveAdjusted(output, encode, transform, adjust, ...drawingsOf(adjust, image))
    : image.save(output, encode, transform);

export const bitmapPixels = (image: Bitmap, transform: Transform, adjust?: RenderedAdjust): Promise<Pixels> =>
  isDrawn(adjust) ? image.pixelsAdjusted(transform, adjust, ...drawingsOf(adjust, image)) : image.pixels(transform);
