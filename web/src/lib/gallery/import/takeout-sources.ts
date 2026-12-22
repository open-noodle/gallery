import { isMediaFile, isSidecarFile, type TakeoutFile } from '#lib/utils/google-takeout-scanner.ts';

/** Something the user added: a zip part, a folder, or files dropped on their own. */
export type TakeoutSourceInput =
  | { kind: 'zip'; name: string; file: File }
  | { kind: 'folder' | 'files'; name: string; load: () => Promise<TakeoutFile[]> };

export interface TakeoutSelection {
  sources: TakeoutSourceInput[];
  /** Names of files the importer cannot read, such as a .tgz export. */
  unsupported: string[];
}

const isZip = (file: File) => file.name.toLowerCase().endsWith('.zip');
const isReadable = (path: string) => isMediaFile(path) || isSidecarFile(path);

/**
Album detection needs paths shaped `Takeout/<Google Photos>/<album>/<file>`. The picked folder is
often a parent of `Takeout` (a renamed download), a numbered copy (macOS extracts the second part to
`Takeout 2`), or the `Google Photos` folder inside it.
*/
export function normalizeTakeoutPath(path: string): string {
  const parts = path.split('/').filter(Boolean);
  const exact = parts.indexOf('Takeout');
  const root = exact === -1 ? parts.findIndex((part) => /^takeout[ _-]?\(?\d*\)?$/i.test(part)) : exact;
  if (root !== -1) {
    return ['Takeout', ...parts.slice(root + 1)].join('/');
  }
  return parts.length === 3 ? ['Takeout', ...parts].join('/') : parts.join('/');
}

function fromFiles(files: File[]): TakeoutSelection {
  const loose = files.filter((file) => !isZip(file) && isReadable(file.name));
  const sources: TakeoutSourceInput[] = files
    .filter((file) => isZip(file))
    .map((file) => ({ kind: 'zip', name: file.name, file }));
  if (loose.length > 0) {
    sources.push({
      kind: 'files',
      name: loose[0].name,
      load: () => Promise.resolve(loose.map((file) => ({ file, path: file.name }))),
    });
  }
  return {
    sources,
    unsupported: files.filter((file) => !isZip(file) && !isReadable(file.name)).map(({ name }) => name),
  };
}

/** Files from the zip picker. */
export const readPickedFiles = (files: Iterable<File>): TakeoutSelection => fromFiles([...files]);

/** Files from the folder picker, which lists every file below the one folder that was chosen. */
export function readPickedFolder(files: Iterable<File>): TakeoutSelection {
  const all = [...files];
  if (all.length === 0) {
    return { sources: [], unsupported: [] };
  }
  const name = all[0].webkitRelativePath.split('/', 1)[0] || all[0].name;
  return folderSelection(
    name,
    all.map((file) => ({ file, path: file.webkitRelativePath || file.name })),
  );
}

/** A folder can hold the downloaded zips instead of extracted photos. */
function folderSelection(name: string, files: TakeoutFile[]): TakeoutSelection {
  const zips = files.filter(({ file }) => isZip(file));
  const readable = files.filter(({ path }) => isReadable(path));
  const sources: TakeoutSourceInput[] = zips.map(({ file }) => ({ kind: 'zip', name: file.name, file }));
  if (readable.length > 0 || zips.length === 0) {
    sources.push({
      kind: 'folder',
      name,
      load: () => Promise.resolve(readable.map(({ file, path }) => ({ file, path: normalizeTakeoutPath(path) }))),
    });
  }
  return { sources, unsupported: [] };
}

const readEntries = (reader: FileSystemDirectoryReader) =>
  new Promise<FileSystemEntry[]>((resolve, reject) => reader.readEntries(resolve, reject));

const getFile = (entry: FileSystemFileEntry) => new Promise<File>((resolve, reject) => entry.file(resolve, reject));

async function readDirectory(directory: FileSystemDirectoryEntry): Promise<TakeoutFile[]> {
  const files: TakeoutFile[] = [];
  const pending = [directory];
  let current: FileSystemDirectoryEntry | undefined;
  while ((current = pending.pop())) {
    const reader = current.createReader();
    let entries: FileSystemEntry[];
    // readEntries returns at most 100 entries per call in Chromium.
    while ((entries = await readEntries(reader)).length > 0) {
      const found: FileSystemFileEntry[] = [];
      for (const entry of entries) {
        if (entry.isDirectory) {
          pending.push(entry as FileSystemDirectoryEntry);
        } else if (isReadable(entry.name) || entry.name.toLowerCase().endsWith('.zip')) {
          found.push(entry as FileSystemFileEntry);
        }
      }
      files.push(
        ...(await Promise.all(found.map(async (entry) => ({ file: await getFile(entry), path: entry.fullPath })))),
      );
    }
  }
  return files;
}

export const hasFiles = (transfer: DataTransfer | null): transfer is DataTransfer =>
  !!transfer && transfer.types.includes('Files');

/** Dropped or pasted zips, folders and files. */
export async function readTransfer(transfer: DataTransfer): Promise<TakeoutSelection> {
  // The transfer is emptied once the event handler yields, so take everything out of it first.
  const files: File[] = [];
  const directories: FileSystemDirectoryEntry[] = [];
  for (const item of transfer.items) {
    const entry = item.kind === 'file' ? item.webkitGetAsEntry() : null;
    if (entry?.isDirectory) {
      directories.push(entry as FileSystemDirectoryEntry);
      continue;
    }
    const file = item.getAsFile();
    if (file) {
      files.push(file);
    }
  }

  const selection = fromFiles(files);
  for (const directory of directories) {
    const folder = folderSelection(directory.name, await readDirectory(directory));
    selection.sources.push(...folder.sources);
  }
  return selection;
}

/**
Gaps in the numbering of the zips that were added (`takeout-…-001.zip`, `takeout-…-003.zip`).
Google does not say how many parts there are, so parts missing from the end cannot be noticed.
*/
export function findMissingParts(names: string[]): string[] {
  const exports = new Map<string, Map<number, string>>();
  for (const name of names) {
    // Browsers append " (1)" to a repeated download.
    const match = /^(takeout-.+-)(\d{3,})(?: ?\(\d+\))?\.zip$/i.exec(name);
    if (!match) {
      continue;
    }
    const [, prefix, part] = match;
    const parts = exports.get(prefix) ?? new Map<number, string>();
    parts.set(Number(part), part);
    exports.set(prefix, parts);
  }

  const missing: string[] = [];
  for (const [prefix, parts] of exports) {
    const width = Math.min(...[...parts.values()].map(({ length }) => length));
    for (let part = 1; part < Math.max(...parts.keys()); part++) {
      if (!parts.has(part)) {
        missing.push(`${prefix}${String(part).padStart(width, '0')}.zip`);
      }
    }
  }
  return missing;
}
