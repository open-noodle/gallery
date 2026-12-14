import {
  NOTIFICATION_KINDS,
  notificationKind,
  planNotificationPreferencePatch,
  resolveNotificationPreferences,
} from 'src/gallery/utils/notification-kinds.js';

// The registry of server-sourced notification kinds (specs/2026-12-14-mobile-notifications-design.md, "API contract").
describe('notification kinds', () => {
  it('lists the four server-sourced kinds with their values and defaults', () => {
    expect(NOTIFICATION_KINDS).toEqual([
      { kind: 'spaceNewAssets', allowedValues: ['on', 'off'], default: 'on' },
      { kind: 'spaceInvite', allowedValues: ['on', 'off'], default: 'on' },
      { kind: 'memory', allowedValues: ['daily', 'weekly', 'off'], default: 'weekly' },
      { kind: 'cleanup', allowedValues: ['on', 'off'], default: 'off' },
    ]);
  });

  it('looks a kind up by key, and not by inherited object keys', () => {
    expect(notificationKind('memory')?.default).toBe('weekly');
    expect(notificationKind('backupFailed')).toBeUndefined();
    expect(notificationKind('toString')).toBeUndefined();
  });

  describe('resolveNotificationPreferences', () => {
    it('gives every kind its default when nothing is stored', () => {
      expect(resolveNotificationPreferences([])).toEqual([
        { kind: 'spaceNewAssets', value: 'on', allowedValues: ['on', 'off'], default: 'on' },
        { kind: 'spaceInvite', value: 'on', allowedValues: ['on', 'off'], default: 'on' },
        { kind: 'memory', value: 'weekly', allowedValues: ['daily', 'weekly', 'off'], default: 'weekly' },
        { kind: 'cleanup', value: 'off', allowedValues: ['on', 'off'], default: 'off' },
      ]);
    });

    it('uses a stored value, ignores stored rows of unknown kinds, and falls back on a value no longer allowed', () => {
      const resolved = resolveNotificationPreferences([
        { kind: 'memory', value: 'daily' },
        { kind: 'cleanup', value: 'sometimes' },
        { kind: 'retiredKind', value: 'on' },
      ]);
      expect(resolved.map(({ kind, value }) => [kind, value])).toEqual([
        ['spaceNewAssets', 'on'],
        ['spaceInvite', 'on'],
        ['memory', 'daily'],
        ['cleanup', 'off'],
      ]);
    });
  });

  describe('planNotificationPreferencePatch', () => {
    it('stores a value that differs from the default and deletes one equal to it', () => {
      expect(planNotificationPreferencePatch({ memory: 'daily', cleanup: 'off' })).toEqual({
        errors: [],
        upserts: [{ kind: 'memory', value: 'daily' }],
        deletes: ['cleanup'],
      });
    });

    it('reports an unknown kind and a value that is not allowed', () => {
      const plan = planNotificationPreferencePatch({ memory: 'sometimes', backupFailed: 'on', spaceInvite: 'off' });
      expect(plan.errors).toEqual([
        'memory: value must be one of daily, weekly, off',
        'backupFailed: unknown notification kind',
      ]);
    });

    it('treats an empty patch as nothing to do', () => {
      expect(planNotificationPreferencePatch({})).toEqual({ errors: [], upserts: [], deletes: [] });
    });
  });
});
