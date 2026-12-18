import { decodeImage } from '@immich/native-core';
import { randomUUID } from 'node:crypto';
import { readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

/** Photographs only: no SVG, PDF or other formats whose loaders do more than decode pixels. */
const SIGNATURES: { format: string; matches: (file: Buffer) => boolean }[] = [
  { format: 'jpeg', matches: (file) => file[0] === 0xff && file[1] === 0xd8 && file[2] === 0xff },
  {
    format: 'png',
    matches: (file) => file.subarray(0, 8).equals(Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a])),
  },
  { format: 'gif', matches: (file) => file.subarray(0, 4).toString('latin1') === 'GIF8' },
  {
    format: 'webp',
    matches: (file) =>
      file.subarray(0, 4).toString('latin1') === 'RIFF' && file.subarray(8, 12).toString('latin1') === 'WEBP',
  },
  {
    format: 'heif',
    matches: (file) =>
      file.subarray(4, 8).toString('latin1') === 'ftyp' &&
      ['heic', 'heix', 'hevc', 'heim', 'heis', 'mif1', 'msf1', 'avif'].includes(
        file.subarray(8, 12).toString('latin1'),
      ),
  },
  {
    format: 'tiff',
    matches: (file) => ['II*\0', 'MM\0*'].includes(file.subarray(0, 4).toString('latin1')),
  },
];

export const portraitFormat = (file: Buffer) => SIGNATURES.find(({ matches }) => matches(file))?.format;

/**
A family tree portrait: the centre square of the photo, upright, at most `size` pixels a side, as a JPEG. Throws when
the file is not a photograph the image library can decode.
*/
export const toPortraitJpeg = async (file: Buffer, size: number): Promise<Buffer> => {
  if (!portraitFormat(file)) {
    throw new Error('Unsupported format');
  }

  const bitmap = await decodeImage(file, { profile: 'srgb', strict: true });
  const output = join(tmpdir(), `gallery-portrait-${randomUUID()}.jpg`);
  try {
    const side = Math.min(bitmap.width, bitmap.height);
    const crop = {
      left: Math.floor((bitmap.width - side) / 2),
      top: Math.floor((bitmap.height - side) / 2),
      width: side,
      height: side,
    };
    await bitmap.save(
      output,
      { format: 'jpeg', quality: 82, progressive: false, effort: 'medium', decodingTier: 0 },
      { crop, steps: [], size: Math.min(size, side), fit: 'inside' },
    );
    return await readFile(output);
  } finally {
    bitmap.close();
    await rm(output, { force: true });
  }
};
