import { readKeyFile, SUPPORTER_KEY_FILE, writeKeyFile } from 'src/gallery/utils/supporter-key-file.js';
import type { StorageBackend } from 'src/interfaces/storage-backend.interface.js';
import { describe, expect, it } from 'vitest';

const memoryBackend = (initial?: string) => {
  const files = new Map<string, Buffer>();
  if (initial !== undefined) {
    files.set(SUPPORTER_KEY_FILE, Buffer.from(initial));
  }
  const backend = {
    exists: (key: string) => Promise.resolve(files.has(key)),
    readAll: (key: string) => Promise.resolve(files.get(key)!),
    put: (key: string, source: Buffer) => {
      files.set(key, source);
      return Promise.resolve();
    },
  } as unknown as StorageBackend;
  return { backend, text: () => files.get(SUPPORTER_KEY_FILE)?.toString() };
};

describe('supporter key file', () => {
  it('missing file reads empty', async () => {
    expect(await readKeyFile(memoryBackend().backend)).toEqual([]);
  });

  it('writes all keys one per line', async () => {
    const { backend, text } = memoryBackend();
    await writeKeyFile(['GS1-A', 'GS1-B'], backend);
    expect(text()).toBe('GS1-A\nGS1-B\n');
  });

  it('keeps keys already in the file and skips blank lines and duplicates', async () => {
    const { backend, text } = memoryBackend('GS1-OLD\n\n  GS1-A  \n');
    await writeKeyFile(['GS1-A', 'GS1-NEW'], backend);
    expect(text()).toBe('GS1-OLD\nGS1-A\nGS1-NEW\n');
    expect(await readKeyFile(backend)).toEqual(['GS1-OLD', 'GS1-A', 'GS1-NEW']);
  });
});
