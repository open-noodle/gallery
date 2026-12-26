import type { Encode, Pixels, PortraitDrawing, Transform } from '@immich/native-core';
import { hasPortrait, isNeutralColor, type ImageAdjust } from 'src/gallery/dtos/image-adjust.dto.js';
import type { Bitmap } from 'src/types.js';

type RenderedAdjust = ImageAdjust & { depthMap?: Buffer };

/** Nothing for a photo without a blur or light, or whose depth map is gone: the rest of the edit is still drawn. */
const portraitOf = (adjust: RenderedAdjust): [] | [PortraitDrawing] =>
  adjust.depthMap && hasPortrait(adjust)
    ? [{ portrait: adjust, depth: adjust.depthMap, straighten: adjust.straighten }]
    : [];

/**
The colour adjustment of an already edited and resized image, applied exactly as the web editor previews it. The
arithmetic is in native/crates/native_core/src/gallery.rs; keep it in step with `imageAdjustFilter` and `adjustPixels`
in web/src/lib/gallery/edit/image-adjust.ts, and portrait.rs beside it with portrait.ts. An adjusted image is SDR.
*/
export const saveBitmap = (
  image: Bitmap,
  output: string,
  encode: Encode,
  transform: Transform,
  adjust?: RenderedAdjust,
): Promise<void> =>
  adjust && !isNeutralColor(adjust)
    ? image.saveAdjusted(output, encode, transform, adjust, ...portraitOf(adjust))
    : image.save(output, encode, transform);

export const bitmapPixels = (image: Bitmap, transform: Transform, adjust?: RenderedAdjust): Promise<Pixels> =>
  adjust && !isNeutralColor(adjust)
    ? image.pixelsAdjusted(transform, adjust, ...portraitOf(adjust))
    : image.pixels(transform);
