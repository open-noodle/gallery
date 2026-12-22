import { ExecutorQueue } from '#lib/utils/executor-queue.ts';
import type { TakeoutMediaItem } from '#lib/utils/google-takeout-parser.ts';

const WIDTH = 128;
const MAX_BYTES = 40 * 1024 * 1024;

// Each preview reads a whole photo out of the zip.
const queue = new ExecutorQueue({ concurrency: 2 });

/** A small preview of a photo that is still on the user's disk, as an object URL the caller revokes. */
export function loadTakeoutThumbnail(item: TakeoutMediaItem, signal: AbortSignal): Promise<string | undefined> {
  return queue.addTask(async () => {
    if (signal.aborted || item.size > MAX_BYTES) {
      return;
    }
    try {
      const bitmap = await createImageBitmap(await item.getFile(), { resizeWidth: WIDTH, resizeQuality: 'medium' });
      const canvas = new OffscreenCanvas(bitmap.width, bitmap.height);
      canvas.getContext('2d')?.drawImage(bitmap, 0, 0);
      bitmap.close();
      const blob = await canvas.convertToBlob({ type: 'image/jpeg', quality: 0.8 });
      return signal.aborted ? undefined : URL.createObjectURL(blob);
    } catch {
      // Not decodable here, which says nothing about whether the server can import it.
      return;
    }
  });
}
