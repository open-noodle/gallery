import { PNG } from 'pngjs';
import { AssetEditAction } from 'src/dtos/editing.dto.js';
import { Colorspace } from 'src/enum.js';
import { NEUTRAL_IMAGE_ADJUST } from 'src/gallery/dtos/image-adjust.dto.js';
import { bitmapPixels } from 'src/gallery/utils/image-adjust.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MediaRepository } from 'src/repositories/media.repository.js';
import { automock } from 'test/utils.js';

// The colour adjustment through MediaRepository's real image pipeline: it runs on the output of the edit and resize.
const solidPng = ([r, g, b, alpha = 255]: number[], width = 10, height = 10) => {
  const png = new PNG({ width, height });
  for (let i = 0; i < png.data.length; i += 4) {
    png.data.set([r, g, b, alpha], i);
  }
  return PNG.sync.write(png);
};

describe('MediaRepository (image adjust)', () => {
  let sut: MediaRepository;

  const decode = (png: Buffer, profile: Colorspace = Colorspace.Srgb) =>
    sut.decodeImage(png, { profile, strict: true });
  const expectPixel = ({ data }: { data: Buffer }, expected: number[]) => {
    for (const [i, value] of expected.entries()) {
      expect(Math.abs(data[i] - value)).toBeLessThanOrEqual(1);
    }
  };

  beforeEach(() => {
    // eslint-disable-next-line no-sparse-arrays
    sut = new MediaRepository(automock(LoggingRepository, { args: [, { getEnv: () => ({}) }], strict: false }));
  });

  it('should adjust the output of a wide-gamut decode', async () => {
    using image = await decode(solidPng([200, 200, 200]), Colorspace.P3);

    const result = await bitmapPixels(image, sut['transform']({}), { ...NEUTRAL_IMAGE_ADJUST, contrast: 50 });

    expectPixel(result, [236, 236, 236]);
  });

  it('should keep semi-transparent pixels as straight alpha', async () => {
    using image = await decode(solidPng([100, 50, 200, 128]));

    const result = await bitmapPixels(image, sut['transform']({ size: 5 }), { ...NEUTRAL_IMAGE_ADJUST, invert: true });

    expectPixel(result, [155, 205, 55, 128]);
  });

  it('should adjust after cropping, and not count as a spatial edit', async () => {
    using image = await decode(solidPng([100, 100, 100], 20, 10));

    const edits = [{ action: AssetEditAction.Crop, parameters: { x: 0, y: 0, width: 8, height: 6 } } as const];
    const result = await bitmapPixels(image, sut['transform']({ edits }), { ...NEUTRAL_IMAGE_ADJUST, exposure: 50 });

    expect([result.width, result.height]).toEqual([8, 6]);
    expectPixel(result, [150, 150, 150]);
  });

  it('should apply the adjustment to the thumbhash', async () => {
    using image = await decode(solidPng([30, 30, 30], 50, 50));
    const plain = await sut.generateThumbhash(image, {});
    const inverted = await sut.generateThumbhash(image, { adjust: { ...NEUTRAL_IMAGE_ADJUST, invert: true } });

    expect(Buffer.compare(plain, inverted)).not.toBe(0);
  });
});
