/** Collected bytes are handed to a Blob this often, which the browser can keep on disk. */
const PART_BYTES = 32 * 1024 * 1024;

/** The browser has nowhere to keep an unpacked file: a full disk, or a private window, which only uses memory. */
export class NoRoomError extends Error {
  override name = 'NoRoomError';
}

/** Builds a file from its chunks without needing one buffer for all of it, which browsers cap at about 2 GB. */
export class BlobCollector {
  #parts: Blob[] = [];
  #chunks: Uint8Array<ArrayBuffer>[] = [];
  #collected = 0;

  add(chunk: Uint8Array<ArrayBuffer>): void {
    this.#chunks.push(chunk);
    this.#collected += chunk.length;
    if (this.#collected >= PART_BYTES) {
      this.#parts.push(new Blob(this.#chunks));
      this.#chunks = [];
      this.#collected = 0;
    }
  }

  async toBlob(): Promise<Blob> {
    const blob = new Blob([...this.#parts, ...this.#chunks]);
    if (this.#parts.length > 0) {
      // Running out of room only shows when reading, where an upload would take it for a lost connection.
      try {
        await blob.slice(-1).arrayBuffer();
      } catch (error) {
        throw new NoRoomError('No room to unpack the file', { cause: error });
      }
    }
    return blob;
  }
}
