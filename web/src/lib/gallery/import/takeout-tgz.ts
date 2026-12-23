import { isPreviewable } from '#lib/gallery/import/takeout-albums.ts';
import { drawThumbnail } from '#lib/gallery/import/takeout-thumbnail.ts';
import {
  addSidecar,
  isMediaFile,
  isSidecarFile,
  type IndexOptions,
  type TakeoutSourceIndex,
} from '#lib/utils/google-takeout-scanner.ts';

const BLOCK = 512;
/** Collected bytes are handed to a Blob this often, which the browser can keep on disk. */
const PART_BYTES = 32 * 1024 * 1024;
/** Google names some HEIC photos `.jpg`, so the first photo of an album may not be drawable. */
const COVER_ATTEMPTS = 5;

/** The unpacked bytes of a .tgz. It can only be read forwards. */
class ByteStream {
  position = 0;
  #reader: ReadableStreamDefaultReader<Uint8Array<ArrayBuffer>>;
  #rest = new Uint8Array(0);

  constructor(archive: File, onRead?: (compressedBytes: number) => void) {
    let read = 0;
    const counter = new TransformStream<Uint8Array<ArrayBuffer>, Uint8Array<ArrayBuffer>>({
      transform: (chunk, controller) => {
        read += chunk.length;
        onRead?.(read);
        controller.enqueue(chunk);
      },
    });
    this.#reader = archive.stream().pipeThrough(counter).pipeThrough(new DecompressionStream('gzip')).getReader();
  }

  async isAtEnd(): Promise<boolean> {
    while (this.#rest.length === 0) {
      const { done, value } = await this.#reader.read();
      if (done) {
        return true;
      }
      this.#rest = value;
    }
    return false;
  }

  async #take(length: number, use?: (chunk: Uint8Array<ArrayBuffer>) => void): Promise<void> {
    const end = this.position + length;
    while (this.position < end) {
      if (await this.isAtEnd()) {
        throw new Error('The archive ends in the middle of a file');
      }
      const chunk = this.#rest.subarray(0, end - this.position);
      this.#rest = this.#rest.subarray(chunk.length);
      this.position += chunk.length;
      use?.(chunk);
    }
  }

  skipTo(position: number): Promise<void> {
    return this.#take(position - this.position);
  }

  async bytes(length: number): Promise<Uint8Array<ArrayBuffer>> {
    const bytes = new Uint8Array(length);
    let filled = 0;
    await this.#take(length, (chunk) => {
      bytes.set(chunk, filled);
      filled += chunk.length;
    });
    return bytes;
  }

  async blob(length: number): Promise<Blob> {
    const parts: Blob[] = [];
    let chunks: Uint8Array<ArrayBuffer>[] = [];
    let collected = 0;
    await this.#take(length, (chunk) => {
      chunks.push(chunk);
      collected += chunk.length;
      if (collected >= PART_BYTES) {
        parts.push(new Blob(chunks));
        chunks = [];
        collected = 0;
      }
    });
    return new Blob([...parts, ...chunks]);
  }

  close(): void {
    // Rejects when the stream already failed, which whoever was reading has been told.
    this.#reader.cancel().catch(() => {});
  }
}

interface TarEntry {
  path: string;
  size: number;
  /** In milliseconds. */
  lastModified: number;
  /** Where its content starts in the unpacked archive. */
  offset: number;
}

const readText = (bytes: Uint8Array) => {
  const end = bytes.indexOf(0);
  return new TextDecoder().decode(end === -1 ? bytes : bytes.subarray(0, end));
};

function readNumber(field: Uint8Array): number {
  // Sizes from 8 GiB do not fit the octal digits and are stored as a binary number, marked by the top bit.
  if (field[0] & 0x80) {
    return field.subarray(1).reduce((value, byte) => value * 256 + byte, field[0] & 0x7f);
  }
  return Number.parseInt(readText(field).trim() || '0', 8);
}

function assertHeader(header: Uint8Array): void {
  const sum = header.reduce((total, byte, index) => total + (index >= 148 && index < 156 ? 32 : byte), 0);
  if (sum !== readNumber(header.subarray(148, 156))) {
    throw new Error('Not a tar archive, or a damaged one');
  }
}

/** Records shaped `<length> <key>=<value>\n`, where the length counts the whole record in bytes. */
function readExtendedHeader(bytes: Uint8Array): Partial<TarEntry> {
  const values: Partial<TarEntry> = {};
  let start = 0;
  while (start < bytes.length) {
    const space = bytes.indexOf(32, start);
    const length = space === -1 ? NaN : Number.parseInt(new TextDecoder().decode(bytes.subarray(start, space)));
    if (!(length > 0)) {
      break;
    }
    const record = new TextDecoder().decode(bytes.subarray(space + 1, start + length - 1));
    const separator = record.indexOf('=');
    const value = record.slice(separator + 1);
    switch (record.slice(0, separator)) {
      case 'path': {
        values.path = value;
        break;
      }
      case 'size': {
        values.size = Number(value);
        break;
      }
      case 'mtime': {
        values.lastModified = Math.round(Number(value) * 1000);
        break;
      }
    }
    start += length;
  }
  return values;
}

