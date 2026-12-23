import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { test } from '#test/unit/fixtures.ts';
import { afterEach, expect } from 'vitest';
import { page } from 'vitest/browser';
import Page from './+page.svelte';
import { load } from './+page.ts';

afterEach(() => {
  authManager.isDemo = false;
});

test('opens the settings for demo preview users without the import action', async ({ data, render }) => {
  data.user.isAdmin = false;
  authManager.isDemo = true;
  await render(Page, load);

  await expect.element(page.getByText('Read-only demo')).toBeVisible();
  await expect.element(page.getByRole('button', { name: 'export_as_json' })).toBeInTheDocument();
  await expect.element(page.getByRole('button', { name: 'import_from_json' })).not.toBeInTheDocument();
});
