import { BlobCollector } from '#lib/gallery/import/blob-collector.ts';
import { lookalikeKey } from '#lib/gallery/import/takeout-lookalikes.ts';
import {
  MEDIA_EXTENSIONS,
  derivePhotoRoots,
  detectAlbums,
  finalizeItemAlbumNames,
  getMatchCandidates,
  matchParsedSidecarToMedia,
  parseGoogleTakeoutSidecar,
  type TakeoutAlbum,
  type TakeoutMediaItem,
  type TakeoutMetadata,
} from '#lib/utils/google-takeout-parser.ts';

export interface ScanResult {
  items: TakeoutMediaItem[];
  albums: TakeoutAlbum[];
  stats: {
    totalMedia: number;
    withLocation: number;
    withDate: number;
    favorites: number;
    archived: number;
    dateRange: { earliest: Date; latest: Date } | undefined;
  };
}

/** A file from a picked or dropped folder, with its path inside the Takeout. */
export interface TakeoutFile {
  file: File;
  path: string;
}

export interface IndexProgress {
  done: number;
  total: number;
  mediaCount: number;
}

export interface IndexOptions {
  onProgress?: (progress: IndexProgress) => void;
  signal?: AbortSignal;
}

interface ParsedSidecar {
  path: string;
  metadata: TakeoutMetadata;
}

/**
What one archive or folder holds, before sidecars are matched. Kept per source, so adding or removing a
source only repeats the matching, not the reading.
*/
export interface TakeoutSourceIndex {
  media: TakeoutMediaItem[];
  sidecars: ParsedSidecar[];
}

export function isMediaFile(path: string): boolean {
  const lastDot = path.lastIndexOf('.');
  if (lastDot === -1) {
    return false;
  }
  return MEDIA_EXTENSIONS.has(path.slice(lastDot).toLowerCase());
}

/** Standalone JSON files that are not sidecars (Google Takeout metadata files). */
const STANDALONE_JSON = new Set([
  'metadata.json',
  'print-subscriptions.json',
  'shared_album_comments.json',
  'user-generated-memory-titles.json',
]);

export function isSidecarFile(path: string): boolean {
  return path.endsWith('.json') && !STANDALONE_JSON.has(basename(path));
}

function checkAbort(signal?: AbortSignal): void {
  if (signal?.aborted) {
    throw new DOMException('The operation was aborted.', 'AbortError');
  }
}

interface ZipEntry {
  filename: string;
  directory?: boolean;
  uncompressedSize?: number;
  crc32?: number;
  lastModDate?: Date;
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  getData?: (...args: any[]) => Promise<any>;
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  arrayBuffer?: (options?: any) => Promise<ArrayBuffer>;
}

function basename(path: string): string {
  return path.slice(Math.max(0, path.lastIndexOf('/') + 1));
}

function dirname(path: string): string {
  return path.slice(0, Math.max(0, path.lastIndexOf('/')));
}

/** Videos from this size on are unpacked in pieces: a single buffer holds about 2 GB at most. */
const STREAMED_BYTES = 64 * 1024 * 1024;

// Prefer arrayBuffer(), which creates a fresh TransformStream per call, avoiding the BlobWriter
// stream lifecycle issues that cause "Can not close stream after closing or error" in browsers.
async function extractZipEntry(entry: ZipEntry): Promise<ArrayBuffer | Blob> {
  if (entry.getData && (entry.uncompressedSize ?? 0) >= STREAMED_BYTES) {
    const content = new BlobCollector();
    await entry.getData(new WritableStream<Uint8Array<ArrayBuffer>>({ write: (chunk) => content.add(chunk) }));
    return content.toBlob();
  }
  if (entry.arrayBuffer) {
    return entry.arrayBuffer();
  }
  if (entry.getData) {
    return (await entry.getData(new WritableStream())) as Blob;
  }
  throw new Error(`Zip entry "${entry.filename}" cannot be extracted`);
}

/**
The media entries of the zips read most recently. Reading one photo needs the zip's whole file table,
so without this every upload would parse it again. Uploads go zip by zip and only the album covers
jump around, so two are enough. Only table entries are held, never photo bytes.
*/
const OPEN_ZIPS = 2;
const openZips = new Map<File, Promise<Map<string, ZipEntry>>>();

async function readMediaEntries(zipFile: File): Promise<Map<string, ZipEntry>> {
  const { BlobReader, ZipReader } = await import('@zip.js/zip.js');
  // Not closed: its entries read through it. It only holds the File, so there is nothing to release.
  const entries: ZipEntry[] = await new ZipReader(new BlobReader(zipFile)).getEntries();
  return new Map(entries.filter(({ filename }) => isMediaFile(filename)).map((entry) => [entry.filename, entry]));
}

