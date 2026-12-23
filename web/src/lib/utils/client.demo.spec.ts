import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { queryClient } from '#lib/queries/client.ts';
import { getServerConfigQuery } from '#lib/queries/server-info.query.ts';
import { init } from '#lib/utils/client.ts';
import { test } from '#test/unit/fixtures.ts';
import { afterEach, expect } from 'vitest';

afterEach(() => {
  authManager.isDemo = false;
});

test('init marks the auth manager as demo before it loads a session', async ({ data, api }) => {
  data.serverConfig.demoMode = true;
  data.user.isAdmin = false;
  queryClient.removeQueries({ queryKey: getServerConfigQuery().queryKey, exact: true });

  await init(fetch);

  expect(authManager.isReadOnlyDemo).toBe(true);
  expect(api.getAdminConfig).toHaveBeenCalled();
});
