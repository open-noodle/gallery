/** Collected bytes are handed to a Blob this often, which the browser can keep on disk. */
const PART_BYTES = 32 * 1024 * 1024;

/**
Chrome only starts to keep Blobs on disk some seconds after the first one, and refuses what does not fit into about
500 MB of memory until then. A refused piece is offered again for this long.
*/
const ROOM_TIMEOUT = 15_000;
const ROOM_RETRY_DELAY = 200;

/** The browser has nowhere to keep an unpacked file: a full disk, or a private window, which only uses memory. */
export class NoRoomError extends Error {
  override name = 'NoRoomError';
}

/** A Blob the browser could not store looks like any other until it is read. */
const assertStored = (blob: Blob) => blob.slice(-1).arrayBuffer();

async function storePart(chunks: Uint8Array<ArrayBuffer>[]): Promise<Blob> {
  const deadline = performance.now() + ROOM_TIMEOUT;
  for (;;) {
    const part = new Blob(chunks);
    try {
      await assertStored(part);
      return part;
    } catch (error) {
      if (performance.now() >= deadline) {
        throw new NoRoomError('No room to unpack the file', { cause: error });
      }
    }
    await new Promise((resolve) => setTimeout(resolve, ROOM_RETRY_DELAY));
  }
}

/** Builds a file from its chunks without needing one buffer for all of it, which browsers cap at about 2 GB. */
export class BlobCollector {
  #parts: Blob[] = [];
  #chunks: Uint8Array<ArrayBuffer>[] = [];
  #collected = 0;

  /** Wait for it before adding more: it resolves once the browser has room for what was collected. */
  async add(chunk: Uint8Array<ArrayBuffer>): Promise<void> {
    this.#chunks.push(chunk);
    this.#collected += chunk.length;
    if (this.#collected >= PART_BYTES) {
      await this.#store();
    }
  }

  async #store(): Promise<void> {
    this.#parts.push(await storePart(this.#chunks));
    this.#chunks = [];
    this.#collected = 0;
  }

  async toBlob(): Promise<Blob> {
    if (this.#parts.length === 0) {
      return new Blob(this.#chunks);
    }
    if (this.#chunks.length > 0) {
      await this.#store();
    }
    const blob = new Blob(this.#parts);
    // A disk that filled up since only shows when reading, where an upload would take it for a lost connection.
    try {
      await assertStored(blob);
    } catch (error) {
      throw new NoRoomError('No room to unpack the file', { cause: error });
    }
    return blob;
  }
}