/** The files of a tar archive. The content of the current one may be read before asking for the next. */
async function* readTar(stream: ByteStream): AsyncGenerator<TarEntry> {
  // Long names and exact times come in a header of their own, before the file they describe.
  let described: Partial<TarEntry> = {};
  while (!(await stream.isAtEnd())) {
    const header = await stream.bytes(BLOCK);
    if (header.every((byte) => byte === 0)) {
      return;
    }
    assertHeader(header);

    const type = String.fromCodePoint(header[156]);
    const isDescription = type === 'x' || type === 'L';
    const ownSize = readNumber(header.subarray(124, 136));
    const size = isDescription ? ownSize : (described.size ?? ownSize);
    const offset = stream.position;

    if (type === 'x') {
      described = { ...described, ...readExtendedHeader(await stream.bytes(size)) };
    } else if (type === 'L') {
      described = { ...described, path: readText(await stream.bytes(size)) };
    } else {
      if (type === '0' || type === '\0') {
        const isPosix = readText(header.subarray(257, 263)) === 'ustar';
        const prefix = isPosix ? readText(header.subarray(345, 500)) : '';
        const name = readText(header.subarray(0, 100));
        yield {
          path: (described.path ?? (prefix ? `${prefix}/${name}` : name)).replace(/^\.\//, ''),
          size,
          lastModified: described.lastModified ?? readNumber(header.subarray(136, 148)) * 1000,
          offset,
        };
      }
      described = {};
    }
    await stream.skipTo(offset + Math.ceil(size / BLOCK) * BLOCK);
  }
}

/**
The archive being imported, unpacked up to the photo read last. Photos are uploaded in the order they are
stored, so a whole import unpacks each archive once. Going back means starting over.
*/
let current: { archive: File; stream: ByteStream } | undefined;
let lastRead: Promise<unknown> = Promise.resolve();

export function releaseTakeoutTgz(): void {
  current?.stream.close();
  current = undefined;
}

async function readContent(archive: File, offset: number, size: number): Promise<Blob> {
  if (current?.archive !== archive || current.stream.position > offset) {
    releaseTakeoutTgz();
    current = { archive, stream: new ByteStream(archive) };
  }
  const { stream } = current;
  try {
    await stream.skipTo(offset);
    return await stream.blob(size);
  } catch (error) {
    if (current?.stream === stream) {
      releaseTakeoutTgz();
    }
    throw error;
  }
}

/** One at a time, because everyone shares the one position in the archive. */
function getContent(archive: File, offset: number, size: number): Promise<Blob> {
  const content = lastRead.then(() => readContent(archive, offset, size));
  lastRead = content.catch(() => {});
  return content;
}

/**
Read a .tgz's file list and sidecars. Unlike a zip it has no table of contents, so all of it is unpacked
once, and the album covers are drawn on the way past.
*/
export async function indexTakeoutTgz(
  archive: File,
  { onProgress, signal }: IndexOptions = {},
): Promise<TakeoutSourceIndex> {
  const index: TakeoutSourceIndex = { media: [], sidecars: [] };
  const coverAttempts = new Map<string, number>();
  const report = (done: number) => onProgress?.({ done, total: archive.size, mediaCount: index.media.length });

  signal?.throwIfAborted();
  const stream = new ByteStream(archive, report);
  const abort = () => stream.close();
  signal?.addEventListener('abort', abort);
  try {
    for await (const { path, size, lastModified, offset } of readTar(stream)) {
      const [, folder, name] = /^(.*?)([^/]*)$/.exec(path)!;
      if (isSidecarFile(path)) {
        addSidecar(index, path, new TextDecoder().decode(await stream.bytes(size)));
      } else if (isMediaFile(path)) {
        let thumbnail: Blob | null = null;
        const attempts = coverAttempts.get(folder) ?? 0;
        if (attempts < COVER_ATTEMPTS && isPreviewable(path)) {
          thumbnail = (await drawThumbnail(await stream.blob(size))) ?? null;
          coverAttempts.set(folder, thumbnail ? COVER_ATTEMPTS : attempts + 1);
        }
        index.media.push({
          path,
          name,
          size,
          lastModified,
          thumbnail,
          getFile: async () => new File([await getContent(archive, offset, size)], name, { lastModified }),
        });
      }
    }
    signal?.throwIfAborted();
    report(archive.size);
  } finally {
    signal?.removeEventListener('abort', abort);
    stream.close();
  }
  return index;
}
