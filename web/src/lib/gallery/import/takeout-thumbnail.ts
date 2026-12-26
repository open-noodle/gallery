import { ExecutorQueue } from '#lib/utils/executor-queue.ts';
import type { TakeoutMediaItem } from '#lib/utils/google-takeout-parser.ts';

const WIDTH = 128;
const MAX_BYTES = 40 * 1024 * 1024;

// Each preview reads a whole photo out of the zip.
const queue = new ExecutorQueue({ concurrency: 2 });

/** A small JPEG of a photo, or nothing if the browser cannot decode it. The server may still be able to. */
export async function drawThumbnail(photo: Blob): Promise<Blob | undefined> {
  if (photo.size > MAX_BYTES) {
    return;
  }
  try {
    const bitmap = await createImageBitmap(photo, { resizeWidth: WIDTH, resizeQuality: 'medium' });
    const canvas = new OffscreenCanvas(bitmap.width, bitmap.height);
    canvas.getContext('2d')?.drawImage(bitmap, 0, 0);
    bitmap.close();
    return await canvas.convertToBlob({ type: 'image/jpeg', quality: 0.8 });
  } catch {
    return;
  }
}

/** A small preview of a photo that is still on the user's disk, as an object URL the caller revokes. */
export function loadTakeoutThumbnail(item: TakeoutMediaItem, signal: AbortSignal): Promise<string | undefined> {
  return queue.addTask(async () => {
    if (signal.aborted || item.size > MAX_BYTES) {
      return;
    }
    const thumbnail = item.thumbnail === undefined ? await readThumbnail(item) : item.thumbnail;
    return signal.aborted || !thumbnail ? undefined : URL.createObjectURL(thumbnail);
  });
}

async function readThumbnail(item: TakeoutMediaItem): Promise<Blob | undefined> {
  try {
    return await drawThumbnail(await item.getFile());
  } catch {
    // The import will report a photo that cannot be read.
    return;
  }
}