function getMediaEntries(zipFile: File): Promise<Map<string, ZipEntry>> {
  const entries = openZips.get(zipFile) ?? readMediaEntries(zipFile);
  openZips.delete(zipFile);
  openZips.set(zipFile, entries);
  for (const file of [...openZips.keys()].slice(0, -OPEN_ZIPS)) {
    openZips.delete(file);
  }
  entries.catch(() => openZips.delete(zipFile));
  return entries;
}

/** Forget the zips held open for reading, once an import is finished with them. */
export function releaseTakeoutZips(): void {
  openZips.clear();
}

async function getZipEntryFile(zipFile: File, path: string, name: string, lastModified: number): Promise<File> {
  const entries = await getMediaEntries(zipFile);
  const entry = entries.get(path);
  if (!entry) {
    throw new Error(`Zip entry "${path}" not found`);
  }
  const content = await extractZipEntry(entry);
  const type = content instanceof Blob ? content.type || 'application/octet-stream' : undefined;
  return new File([content], name, { type, lastModified });
}

/** Read a zip's file list and sidecars. Photo bytes stay in the zip until `getFile` asks for them. */
export async function indexTakeoutZip(
  zipFile: File,
  { onProgress, signal }: IndexOptions = {},
): Promise<TakeoutSourceIndex> {
  checkAbort(signal);
  const { BlobReader, ZipReader, configure } = await import('@zip.js/zip.js');
  configure({ useWebWorkers: true });

  const reader = new ZipReader(new BlobReader(zipFile));
  const index: TakeoutSourceIndex = { media: [], sidecars: [] };

  try {
    const entries: ZipEntry[] = await reader.getEntries();

    for (const [position, entry] of entries.entries()) {
      checkAbort(signal);
      const path = entry.filename;

      if (path && !path.endsWith('/') && (entry.arrayBuffer || entry.getData)) {
        if (isMediaFile(path)) {
          const name = basename(path);
          const lastModified = entry.lastModDate?.getTime() ?? zipFile.lastModified;
          index.media.push({
            path,
            name,
            size: entry.uncompressedSize ?? 0,
            lastModified,
            crc32: entry.crc32,
            getFile: () => getZipEntryFile(zipFile, path, name, lastModified),
          });
        } else if (isSidecarFile(path)) {
          try {
            addSidecar(index, path, await new Response(await extractZipEntry(entry)).text());
          } catch (error) {
            console.warn(`Skipping zip entry "${path}":`, error);
          }
        }
      }

      onProgress?.({ done: position + 1, total: entries.length, mediaCount: index.media.length });
    }
  } finally {
    await reader.close();
  }

  return index;
}

/** Index the files of an extracted Takeout folder. */
export async function indexTakeoutFiles(
  files: TakeoutFile[],
  { onProgress, signal }: IndexOptions = {},
): Promise<TakeoutSourceIndex> {
  const index: TakeoutSourceIndex = { media: [], sidecars: [] };

  for (const [position, { file, path }] of files.entries()) {
    checkAbort(signal);
    if (isMediaFile(path)) {
      index.media.push({
        path,
        name: file.name,
        size: file.size,
        lastModified: file.lastModified,
        getFile: () => Promise.resolve(file),
      });
    } else if (isSidecarFile(path)) {
      addSidecar(index, path, await file.text());
    }
    onProgress?.({ done: position + 1, total: files.length, mediaCount: index.media.length });
  }

  return index;
}

export function addSidecar(index: TakeoutSourceIndex, path: string, text: string): void {
  const metadata = parseGoogleTakeoutSidecar(text);
  if (metadata) {
    index.sidecars.push({ path, metadata });
  }
}

/**
Media and sidecars still missing their partner. A Takeout split across parts can put a
photo and its sidecar in different sources, so these wait for a later source.
*/
interface UnmatchedPool {
  /** By path. The exports of two accounts can hold different photos at the same one. */
  media: Map<string, TakeoutMediaItem[]>;
  sidecars: ParsedSidecar[];
}

/** Sorted, as `getMatchCandidates` needs them. */
function groupByDir(paths: Iterable<string>): Map<string, string[]> {
  const byDir = new Map<string, string[]>();
  for (const path of [...paths].sort()) {
    const dir = dirname(path);
    const group = byDir.get(dir);
    if (group) {
      group.push(path);
    } else {
      byDir.set(dir, [path]);
    }
  }
  return byDir;
}

