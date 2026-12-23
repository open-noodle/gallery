import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { test } from '#test/unit/fixtures.ts';
import { afterEach, beforeEach, describe, expect, vi } from 'vitest';

const ONE_HOUR = 60 * 60 * 1000;

describe('AuthManager', () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
  });

  afterEach(() => {
    vi.useRealTimers();
    authManager.isDemo = false;
  });

  test('stays authenticated after the app idles', async ({ data }) => {
    await authManager.load();

    vi.advanceTimersByTime(ONE_HOUR);

    expect(authManager.authenticated).toBe(true);
    expect(authManager.user.id).toBe(data.user.id);
  });
});

describe('AuthManager demo admin preview', () => {
  afterEach(() => {
    authManager.isDemo = false;
  });

  test('lets real admins preview admin', async ({ data }) => {
    data.user.isAdmin = true;
    await authManager.load();

    expect(authManager.canPreviewAdmin).toBe(true);
    expect(authManager.isReadOnlyDemo).toBe(false);
  });

  test('lets the demo user preview admin without becoming admin', async ({ data, api }) => {
    data.user.isAdmin = false;
    authManager.isDemo = true;
    await authManager.load();

    expect(authManager.user.isAdmin).toBe(false);
    expect(authManager.canPreviewAdmin).toBe(true);
    expect(authManager.isReadOnlyDemo).toBe(true);
    expect(api.getAdminConfig).toHaveBeenCalled();
  });

  test('does not let other users preview admin', async ({ data, api }) => {
    data.user.isAdmin = false;
    await authManager.load();

    expect(authManager.canPreviewAdmin).toBe(false);
    expect(authManager.isReadOnlyDemo).toBe(false);
    expect(api.getAdminConfig).not.toHaveBeenCalled();
  });

  test('previews nothing before a user is loaded', () => {
    authManager.isDemo = true;

    expect(authManager.canPreviewAdmin).toBe(false);
    expect(authManager.isReadOnlyDemo).toBe(false);
  });

  test('clears the demo flag on logout', async ({ data, api }) => {
    data.user.isAdmin = false;
    authManager.isDemo = true;
    await authManager.load();

    await authManager.logout();
    expect(api.logout).toHaveBeenCalledWith({});

    expect(authManager.isDemo).toBe(false);
  });
});
