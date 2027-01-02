import { test } from '#test/unit/fixtures.ts';
import { StorageMigrationDirection } from '@immich/sdk';
import { expect } from 'vitest';
import { page } from 'vitest/browser';
import Page from './+page.svelte';
import { load } from './+page.ts';

const batchId = '3f8a6c1e-9b2d-4e7a-8c15-0d2f6b7a91e4';
const estimate = {
  direction: StorageMigrationDirection.ToS3,
  fileCounts: {
    originals: 33_750,
    thumbnails: 45_930,
    previews: 45_972,
    fullsize: 3204,
    sidecars: 1126,
    encodedVideos: 2381,
    personThumbnails: 1948,
    profileImages: 6,
    total: 134_317,
  },
  estimatedSizeBytes: 443_023_917_056,
};
const idle = { isActive: false, active: 0, completed: 0, failed: 0, delayed: 0, waiting: 0 };
const startButton = () => page.getByRole('button', { name: 'admin.storage_migration_start_heading' });

beforeAll(() => {
  vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] });
  return () => vi.useRealTimers();
});

test('shows the counts and the size that the server sends', async ({ api, render, settle }) => {
  api.on({ getEstimate: () => ({ json: estimate }), getStatus: () => ({ json: { ...idle, failed: 2 } }) });

  await render(Page, load);
  await settle();

  await expect.element(page.getByText('134,317')).toBeVisible();
  await expect.element(page.getByText('45,972')).toBeVisible();
  await expect.element(page.getByText('412.6 GB')).toBeVisible();
  await expect.element(page.getByText('2', { exact: true })).toBeVisible();
  await expect.element(startButton()).toBeEnabled();
});

test('starts a migration, then shows that it runs', async ({ api, render, settle }) => {
  let status = idle;
  api.on({
    getEstimate: () => ({ json: estimate }),
    getStatus: () => ({ json: status }),
    start: () => {
      status = { ...idle, isActive: true, active: 5, waiting: 1000 };
      return { status: 201, json: { batchId } };
    },
  });
  await render(Page, load);
  await settle();

  await startButton().click();
  await settle();

  expect(api.start).toHaveBeenCalledWith({
    body: {
      direction: 'toS3',
      deleteSource: false,
      concurrency: 5,
      includeExternalLibraries: false,
      fileTypes: {
        originals: true,
        thumbnails: true,
        previews: true,
        fullsize: true,
        encodedVideos: true,
        sidecars: true,
        personThumbnails: true,
        profileImages: true,
      },
    },
  });
  await expect.element(page.getByText('admin.storage_migration_active', { exact: true })).toBeVisible();
  await expect.element(startButton()).toBeDisabled();
});

test('rolls a migration back by its batch ID', async ({ api, render, settle }) => {
  api.on({
    getEstimate: () => ({ json: estimate }),
    getStatus: () => ({ json: idle }),
    rollback: () => ({ status: 201, json: { rolledBack: 3, failed: 0, total: 3 } }),
  });
  await render(Page, load);
  await settle();

  await page.getByLabelText('admin.storage_migration_batch_id').fill(batchId);
  await page.getByRole('button', { name: 'admin.storage_migration_rollback' }).click();
  await settle();

  expect(api.rollback).toHaveBeenCalledWith({ params: { batchId } });
  await expect.element(page.getByLabelText('admin.storage_migration_batch_id')).toHaveValue('');
});
