import { storageBackends } from 'src/gallery/utils/storage-backends.js';
import type { StorageBackend } from 'src/interfaces/storage-backend.interface.js';

// The copy of this Gallery's supporter keys beside the photos (specs/2026-12-21-supporter-program-design.md,
// "Surviving a database wipe"). A relative key: the S3 bucket when S3 is on, else the media location on disk.
export const SUPPORTER_KEY_FILE = '.gallery/supporter-keys.txt';

const defaultBackend = () => storageBackends.backendFor(SUPPORTER_KEY_FILE);

export const readKeyFile = async (backend: StorageBackend = defaultBackend()): Promise<string[]> => {
  if (!(await backend.exists(SUPPORTER_KEY_FILE))) {
    return [];
  }
  const buffer = await backend.readAll(SUPPORTER_KEY_FILE);
  const text = buffer.toString('utf8');
  return text
    .split('\n')
    .map((line) => line.trim())
    .filter(Boolean);
};

/** Writes the union of the file's lines and `keys`, so a redeem right after a wipe never drops unimported keys. */
export const writeKeyFile = async (keys: string[], backend: StorageBackend = defaultBackend()): Promise<void> => {
  const all = [...new Set([...(await readKeyFile(backend)), ...keys])];
  await backend.put(SUPPORTER_KEY_FILE, Buffer.from(all.join('\n') + '\n'), { contentType: 'text/plain' });
};
