import type { AssetFile } from 'src/database.js';
import { AssetType } from 'src/enum.js';
import type { BackendMediaServer } from 'src/gallery/utils/backend-media-server.js';
import type { AssetFileRepository } from 'src/repositories/asset-file.repository.js';
import type { AssetRepository } from 'src/repositories/asset.repository.js';
import type { LoggingRepository } from 'src/repositories/logging.repository.js';

type Dependencies = {
  assetFileRepository: AssetFileRepository;
  assetRepository: AssetRepository;
  backendMedia: BackendMediaServer;
  logger: LoggingRepository;
};

/**
Takes the pictures of a photo's removed edit out of `files`, what MediaService.syncFiles is about to delete, and deletes
them itself.

syncFiles deletes the rows and leaves the files to a FileDelete job. But every edit of a photo writes its pictures to
the same paths (StorageCore.getImagePath), so a job that is still waiting when the next edit is done deletes the
pictures of that edit. Their rows stay, so the photo shows broken pictures, and the nightly job, which looks for missing
rows, does not make them again.
*/
export async function deleteEditedFiles(
  { assetFileRepository, assetRepository, backendMedia, logger }: Dependencies,
  files: Set<AssetFile>,
): Promise<void> {
  // no edit writes to a path with another name
  const edited = [...files].filter(({ path, type }) => path.includes(`_${type}_edited.`));
  if (edited.length === 0) {
    return;
  }

  // one row tells enough, because the rows of an edit are deleted together
  const row = await assetFileRepository.get(edited[0].id);
  const asset = row && (await assetRepository.getById(row.assetId));
  // a trimmed video: its files stay with syncFiles
  if (row && asset?.type !== AssetType.Image) {
    return;
  }

  for (const file of edited) {
    files.delete(file);
  }
  // Another job has removed this edit already, or the photo has a new one, whose job replaces these pictures. Either
  // way the new edit's pictures can be there by now.
  if (!asset || asset.isEdited) {
    return;
  }

  // rows first: a file without a row is harmless, a row without its file is a broken picture
  await assetRepository.deleteFiles(edited);
  await Promise.all(
    edited.map(async ({ path }) => {
      try {
        const backend = await backendMedia.backendFor(path);
        await backend.delete(path);
      } catch (error) {
        logger.warn(`Unable to remove ${path}: ${error}`);
      }
    }),
  );
}
