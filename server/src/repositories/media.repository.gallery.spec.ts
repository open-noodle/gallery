import { imageDimensions } from '@immich/native-core';
import { mkdtemp, open, readdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { Colorspace, ImageEffort, ImageFormat } from 'src/enum.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MediaRepository } from 'src/repositories/media.repository.js';
import type { Bitmap } from 'src/types.js';
import { automock } from 'test/utils.js';

// libvips maps a JPEG or WebP it decodes from a path. A thumbnail rewritten in place is truncated first, so a job
// still decoding the old file (the quality analysis or a person thumbnail reading the preview while a regeneration
// rewrites it) faults with SIGBUS and the whole server exits with code 135. The new file must replace the old one,
// leaving a reader of the old one its bytes.
const ppm = (width: number, height: number) =>
  Buffer.concat([Buffer.from(`P6 ${width} ${height} 255\n`), Buffer.alloc(width * height * 3, 150)]);

describe('MediaRepository (thumbnail rewrite)', () => {
  let sut: MediaRepository;
  let folder: string;

  beforeEach(async () => {
    // eslint-disable-next-line no-sparse-arrays
    sut = new MediaRepository(automock(LoggingRepository, { args: [, { getEnv: () => ({}) }], strict: false }));
    folder = await mkdtemp(join(tmpdir(), 'gallery-thumbnail-rewrite-'));
  });

  afterEach(async () => {
    await rm(folder, { recursive: true, force: true });
  });

  const options = {
    quality: 80,
    format: ImageFormat.Jpeg,
    effort: ImageEffort.Medium,
    progressive: false,
    decodingTier: 0,
  } as const;

  const thumbnail = async (size: number, output: string) => {
    using decoded = await sut.decodeImage(ppm(size, size), { profile: Colorspace.Srgb, strict: true });
    await sut.generateThumbnail(decoded, { ...options, size }, output);
  };

  it('leaves a reader of the previous file its bytes when the thumbnail is regenerated', async () => {
    const output = join(folder, 'asset_preview.jpeg');
    await thumbnail(64, output);

    const reader = await open(output, 'r');
    try {
      const { size: before } = await reader.stat();
      const head = Buffer.alloc(before);
      await reader.read(head, 0, before, 0);

      await thumbnail(32, output);

      const { size: after } = await reader.stat();
      const again = Buffer.alloc(before);
      await reader.read(again, 0, before, 0);
      expect(after).toBe(before);
      expect(again.equals(head)).toBe(true);
    } finally {
      await reader.close();
    }

    expect(await imageDimensions(output)).toMatchObject({ width: 32 });
    expect(await readdir(folder)).toEqual(['asset_preview.jpeg']);
  });

  it('leaves the previous thumbnail and no temporary file when encoding fails', async () => {
    const output = join(folder, 'asset_thumbnail.jpeg');
    await thumbnail(16, output);

    // An encoder that has written part of its file when it fails.
    const failing = {
      save: async (path: string) => {
        await writeFile(path, 'partial');
        throw new Error('encode failed');
      },
    } as unknown as Bitmap;
    await expect(sut.generateThumbnail(failing, { ...options, size: 16 }, output)).rejects.toThrow('encode failed');

    expect(await readdir(folder)).toEqual(['asset_thumbnail.jpeg']);
    expect(await imageDimensions(output)).toMatchObject({ width: 16 });
  });
});
