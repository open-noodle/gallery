import { randomUUID } from 'node:crypto';
import { extname } from 'node:path';

/**
The files a job writes beside its output while it works, and renames over the output or removes when it ends. No row
ever names one, so the integrity check's untracked-files scan asks `findWorkFilesInUse` about them. A new name goes
here with its pattern, so the scan keeps recognising it.
*/

/** A video trim's ffmpeg output, renamed to `output` or uploaded once every step that reads it is done. */
export const trimWorkPath = (output: string) => `${output}.tmp-${randomUUID()}.mp4`;

/** The frame a video trim extracts from the trimmed video, for its thumbnails. */
export const trimFramePath = (output: string) => `${output}.frame-${randomUUID()}.jpg`;

/** `writeAtomically`'s file. It keeps the extension, which an encoder may take the format from. */
export const atomicWorkPath = (output: string) => `${output}.${randomUUID()}.tmp${extname(output)}`;

const UUID = '[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}';
const WORK_FILE = new RegExp(String.raw`\.(?:tmp-${UUID}\.mp4|frame-${UUID}\.jpg|${UUID}\.tmp(?:\.[^./]+)?)$`);

export const isWorkFile = (path: string) => WORK_FILE.test(path);

/** How long after its last write a work file still counts as being written. */
const IN_USE_MS = 60 * 60 * 1000;

const isAbandoned = async (path: string, stat: (path: string) => Promise<{ mtimeMs: number }>, now: number) => {
  try {
    const { mtimeMs } = await stat(path);
    return now - mtimeMs >= IN_USE_MS;
  } catch (error: any) {
    // already renamed over its output or removed: there is nothing left to report
    return error?.code !== 'ENOENT';
  }
};

/**
Of `paths`, the work files that are not untracked files: one written to within the last hour, which its job may still
be writing, and one that is gone since the folder was listed. One a crash left behind is older and is not returned, so
the scan still reports it. `paths` may hold several Unicode forms of one name; a name counts as left behind when any
form of it is.
*/
export const findWorkFilesInUse = async (
  paths: string[],
  stat: (path: string) => Promise<{ mtimeMs: number }>,
  now = Date.now(),
): Promise<string[]> => {
  const workFiles = paths.filter((path) => isWorkFile(path));
  const abandoned = new Set<string>();
  await Promise.all(
    workFiles.map(async (path) => {
      if (await isAbandoned(path, stat, now)) {
        abandoned.add(path.normalize('NFC'));
      }
    }),
  );
  return workFiles.filter((path) => !abandoned.has(path.normalize('NFC')));
};
