import { stored } from '#lib/gallery/storage-migration/storage-migration.test-helpers.ts';
import { test } from '#test/unit/fixtures.ts';
import { expect } from 'vitest';
import { page } from 'vitest/browser';
import Page from './+page.svelte';
import { load } from './+page.ts';

// What the page shows in which situation is in StorageMigrationPage.spec.ts.
test('shows where the files are', async ({ api, render, settle }) => {
  const { fileCounts } = stored({});
  api.on({
    getEstimate: ({ params: { direction } }) => ({
      json: { direction, fileCounts: { ...fileCounts, total: 0 }, estimatedSizeBytes: 0 },
    }),
    getStatus: () => ({
      json: { isActive: false, active: 0, completed: 0, failed: 0, delayed: 0, waiting: 0 },
    }),
  });

  await render(Page, load);
  await settle();

  await expect.element(page.getByRole('heading', { level: 1 })).toHaveTextContent('admin.storage_migration_on_disk');
});
