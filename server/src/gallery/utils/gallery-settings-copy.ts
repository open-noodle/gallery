import { get, isEmpty, isEqual, merge, pick } from 'lodash-es';
import type { SystemConfig } from 'src/dtos/config.dto.js';
import { SystemMetadataKey } from 'src/enum.js';
import { galleryConfigPaths } from 'src/gallery/dtos/config.dto.js';
import { foldLegacyFaceSuggestionConfig } from 'src/gallery/utils/config-migrations.js';
import type { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import type { DeepPartial } from 'src/types.js';
import { unsetDeep } from 'src/utils/misc.js';

/*
A copy of Gallery's own values from the system-config row, in a system_metadata row Immich never touches. A settings
save in stock Immich keeps only the settings Immich knows; without the copy, the next Gallery start would take every
classification category as removed and the pet model as changed, and delete auto tags and named pets
(specs/2026-12-31-gallery-settings-copy-design.md).
*/

type StoredConfig = DeepPartial<SystemConfig>;
type MetadataRepo = Pick<SystemMetadataRepository, 'get' | 'set'>;

const PET_MODEL_PATH: string = 'machineLearning.petRecognition.modelName';

const pickGallerySettings = (config: unknown): StoredConfig =>
  pick(foldLegacyFaceSuggestionConfig(config), galleryConfigPaths);

/** What the copy holds and the stored row lost: everything when the row has no Gallery value left, else nothing. */
const getLostSettings = async (repo: MetadataRepo, stored: StoredConfig | null): Promise<StoredConfig> => {
  if (!isEmpty(pickGallerySettings(stored))) {
    return {};
  }

  const lost = pickGallerySettings(await repo.get(SystemMetadataKey.GallerySettingsCopy));
  if (get(lost, PET_MODEL_PATH) !== undefined) {
    // Only Gallery writes this state. Another model in it means an older Gallery, which does not know the copy, has
    // run on the stripped row: switching the model back would delete the pets named since.
    const state = await repo.get(SystemMetadataKey.PetRecognitionState);
    if (state?.modelName && state.modelName !== get(lost, PET_MODEL_PATH)) {
      unsetDeep(lost, PET_MODEL_PATH);
    }
  }
  return lost;
};

/**
Called by `updateConfig` with the row it is about to write. The copy goes first: a crash in between leaves a row the
next start copies again. A save before the first start (an `immich-admin` command) did not see the lost settings, so
they are added to what it saves.
*/
export const saveGallerySettingsCopy = async (repo: MetadataRepo, next: StoredConfig) => {
  merge(next, await getLostSettings(repo, await repo.get(SystemMetadataKey.SystemConfig)));
  await repo.set(SystemMetadataKey.GallerySettingsCopy, pickGallerySettings(next));
};

/**
At start: puts lost settings back, or brings the copy up to date with the row. Returns whether it put any back.
shortcut: `updateConfig` does not take the lock this runs under, so a reset of the last Gallery setting in the same
milliseconds as another worker's start can be undone; take it there if servers start while admins save.
*/
export const syncGallerySettingsCopy = async (repo: MetadataRepo): Promise<boolean> => {
  const stored = await repo.get(SystemMetadataKey.SystemConfig);
  const lost = await getLostSettings(repo, stored);
  const config = merge({}, stored, lost);
  const isRestored = !isEmpty(lost);
  if (isRestored) {
    await repo.set(SystemMetadataKey.SystemConfig, config);
  }

  const settings = pickGallerySettings(config);
  if (!isEqual(settings, await repo.get(SystemMetadataKey.GallerySettingsCopy))) {
    await repo.set(SystemMetadataKey.GallerySettingsCopy, settings);
  }
  return isRestored;
};
