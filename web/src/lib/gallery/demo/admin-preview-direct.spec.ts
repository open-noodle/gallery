import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { queryClient } from '#lib/queries/client.ts';
import { getAdminConfigQuery } from '#lib/queries/config-admin.query.ts';
import { getServerConfigQuery } from '#lib/queries/server-info.query.ts';
import { test } from '#test/unit/fixtures.ts';
import { afterEach, expect } from 'vitest';

afterEach(() => {
  authManager.isDemo = false;
  queryClient.removeQueries({ queryKey: getServerConfigQuery().queryKey, exact: true });
});

// A page's own load runs alongside the root layout's, so it can ask for the session before the layout has set isDemo.
test('a demo admin page opened directly has the demo flag and the config', async ({ data }) => {
  data.serverConfig.demoMode = true;
  data.user.isAdmin = false;
  queryClient.removeQueries({ queryKey: getServerConfigQuery().queryKey, exact: true });

  await authManager.load();

  expect(authManager.canPreviewAdmin).toBe(true);
  expect(queryClient.getQueryData(getAdminConfigQuery().queryKey)).toBeDefined();
});

test('a second load waits for the config the first one is still fetching', async ({ data }) => {
  data.serverConfig.demoMode = true;
  data.user.isAdmin = false;
  queryClient.removeQueries({ queryKey: getServerConfigQuery().queryKey, exact: true });
  await authManager.load();
  queryClient.removeQueries({ queryKey: getAdminConfigQuery().queryKey, exact: true });

  await authManager.load();

  expect(queryClient.getQueryData(getAdminConfigQuery().queryKey)).toBeDefined();
});

test('outside the demo a non-admin still gets neither', async ({ data, api }) => {
  data.serverConfig.demoMode = false;
  data.user.isAdmin = false;
  queryClient.removeQueries({ queryKey: getServerConfigQuery().queryKey, exact: true });

  await authManager.load();

  expect(authManager.canPreviewAdmin).toBe(false);
  expect(api.getAdminConfig).not.toHaveBeenCalled();
});