/**
Match one source's sidecars and media against each other and the leftovers of earlier sources.
Items are mutated in place; whatever is still unmatched stays in the pool.
*/
function matchWithPool(pool: UnmatchedPool, items: TakeoutMediaItem[], sidecars: ParsedSidecar[]): void {
  const own = new Map(items.map((item) => [item.path, item]));
  const allByDir = groupByDir(new Set([...pool.media.keys(), ...own.keys()]));
  const ownByDir = groupByDir(own.keys());

  const matched = new Map<TakeoutMediaItem, TakeoutMetadata>();
  const stillUnmatched: ParsedSidecar[] = [];
  const findMatches = ({ path, metadata }: ParsedSidecar, byDir: Map<string, string[]>) =>
    matchParsedSidecarToMedia(path, metadata, getMatchCandidates(path, byDir.get(dirname(path)) ?? []));

  // Its own photo comes first: one of an earlier source at the same path has its sidecar elsewhere.
  for (const sidecar of sidecars) {
    const matches = findMatches(sidecar, allByDir);
    for (const path of matches) {
      matched.set(own.get(path) ?? pool.media.get(path)![0], sidecar.metadata);
    }
    if (matches.length === 0) {
      stillUnmatched.push(sidecar);
    }
  }
  // A pooled sidecar already failed against the pooled media, so only new media can match it.
  const unclaimed: ParsedSidecar[] = [];
  for (const sidecar of pool.sidecars) {
    const matches = findMatches(sidecar, ownByDir)
      .map((path) => own.get(path)!)
      .filter((item) => !matched.has(item));
    for (const item of matches) {
      matched.set(item, sidecar.metadata);
    }
    if (matches.length === 0) {
      unclaimed.push(sidecar);
    }
  }
  pool.sidecars = [...unclaimed, ...stillUnmatched];

  for (const [item, metadata] of matched) {
    item.metadata = metadata;
    const waiting = pool.media.get(item.path)?.filter((other) => other !== item);
    if (waiting?.length) {
      pool.media.set(item.path, waiting);
    } else {
      pool.media.delete(item.path);
    }
  }
  for (const item of items) {
    if (!item.metadata) {
      pool.media.set(item.path, [...(pool.media.get(item.path) ?? []), item]);
    }
  }
}

function getDateRange(items: TakeoutMediaItem[]): ScanResult['stats']['dateRange'] {
  let range: ScanResult['stats']['dateRange'];
  for (const { metadata } of items) {
    const date = metadata?.dateTaken;
    if (!date) {
      continue;
    }
    range ??= { earliest: date, latest: date };
    if (date < range.earliest) {
      range.earliest = date;
    }
    if (date > range.latest) {
      range.latest = date;
    }
  }
  return range;
}

/** Match sidecars across all sources and derive albums and totals. The indexes are left untouched. */
export function combineTakeoutSources(sources: TakeoutSourceIndex[]): ScanResult {
  const items: TakeoutMediaItem[] = [];
  const pool: UnmatchedPool = { media: new Map(), sidecars: [] };
  const seen = new Map<string, Set<number>>();

  for (const { media, sidecars } of sources) {
    const sourceItems: TakeoutMediaItem[] = [];
    for (const item of media) {
      // The same part added twice, or added both as an archive and extracted.
      if (item.crc32 !== undefined) {
        const key = lookalikeKey(item);
        const checksums = seen.get(key) ?? new Set();
        if (checksums.has(item.crc32)) {
          continue;
        }
        seen.set(key, checksums.add(item.crc32));
      }
      sourceItems.push({ ...item, metadata: undefined, albumName: undefined });
    }
    for (const item of sourceItems) {
      items.push(item);
    }
    matchWithPool(pool, sourceItems, sidecars);
  }

  const photoRoots = derivePhotoRoots(items);
  finalizeItemAlbumNames(items, photoRoots);

  const count = (matches: (metadata: TakeoutMetadata) => boolean) =>
    items.filter(({ metadata }) => metadata && matches(metadata)).length;

  return {
    items,
    albums: detectAlbums(items, photoRoots),
    stats: {
      totalMedia: items.length,
      withLocation: count(({ latitude, longitude }) => latitude !== undefined && longitude !== undefined),
      withDate: count(({ dateTaken }) => dateTaken !== undefined),
      favorites: count(({ isFavorite }) => isFavorite),
      archived: count(({ isArchived }) => isArchived),
      dateRange: getDateRange(items),
    },
  };
}

export { type TakeoutAlbum, type TakeoutMediaItem, type TakeoutMetadata } from '#lib/utils/google-takeout-parser.ts';
