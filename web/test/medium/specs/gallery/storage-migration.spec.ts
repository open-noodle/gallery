import { Route } from '#lib/route.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import { StorageMigrationDirection } from '@immich/sdk';

const idle = { isActive: false, active: 0, completed: 0, failed: 0, delayed: 0, waiting: 0 };

test('a migration that deletes the old copies, from the admin menu to its end', async ({ page, data, api }) => {
  data.serverFeatures.s3Storage = true;
  let status = idle;
  let inS3 = false;
  api.on({
    getEstimate: ({ params: { direction } }) => {
      const originals = (direction === StorageMigrationDirection.ToDisk) === inS3 ? 120 : 0;
      const none = { thumbnails: 0, previews: 0, fullsize: 0, encodedVideos: 0, personThumbnails: 0, profileImages: 0 };
      const fileCounts = { ...none, originals, sidecars: 0, total: originals };
      return { json: { direction, fileCounts, estimatedSizeBytes: originals * 1000 } };
    },
    getStatus: () => ({ json: status }),
    start: () => {
      status = { ...idle, isActive: true, active: 5, waiting: 115 };
      return { status: 201, json: { batchId: '3f8a6c1e-9b2d-4e7a-8c15-0d2f6b7a91e4' } };
    },
  });
  const title = page.getByRole('heading', { level: 1 });
  const startButton = page.getByRole('button', { name: 'admin.storage_migration_start_heading' });

  await page.goto(Route.users());
  await page.getByRole('link', { name: 'admin.storage_migration' }).click();
  await expect(page).toHaveURL(Route.storageMigration());
  await expect(title).toHaveText('admin.storage_migration_to_s3');

  await page.getByRole('radio', { name: 'admin.storage_migration_delete_from_disk' }).check();
  await startButton.click();
  await page.getByRole('button', { name: 'admin.storage_migration_confirm_move_to_s3' }).click();
  await expect(title).toHaveText('admin.storage_migration_running_to_s3');
  expect(api.start).toHaveBeenCalledWith({
    body: expect.objectContaining({ direction: 'toS3', deleteSource: true, includeExternalLibraries: false }),
  });

  // the page asks every five seconds
  status = idle;
  inS3 = true;
  await expect(title).toHaveText('admin.storage_migration_done');
  await expect(page.getByText('admin.storage_migration_finished', { exact: true })).toBeVisible();
  await expect(startButton).toBeHidden();
});
