import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import type { MockData } from '#test/common/data.ts';
import { test } from '#test/unit/fixtures.ts';
import { afterEach, beforeEach, describe, expect } from 'vitest';
import { page } from 'vitest/browser';
import Page from './+page.svelte';
import { load } from './+page.ts';

const filename = 'immich-db-backup-20260324T110000-v1.2.3-snapshot.sql.gz';
const checkAll = page.getByRole('button', { name: 'admin.maintenance_integrity_check_all' });
const checkOne = page.getByRole('button', { name: 'admin.maintenance_integrity_check', exact: true });
const uploadCard = page.getByText('admin.maintenance_upload_backup');
const notice = page.getByText('Read-only demo');

const addBackup = (data: MockData) => data.backups.backups.push({ filename, filesize: 1024, timezone: 'UTC' });

afterEach(() => {
  authManager.isDemo = false;
});

test('real admins keep every maintenance control', async ({ data, render, app }) => {
  addBackup(data);
  await render(Page, load);
  await app.admin.maintenance.restoreBackupButton.click();

  await expect.element(app.admin.maintenance.startButton).toBeVisible();
  await expect.element(checkAll).toBeVisible();
  await expect.element(uploadCard).toBeVisible();
  await expect.element(app.admin.maintenance.backupRestoreButton).toBeVisible();
  await expect.element(app.admin.maintenance.backupMenuButton).toBeVisible();
  await expect.element(notice).not.toBeInTheDocument();
});

// Everything hidden here is a write the demo interceptor rejects, or a download outside the demo preview allowlist.
describe('demo preview users', () => {
  beforeEach<{ data: MockData }>(({ data }) => {
    data.user.isAdmin = false;
    authManager.isDemo = true;
    addBackup(data);
  });

  test('see the page and the notice without any write control', async ({ render, app }) => {
    await render(Page, load);

    await expect.element(notice).toBeVisible();
    expect(page.getByRole('link', { name: 'view' }).elements()).toHaveLength(3);
    await expect.element(app.admin.maintenance.startButton).not.toBeInTheDocument();
    await expect.element(checkAll).not.toBeInTheDocument();
    await expect.element(checkOne).not.toBeInTheDocument();
  });

  test('see the backups without upload, restore, download or delete', async ({ render, app }) => {
    await render(Page, load);
    await app.admin.maintenance.restoreBackupButton.click();

    await expect.element(app.admin.maintenance.backup(filename)).toBeVisible();
    await expect.element(uploadCard).not.toBeInTheDocument();
    await expect.element(app.admin.maintenance.backupRestoreButton).not.toBeInTheDocument();
    await expect.element(app.admin.maintenance.backupMenuButton).not.toBeInTheDocument();
  });
});
