import { mkdtemp, readFile, readdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { extname, join } from 'node:path';
import { writeAtomically } from 'src/gallery/utils/atomic-write.js';

describe(writeAtomically.name, () => {
  let folder: string;

  beforeEach(async () => {
    folder = await mkdtemp(join(tmpdir(), 'gallery-atomic-write-'));
  });

  afterEach(async () => {
    await rm(folder, { recursive: true, force: true });
  });

  it('writes beside the output, with its extension, and renames over it', async () => {
    const output = join(folder, 'asset_preview.jpeg');
    await writeFile(output, 'old');
    let written = '';

    await writeAtomically(output, async (path) => {
      written = path;
      await writeFile(path, 'new');
    });

    expect(written).not.toBe(output);
    expect(written.startsWith(`${output}.`)).toBe(true);
    expect(extname(written)).toBe('.jpeg');
    expect(await readFile(output, 'utf8')).toBe('new');
    expect(await readdir(folder)).toEqual(['asset_preview.jpeg']);
  });

  it('keeps the previous output and removes a partial file when the write fails', async () => {
    const output = join(folder, 'asset_thumbnail.webp');
    await writeFile(output, 'old');

    await expect(
      writeAtomically(output, async (path) => {
        await writeFile(path, 'partial');
        throw new Error('encode failed');
      }),
    ).rejects.toThrow('encode failed');

    expect(await readFile(output, 'utf8')).toBe('old');
    expect(await readdir(folder)).toEqual(['asset_thumbnail.webp']);
  });
});
