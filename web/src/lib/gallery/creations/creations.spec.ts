import { encodeGif } from '#lib/gallery/create/gif.ts';
import { designOf, makesFor } from '#lib/gallery/creations/creation-design.ts';
import { creationReason, creationTitle, ruleName, ruleText } from '#lib/gallery/creations/creation-text.ts';
import { applyLook } from '#lib/gallery/creations/looks.ts';
import {
  CreationLook,
  CreationMake,
  CreationOften,
  CreationWhen,
  type CreationResponseDto,
  type CreationRuleResponseDto,
} from '@immich/sdk';
import type { MessageFormatter } from 'svelte-i18n';

const $t = ((key: string, options?: { values?: Record<string, unknown> }) =>
  options?.values ? `${key}(${Object.values(options.values).join(',')})` : key) as MessageFormatter;

const rule = (values: Partial<CreationRuleResponseDto> = {}): CreationRuleResponseDto => ({
  id: 'rule',
  fixedKey: null,
  name: 'Garden',
  when: CreationWhen.Words,
  personId: null,
  words: 'flowers in a garden',
  make: CreationMake.Collage,
  look: CreationLook.None,
  often: CreationOften.Week,
  isEnabled: true,
  ...values,
});

const creation = (values: Partial<CreationResponseDto> = {}): CreationResponseDto => ({
  id: 'creation',
  rule: null,
  when: CreationWhen.Trip,
  make: CreationMake.Collage,
  look: CreationLook.None,
  place: null,
  photos: [],
  createdAt: '2026-12-24T00:00:00.000Z',
  ...values,
});

const pixel = (look: CreationLook, ...color: [number, number, number]) => {
  const pixels = new Uint8ClampedArray([...color, 200]);
  applyLook(pixels, look);
  return [...pixels];
};

describe('looks', () => {
  it('leaves a photo as taken', () => {
    expect(pixel(CreationLook.None, 10, 120, 250)).toEqual([10, 120, 250, 200]);
  });

  it('is black and white in noir, with deeper shadows and brighter highlights', () => {
    const [red, green, blue] = pixel(CreationLook.Noir, 200, 30, 40);
    expect([green, blue]).toEqual([red, red]);
    expect(pixel(CreationLook.Noir, 60, 60, 60)[0]).toBeLessThan(60);
    expect(pixel(CreationLook.Noir, 200, 200, 200)[0]).toBeGreaterThan(200);
  });

  it('warms in golden and saturates in lively', () => {
    const [red, , blue] = pixel(CreationLook.Golden, 120, 120, 120);
    expect(red).toBeGreaterThan(blue + 20);
    const lively = pixel(CreationLook.Lively, 160, 100, 80);
    expect(lively[0] - lively[2]).toBeGreaterThan(80);
  });

  it.each(Object.values(CreationLook))('%s never touches the transparency', (look) => {
    expect(pixel(look, 12, 200, 130)[3]).toBe(200);
  });
});

describe('designs', () => {
  const tall = { width: 3000, height: 4000 };
  const wide = { width: 4000, height: 3000 };

  it('puts the place on a collage and uses every photo once', () => {
    const { design, order } = designOf({ make: CreationMake.Collage, place: 'Oslo' }, [tall, wide, wide, tall]);
    expect(design.title).toBe('Oslo');
    expect(new Set(order)).toEqual(new Set([0, 1, 2, 3]));
  });

  it('keeps then before now, above each other when both are wide', () => {
    const then = (sizes: (typeof tall)[]) => designOf({ make: CreationMake.ThenAndNow, place: null }, sizes);
    expect(then([wide, wide])).toMatchObject({ order: [0, 1], design: { layoutId: 'grid-2' } });
    expect(then([tall, wide])).toMatchObject({ order: [0, 1], design: { layoutId: 'grid-1' } });
  });

  it('keeps the order of a burst', () => {
    const { design, order } = designOf({ make: CreationMake.Strip, place: null }, [tall, wide, tall]);
    expect({ order, layoutId: design.layoutId }).toEqual({ order: [0, 1, 2], layoutId: 'booth' });
  });
});

describe('flipbooks', () => {
  // A browser reads the file back, so this does not repeat what the writer believes about the format.
  it('writes a GIF that browsers show in the right colors', async () => {
    const [width, height] = [60, 40];
    const plain = (red: number, green: number, blue: number) => ({
      width,
      height,
      data: new Uint8ClampedArray(
        Array.from({ length: width * height }, (_, index) =>
          index % width < 30 ? [red, green, blue, 255] : [20, 40, 60, 255],
        ).flat(),
      ),
    });
    const colors: [number, number, number][] = [
      [200, 40, 30],
      [30, 180, 60],
      [240, 240, 235],
    ];
    const file = encodeGif(
      colors.map((color) => plain(...color)),
      [0, 1, 2, 1],
      14,
    );
    const decoder = new ImageDecoder({ data: file, type: 'image/gif' });
    await decoder.tracks.ready;
    expect(decoder.tracks.selectedTrack).toMatchObject({ frameCount: 4, repetitionCount: Infinity });
    const canvas = new OffscreenCanvas(width, height);
    const context = canvas.getContext('2d', { willReadFrequently: true })!;
    for (const [frameIndex, color] of [0, 1, 2, 1].map((index) => colors[index]).entries()) {
      const { image } = await decoder.decode({ frameIndex });
      expect(image.duration).toBe(140_000);
      context.drawImage(image, 0, 0);
      const near = (actual: Uint8ClampedArray, expected: number[]) =>
        Math.max(...expected.map((value, channel) => Math.abs(value - actual[channel])));
      expect(near(context.getImageData(5, 5, 1, 1).data, color)).toBeLessThan(6);
      expect(near(context.getImageData(50, 30, 1, 1).data, [20, 40, 60])).toBeLessThan(6);
      image.close();
    }
  });
});

describe('texts', () => {
  it('offers a then and now only for one person or a place', () => {
    const offering = Object.values(CreationWhen).filter((when) => makesFor(when).includes(CreationMake.ThenAndNow));
    expect(offering).toEqual([CreationWhen.Person, CreationWhen.Place]);
  });

  it('offers a flipbook only for a burst', () => {
    const offering = Object.values(CreationWhen).filter((when) => makesFor(when).includes(CreationMake.Flipbook));
    expect(offering).toEqual([CreationWhen.Burst]);
  });

  it('names a rule by its key or as its author did', () => {
    expect(ruleName($t, rule())).toBe('Garden');
    expect(ruleName($t, rule({ fixedKey: 'photo_booth', name: '' }))).toBe('creation_fixed_photo_booth');
  });

  it('says what a rule does', () => {
    expect(ruleText($t, rule({ look: CreationLook.Film }))).toBe(
      'flowers in a garden · creation_make_collage · creation_look_film · creation_often_week',
    );
  });

  it('says why a creation is there', () => {
    expect(creationReason($t, creation({ place: 'Oslo' }))).toBe('creation_when_trip · Oslo');
    expect(creationReason($t, creation({ rule: rule() }))).toBe('creation_why_own(Garden)');
    expect(creationReason($t, creation({ rule: rule({ fixedKey: 'golden_hour' }) }))).toBe('creation_why_golden_hour');
  });

  it('calls a styled photo by its look', () => {
    expect(creationTitle($t, creation({ make: CreationMake.Styled, look: CreationLook.Noir }))).toBe(
      'creation_look_noir',
    );
    expect(creationTitle($t, creation({ make: CreationMake.Styled }))).toBe('creation_make_styled');
  });
});
