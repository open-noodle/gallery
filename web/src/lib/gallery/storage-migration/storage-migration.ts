import { isHttpError, type StorageMigrationFileTypesDto } from '@immich/sdk';
import type { Translations } from 'svelte-i18n';

export type FileType = keyof StorageMigrationFileTypesDto;
export type ChosenFileTypes = Record<FileType, boolean>;

/** The files in one place as the server counts them: how many of each type, and how large the originals are. */
export type StoredFiles = { fileCounts: Record<FileType, number>; estimatedSizeBytes: number };

/** What the admin chooses before a migration starts. */
export type MigrationPlan = {
  fileTypes: ChosenFileTypes;
  includeExternalLibraries: boolean;
  deleteSource: boolean;
  concurrency: number;
};

/** In the order of the page: what people uploaded first, then what Gallery made from it. */
export const fileTypes: { type: FileType; label: Translations; description: Translations }[] = [
  {
    type: 'originals',
    label: 'admin.storage_migration_file_type_originals',
    description: 'admin.storage_migration_file_type_originals_description',
  },
  {
    type: 'sidecars',
    label: 'admin.storage_migration_file_type_sidecars',
    description: 'admin.storage_migration_file_type_sidecars_description',
  },
  {
    type: 'thumbnails',
    label: 'admin.storage_migration_file_type_thumbnails',
    description: 'admin.storage_migration_file_type_thumbnails_description',
  },
  {
    type: 'previews',
    label: 'admin.storage_migration_file_type_previews',
    description: 'admin.storage_migration_file_type_previews_description',
  },
  {
    type: 'fullsize',
    label: 'admin.storage_migration_file_type_full_size',
    description: 'admin.storage_migration_file_type_full_size_description',
  },
  {
    type: 'encodedVideos',
    label: 'admin.storage_migration_file_type_encoded_videos',
    description: 'admin.storage_migration_file_type_encoded_videos_description',
  },
  {
    type: 'personThumbnails',
    label: 'admin.storage_migration_file_type_person_thumbnails',
    description: 'admin.storage_migration_file_type_person_thumbnails_description',
  },
  {
    type: 'profileImages',
    label: 'admin.storage_migration_file_type_profile_images',
    description: 'admin.storage_migration_file_type_profile_images_description',
  },
];

const mapTypes = <T>(getValue: (type: FileType) => T) =>
  Object.fromEntries(fileTypes.map(({ type }) => [type, getValue(type)])) as Record<FileType, T>;

export const noFiles: StoredFiles = { fileCounts: mapTypes(() => 0), estimatedSizeBytes: 0 };

/** Deletes nothing and leaves external libraries alone, so that only a choice of the admin does either. */
export const getDefaultPlan = (): MigrationPlan => ({
  fileTypes: mapTypes(() => true),
  includeExternalLibraries: false,
  deleteSource: false,
  concurrency: 5,
});

export const countFiles = ({ fileCounts }: StoredFiles, chosen?: ChosenFileTypes) => {
  let count = 0;
  for (const { type } of fileTypes) {
    count += !chosen || chosen[type] ? fileCounts[type] : 0;
  }
  return count;
};

export const addFiles = (a: StoredFiles, b: StoredFiles): StoredFiles => ({
  fileCounts: mapTypes((type) => a.fileCounts[type] + b.fileCounts[type]),
  estimatedSizeBytes: a.estimatedSizeBytes + b.estimatedSizeBytes,
});

/** What is in `all` and not in `part`. Never below zero: the server counts the two one after the other. */
export const subtractFiles = (all: StoredFiles, part: StoredFiles): StoredFiles => ({
  fileCounts: mapTypes((type) => Math.max(0, all.fileCounts[type] - part.fileCounts[type])),
  estimatedSizeBytes: Math.max(0, all.estimatedSizeBytes - part.estimatedSizeBytes),
});

/**
What a plan moves. `own` are Gallery's own files in the place they leave, `external` those in the folders of external
libraries, of which only originals and sidecars move. So the files of external libraries depend on the chosen types too.
*/
export const getPlannedFiles = (plan: MigrationPlan, own: StoredFiles, external: StoredFiles) => {
  const chosenExternal = countFiles(external, plan.fileTypes);
  const moves = plan.includeExternalLibraries ? addFiles(own, external) : own;

  return {
    moves,
    count: countFiles(moves, plan.fileTypes),
    /** External files of the chosen types, whether the plan takes them along or not. */
    external: chosenExternal,
    includesExternal: plan.includeExternalLibraries && chosenExternal > 0,
  };
};

/**
Whether the server said no. Any other error leaves open what it did: a proxy can give up on a request, such as a large
rollback that takes minutes, before the server is done with it.
*/
export const isRefusal = (error: unknown) => isHttpError(error) && error.status < 500;
