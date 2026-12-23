import type { TakeoutMediaItem } from '#lib/utils/google-takeout-parser.ts';
import type { TakeoutSourceIndex } from '#lib/utils/google-takeout-scanner.ts';
import { createCRC32 } from 'hash-wasm';

/** Items that share this may be one photo that was added twice, or two photos. Only `crc32` tells them apart. */
export const lookalikeKey = ({ path, size }: TakeoutMediaItem) => `${size}:${path}`;

async function getCrc32(file: Blob): Promise<number> {
  const hash = await createCRC32();
  const reader = file.stream().getReader();
  for (;;) {
    const { done, value } = await reader.read();
    if (done) {
      return Number.parseInt(hash.digest('hex'), 16);
    }
    hash.update(value);
  }
}

/**
Work out the checksums needed to compare a new source with the earlier ones. It reads whole photos, so it is only
done for those that look like one in another source.
*/
export async function checksumLookalikes(
  added: TakeoutSourceIndex,
  others: TakeoutSourceIndex[],
  signal?: AbortSignal,
): Promise<void> {
  const known = new Set(others.flatMap(({ media }) => media.map((item) => lookalikeKey(item))));
  const shared = new Set(added.media.map((item) => lookalikeKey(item)).filter((key) => known.has(key)));
  if (shared.size === 0) {
    return;
  }

  // One source after the other, in stored order: a .tgz can only be read forwards.
  for (const { media } of [...others, added]) {
    for (const item of media) {
      if (item.crc32 !== undefined || !shared.has(lookalikeKey(item))) {
        continue;
      }
      signal?.throwIfAborted();
      try {
        item.crc32 = await getCrc32(await item.getFile());
      } catch (error) {
        // Without a checksum it counts as a photo of its own, and the server turns it away if it is not.
        console.warn(`Could not compare "${item.path}":`, error);
      }
    }
  }
}
