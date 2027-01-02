import { createHash } from 'node:crypto';
import type { StorageBackend } from 'src/interfaces/storage-backend.interface.js';

interface StoredFile {
  backend: StorageBackend;
  path: string;
  size: number;
  /** only an object in S3 has one */
  etag?: string;
}

/**
The size of the parts in which `S3StorageBackend.put` sends a file of this size. It leaves that to the SDK's `Upload`,
which makes at most 10,000 parts and sends a file that fits into one as a whole.
*/
const getPartSize = (size: number) => Math.max(5 * 1024 ** 2, Math.ceil(size / 10_000));

/** The ETag S3 gives a file: its MD5, or the MD5 of those of its parts and their number if it was sent in parts. */
const getETag = async ({ backend, path }: StoredFile, partSize: number | undefined): Promise<string> => {
  const parts: Buffer[] = [];
  let part = createHash('md5');
  let size = 0;

  const { stream } = await backend.get(path);
  for await (const chunk of stream as AsyncIterable<Buffer>) {
    let rest = chunk;
    while (partSize && size + rest.length > partSize) {
      const end = partSize - size;
      parts.push(part.update(rest.subarray(0, end)).digest());
      rest = rest.subarray(end);
      part = createHash('md5');
      size = 0;
    }
    part.update(rest);
    size += rest.length;
  }

  if (!partSize) {
    return part.digest('hex');
  }
  parts.push(part.digest());
  return `${createHash('md5').update(Buffer.concat(parts)).digest('hex')}-${parts.length}`;
};

/**
Whether a file on disk and an object in S3 have the same contents, which takes reading the object only if the ETag does
not show it. Reading it costs time and, with many providers, money. An ETag that differs proves nothing: the bucket can
encrypt with a key of its own, and another program can have sent the object in parts of another size.
*/
export const hasSameContents = async (a: StoredFile, b: StoredFile): Promise<boolean> => {
  const [object, file] = a.etag ? [a, b] : [b, a];
  const etag = object.etag?.replaceAll('"', '');
  const partSize = etag?.includes('-') ? getPartSize(object.size) : undefined;
  const expected = await getETag(file, partSize);
  return expected === etag || expected === (await getETag(object, partSize));
};
