import { decodeImage } from '@immich/native-core';
import { BadRequestException } from '@nestjs/common';
import { NEUTRAL_IMAGE_ADJUST } from 'src/gallery/dtos/image-adjust.dto.js';
import type { MarkupMark } from 'src/gallery/dtos/markup.dto.js';
import { bitmapPixels } from 'src/gallery/utils/image-adjust.js';
import { getMarkupDrawing, pictureIdsOf, readMarkup } from 'src/gallery/utils/markup.js';
import type { Bitmap } from 'src/types.js';

/** 2 x 1 pixels: opaque red, and nothing. */
const png = 'iVBORw0KGgoAAAANSUhEUgAAAAIAAAABCAYAAAD0In+KAAAAD0lEQVR4nGP4z8AARAwMAAz8Af9c/RSVAAAAAElFTkSuQmCC';

const mark = (kind: MarkupMark['kind'], points = [0.1, 0.2, 0.5, 0.6]): MarkupMark => ({
  kind,
  color: '#ff0000',
  width: 8,
  opacity: 100,
  points,
});

const lens = (extra: Partial<MarkupMark> = {}): MarkupMark => ({ ...mark('lens'), lens: 'big_eyes', ...extra });

const withSize = (width: number, height: number) => {
  const file = Buffer.from(png, 'base64');
  file.writeUInt32BE(width, 16);
  file.writeUInt32BE(height, 20);
  return file.toString('base64');
};

const decode = async () => (await decodeImage(Buffer.from(png, 'base64'), { profile: 'srgb', strict: true })) as Bitmap;

describe('readMarkup', () => {
  it('reads the marks and their pictures', () => {
    const marks = [mark('highlighter'), mark('arrow')];
    expect(readMarkup({ marks, highlight: png, ink: png })).toEqual({
      marks,
      highlight: Buffer.from(png, 'base64'),
      ink: Buffer.from(png, 'base64'),
    });
  });

  it('is nothing without marks', () => {
    expect(readMarkup({ marks: [], ink: png })).toBeUndefined();
  });

  it.each([
    ['a highlighter without its picture', { marks: [mark('highlighter')], ink: png }],
    ['a pen without its picture', { marks: [mark('pen')], highlight: png }],
    ['a JPEG', { marks: [mark('pen')], ink: Buffer.alloc(100, 0xff).toString('base64') }],
    ['an SVG', { marks: [mark('pen')], ink: Buffer.from(`<svg>${' '.repeat(50)}</svg>`).toString('base64') }],
    [
      'a file that is too short',
      { marks: [mark('pen')], ink: Buffer.from(png, 'base64').subarray(0, 20).toString('base64') },
    ],
    ['a picture of a size no browser makes', { marks: [mark('pen')], ink: withSize(60_000, 60_000) }],
    ['a picture without a size', { marks: [mark('pen')], ink: withSize(0, 10) }],
  ])('refuses %s', (_, dto) => {
    expect(() => readMarkup(dto)).toThrow(BadRequestException);
  });

  describe('lenses', () => {
    const bends = [{ points: [0.3, 0.6, 0.4, 0.6], across: 1, down: 0.5 }];

    it('takes one that only bends the photo, without a picture', () => {
      expect(readMarkup({ marks: [lens({ bends })] })).toEqual({
        marks: [lens({ bends })],
        highlight: null,
        ink: null,
      });
    });

    it('takes one that is drawn in either picture', () => {
      expect(readMarkup({ marks: [lens()], highlight: png })?.highlight).toBeInstanceOf(Buffer);
      expect(readMarkup({ marks: [lens()], ink: png })?.ink).toBeInstanceOf(Buffer);
    });

    it.each([
      ['one that does nothing', [lens()]],
      ['one without a name', [lens({ lens: undefined, bends })]],
      ['one with a single eye', [lens({ points: [0.1, 0.2], bends })]],
      ['more than a group photo needs', Array.from({ length: 21 }, () => lens({ bends }))],
    ])('refuses %s', (_, marks) => {
      expect(() => readMarkup({ marks })).toThrow(BadRequestException);
    });
  });

  it('refuses a sticker of your own that does not say which', () => {
    expect(() => readMarkup({ marks: [mark('picture', [0.5, 0.5])], ink: png })).toThrow('needs its sticker');
  });

  it('names each sticker of your own once', () => {
    const picture = (id: string) => ({ ...mark('picture', [0.5, 0.5]), picture: id });
    expect(pictureIdsOf([picture('a'), mark('pen'), picture('b'), picture('a')])).toEqual(['a', 'b']);
  });

  it('takes a picture of the largest size', () => {
    expect(readMarkup({ marks: [mark('pen')], ink: withSize(4096, 4096) })?.ink).toBeInstanceOf(Buffer);
  });
});

describe('getMarkupDrawing', () => {
  it('bends what the lenses say, in their order', () => {
    const marks = [
      lens({
        bends: [
          { points: [0.1, 0.2, 0.3, 0.4], across: 1, down: 0.5 },
          { points: [0.5, 0.6, 0.7, 0.8], across: 0.4, down: 0.4 },
        ],
      }),
      { ...mark('pen'), bends: [{ points: [0, 0, 1, 1], across: 1, down: 1 }] },
    ];
    expect(getMarkupDrawing({ marks, highlight: null, ink: null }, { width: 400, height: 200 }, 0).bends).toEqual([
      { x: 0.1, y: 0.2, edgeX: 0.3, edgeY: 0.4, across: 1, down: 0.5 },
      { x: 0.5, y: 0.6, edgeX: 0.7, edgeY: 0.8, across: 0.4, down: 0.4 },
    ]);
  });

  it('measures a magnifier in the pixels of the photo', () => {
    const marks = [mark('pen'), mark('magnifier', [0.5, 0.5, 0.5, 0.75])];
    expect(getMarkupDrawing({ marks, highlight: null, ink: null }, { width: 400, height: 200 }, 3)).toEqual({
      bends: [],
      loupes: [{ x: 0.5, y: 0.5, radius: 50 / 400 }],
      highlight: undefined,
      ink: undefined,
      straighten: 3,
    });
  });
});

describe('bitmapPixels', () => {
  const transform = { steps: [], fit: 'inside' } as any;

  it('draws on a photo whose colours are untouched', async () => {
    const markup = { marks: [mark('pen')], highlight: null, ink: Buffer.from(png, 'base64') };
    const plain = await bitmapPixels(await decode(), transform);
    const drawn = await bitmapPixels(await decode(), transform, { ...NEUTRAL_IMAGE_ADJUST, saturation: -100, markup });

    // The photo is red and clear like the drawing: without colour it would be grey, but the pen stays red.
    expect([...plain.data.subarray(0, 4)]).toEqual([255, 0, 0, 255]);
    expect([...drawn.data.subarray(0, 4)]).toEqual([255, 0, 0, 255]);
    const grey = await bitmapPixels(await decode(), transform, { ...NEUTRAL_IMAGE_ADJUST, saturation: -100 });
    expect(grey.data[0]).toBeLessThan(80);
  });
});
