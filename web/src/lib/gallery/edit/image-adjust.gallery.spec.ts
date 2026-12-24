import { autoAdjust } from '#lib/gallery/edit/auto-adjust.ts';
import {
  ADJUST_VALUES,
  NEUTRAL_IMAGE_ADJUST,
  adjustPixels,
  isNeutralImageAdjust,
  needsPixels,
  type ImageAdjust,
} from '#lib/gallery/edit/image-adjust.ts';
import { LOOKS, LOOK_IDS, lookAdjust } from '#lib/gallery/edit/looks.ts';
import cases from '../../../../../native/crates/native_core/tests/fixtures/image_adjust.csv?raw';

const rgba = (rgb: number[]) =>
  new Uint8ClampedArray(rgb.flatMap((value, index) => (index % 3 === 2 ? [value, 255] : value)));
const photo = (pixel: (index: number) => number[], count = 2000) =>
  rgba(Array.from({ length: count }, (_, index) => pixel(index)).flat());

describe('adjustPixels', () => {
  // The server's Rust tests run the same file (native/crates/native_core/tests/gallery.rs).
  const [header, ...rows] = cases.trim().split('\n');
  const names = header.replace('# ', '').split(',');

  it('has the cases the server has', () => {
    expect(rows.length).toBeGreaterThan(40);
  });

  it.each(rows.map((row) => ({ name: row.split(',', 1)[0], row })))('draws "$name" as the server does', ({ row }) => {
    const cells = row.split(',');
    const cell = (name: string) => cells[names.indexOf(name)];
    const adjust: ImageAdjust = { ...NEUTRAL_IMAGE_ADJUST, invert: cell('invert') === '1' };
    for (const key of Object.keys(ADJUST_VALUES) as (keyof typeof ADJUST_VALUES)[]) {
      adjust[key] = Number(cell(key));
    }
    const pixels = rgba(cell('pixels').split(' ').map(Number));

    adjustPixels(pixels, Number(cell('width')), adjust);

    const expected = rgba(cell('expected').split(' ').map(Number));
    const furthest = Math.max(...expected.map((value, index) => Math.abs(value - pixels[index])));
    expect(furthest).toBeLessThanOrEqual(1);
  });

  it('puts the vignette around the crop', () => {
    const pixels = photo(() => [200, 200, 200], 100);
    const region = { x: 0, y: 0, width: 0.5, height: 0.5 };

    adjustPixels(pixels, 10, { ...NEUTRAL_IMAGE_ADJUST, vignette: 100 }, region);

    const at = (x: number, y: number) => pixels[(y * 10 + x) * 4];
    expect(at(2, 2)).toBe(200);
    expect(at(0, 0)).toBeLessThan(150);
    expect(at(4, 4)).toBeLessThan(150);
  });
});

describe('looks', () => {
  it.each(LOOK_IDS)('%s stays inside the range the server accepts', (id) => {
    for (const [key, value] of Object.entries(lookAdjust(id, 100))) {
      if (key === 'invert' || key === 'straighten') {
        continue;
      }
      const { min, max } = ADJUST_VALUES[key as keyof typeof ADJUST_VALUES];
      expect(value).toBeGreaterThanOrEqual(min);
      expect(value).toBeLessThanOrEqual(max);
    }
  });

  it('scales with its strength, and is nothing at zero', () => {
    expect(lookAdjust('mono', 50)).toMatchObject({ saturation: LOOKS.mono.saturation / 2 });
    expect(isNeutralImageAdjust(lookAdjust('noir', 0))).toBe(true);
  });

  it('keeps a film negative inverted', () => {
    expect(lookAdjust('warm', 100, true).invert).toBe(true);
  });

  it('is drawn when a CSS filter cannot show it', () => {
    expect(needsPixels(lookAdjust('mono', 100))).toBe(false);
    expect(needsPixels(lookAdjust('noir', 100))).toBe(true);
  });
});

describe('autoAdjust', () => {
  it('brightens a dark photo', () => {
    const { exposure, shadows } = autoAdjust(photo((i) => [i % 120, i % 110, i % 100]));
    expect(exposure).toBeGreaterThan(20);
    expect(shadows).toBeGreaterThan(0);
  });

  it('hardly touches a photo that uses the whole range', () => {
    const adjust = autoAdjust(photo((i) => [i % 256, (i * 7) % 256, (i * 13) % 256]));
    for (const key of Object.keys(ADJUST_VALUES) as (keyof typeof ADJUST_VALUES)[]) {
      expect(Math.abs(adjust[key]), key).toBeLessThanOrEqual(5);
    }
  });

  it('gives a flat photo contrast', () => {
    expect(autoAdjust(photo((i) => [100 + (i % 80), 100 + (i % 80), 105 + (i % 80)])).contrast).toBeGreaterThan(10);
  });

  it('warms a blue photo, and leaves a black and white one without color', () => {
    expect(autoAdjust(photo((i) => [90 + (i % 100), 100 + (i % 100), 125 + (i % 100)])).warmth).toBeGreaterThan(5);
    expect(autoAdjust(photo((i) => [i % 200, i % 200, i % 200]))).toMatchObject({ warmth: 0, vibrance: 0 });
  });

  it('works on the positive of a film negative', () => {
    const dark = photo((i) => [255 - (i % 120), 255 - (i % 110), 255 - (i % 100)]);
    expect(autoAdjust(dark, true)).toMatchObject({ invert: true, exposure: expect.any(Number) });
    expect(autoAdjust(dark, true).exposure).toBeGreaterThan(20);
  });

  it('has an answer for a photo without pixels', () => {
    expect(Object.values(autoAdjust(new Uint8ClampedArray())).some((value) => Number.isNaN(value))).toBe(false);
  });
});
