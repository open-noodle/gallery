import { randomUUID } from 'node:crypto';
import { rename, rm } from 'node:fs/promises';
import { extname } from 'node:path';

/**
Writes `output` by having `write` produce a file beside it, then renaming that over `output`. A file rewritten in
place is truncated first, and libvips maps the JPEG or WebP it decodes from a path: a job still decoding the old file
(the quality analysis or a person thumbnail reading a preview while a regeneration rewrites it) then faults with
SIGBUS, which kills the whole server (exit code 135). A rename leaves a reader of the old file its bytes.

The temporary file is in the same folder, so the rename stays on one filesystem, and keeps the extension, which an
encoder may take the format from. A failed write removes it.
*/
export const writeAtomically = async (output: string, write: (path: string) => Promise<unknown>): Promise<void> => {
  const temporary = `${output}.${randomUUID()}.tmp${extname(output)}`;
  try {
    await write(temporary);
    await rename(temporary, output);
  } catch (error) {
    await rm(temporary, { force: true });
    throw error;
  }
};
