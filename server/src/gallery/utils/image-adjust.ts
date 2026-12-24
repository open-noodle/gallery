import type { Encode, Pixels, Transform } from '@immich/native-core';
import { isNeutralImageAdjust, type ImageAdjust } from 'src/gallery/dtos/image-adjust.dto.js';
import type { Bitmap } from 'src/types.js';

/**
The colour adjustment of an already edited and resized image, applied exactly as the web editor previews it. The
arithmetic is in native/crates/native_core/src/gallery.rs; keep it in step with `imageAdjustFilter` and `adjustPixels`
in web/src/lib/gallery/edit/image-adjust.ts. An adjusted image is SDR.
*/
export const saveBitmap = (
  image: Bitmap,
  output: string,
  encode: Encode,
  transform: Transform,
  adjust?: ImageAdjust,
): Promise<void> =>
  adjust && !isNeutralImageAdjust(adjust)
    ? image.saveAdjusted(output, encode, transform, adjust)
    : image.save(output, encode, transform);

export const bitmapPixels = (image: Bitmap, transform: Transform, adjust?: ImageAdjust): Promise<Pixels> =>
  adjust && !isNeutralImageAdjust(adjust) ? image.pixelsAdjusted(transform, adjust) : image.pixels(transform);
