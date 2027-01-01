import { noFiles, type StoredFiles } from '#lib/gallery/storage-migration/storage-migration.ts';
import { init, register, waitLocale } from 'svelte-i18n';

export const GiB = 1024 ** 3;

/** The files in one place, with none of the types that are not named. */
export const stored = (fileCounts: Partial<StoredFiles['fileCounts']>, estimatedSizeBytes = 0): StoredFiles => ({
  fileCounts: { ...noFiles.fileCounts, ...fileCounts },
  estimatedSizeBytes,
});

/** The test setup renders keys. What these parts say has numbers in it, so their specs read the English texts. */
export const useEnglish = () => {
  beforeAll(async () => {
    register('en-US', () => import('#i18n/en.json'));
    await init({ fallbackLocale: 'en-US', initialLocale: 'en-US' });
    await waitLocale('en-US');
  });
};
