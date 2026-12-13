import { mkdtemp, open, readdir, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import sharp from 'sharp';
import { Colorspace, ImageFormat } from 'src/enum.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MediaRepository } from 'src/repositories/media.repository.js';
import { automock } from 'test/utils.js';

// libvips maps a JPEG or WebP it decodes from a path. A thumbnail rewritten in place is truncated first, so a job
// still decoding the old file (the quality analysis or a person thumbnail reading the preview while a regeneration
// rewrites it) faults with SIGBUS and the whole server exits with code 135. The new file must replace the old one,
// leaving a reader of the old one its bytes.
const bitmap = (width: number, height: number) =>
  sharp({ create: { width, height, channels: 3, background: { r: 200, g: 100, b: 50 } } })
    .raw()
    .toBuffer({ resolveWithObject: true });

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
    colorspace: Colorspace.Srgb,
    format: ImageFormat.Jpeg,
    quality: 80,
    processInvalidImages: false,
    progressive: false,
    decodingTier: 0,
  } as const;

  it('leaves a reader of the previous file its bytes when the thumbnail is regenerated', async () => {
    const output = join(folder, 'asset_preview.jpeg');
    await sut.generateThumbnail(await bitmap(64, 64), { ...options, size: 64 }, output);

    const reader = await open(output, 'r');
    try {
      const { size: before } = await reader.stat();
      const head = Buffer.alloc(before);
      await reader.read(head, 0, before, 0);

      await sut.generateThumbnail(await bitmap(32, 32), { ...options, size: 32 }, output);

      const { size: after } = await reader.stat();
      const again = Buffer.alloc(before);
      await reader.read(again, 0, before, 0);
      expect(after).toBe(before);
      expect(again.equals(head)).toBe(true);
    } finally {
      await reader.close();
    }

    const { width } = await sharp(output).metadata();
    expect(width).toBe(32);
    expect(await readdir(folder)).toEqual(['asset_preview.jpeg']);
  });

  it('leaves the previous thumbnail and no temporary file when encoding fails', async () => {
    const output = join(folder, 'asset_thumbnail.webp');
    await sut.generateThumbnail(await bitmap(16, 16), { ...options, format: ImageFormat.Webp, size: 16 }, output);

    const broken = { data: Buffer.alloc(3), info: { width: 16, height: 16, channels: 3 as const } };
    await expect(
      sut.generateThumbnail(broken, { ...options, format: ImageFormat.Webp, size: 16 }, output),
    ).rejects.toThrow();

    expect(await readdir(folder)).toEqual(['asset_thumbnail.webp']);
    const { width } = await sharp(output).metadata();
    expect(width).toBe(16);
  });
});
