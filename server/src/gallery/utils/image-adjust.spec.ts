import { NEUTRAL_IMAGE_ADJUST } from 'src/gallery/dtos/image-adjust.dto.js';
import { bitmapPixels, saveBitmap } from 'src/gallery/utils/image-adjust.js';
import type { Bitmap } from 'src/types.js';

// The arithmetic is tested in native/crates/native_core/tests/gallery.rs.
const encode = { format: 'jpeg', quality: 80, progressive: false, effort: 'medium', decodingTier: 0 } as const;
const transform = { steps: [], fit: 'inside' } as const;
const adjust = { ...NEUTRAL_IMAGE_ADJUST, invert: true };

describe('image adjust', () => {
  const bitmap = { save: vi.fn(), saveAdjusted: vi.fn(), pixels: vi.fn(), pixelsAdjusted: vi.fn() };
  const image = bitmap as unknown as Bitmap;

  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('should save through the adjustment only when there is one', async () => {
    const options = { ...transform, steps: [] };
    await saveBitmap(image, 'out.jpeg', encode, options);
    await saveBitmap(image, 'out.jpeg', encode, options, NEUTRAL_IMAGE_ADJUST);

    expect(bitmap.save).toHaveBeenCalledTimes(2);
    expect(bitmap.save).toHaveBeenCalledWith('out.jpeg', encode, options);
    expect(bitmap.saveAdjusted).not.toHaveBeenCalled();

    await saveBitmap(image, 'out.jpeg', encode, options, adjust);

    expect(bitmap.saveAdjusted).toHaveBeenCalledWith('out.jpeg', encode, options, adjust);
    expect(bitmap.save).toHaveBeenCalledTimes(2);
  });

  it('should read pixels through the adjustment only when there is one', async () => {
    const options = { ...transform, steps: [] };
    await bitmapPixels(image, options, NEUTRAL_IMAGE_ADJUST);
    expect(bitmap.pixels).toHaveBeenCalledWith(options);

    await bitmapPixels(image, options, adjust);
    expect(bitmap.pixelsAdjusted).toHaveBeenCalledWith(options, adjust);
    expect(bitmap.pixels).toHaveBeenCalledTimes(1);
  });
});
