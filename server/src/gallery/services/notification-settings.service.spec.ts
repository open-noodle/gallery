import { BadRequestException } from '@nestjs/common';
import { NotificationDevicePermission, NotificationDevicePlatform } from 'src/enum.js';
import { NotificationSettingsService } from 'src/gallery/services/notification-settings.service.js';
import { factory } from 'test/small.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

// specs/2026-12-14-mobile-notifications-design.md, "API contract" and "Server storage".
describe(NotificationSettingsService.name, () => {
  let sut: NotificationSettingsService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(NotificationSettingsService));
  });

  describe('checkIn', () => {
    it('records the device of the caller session and answers when it first checked in', async () => {
      const auth = factory.auth({ session: { id: 'session-1' } });
      const registeredAt = new Date('2026-12-01T10:00:00.000Z');
      mocks.notificationSettings.checkIn.mockResolvedValue({ registeredAt });

      await expect(
        sut.checkIn(auth, {
          platform: NotificationDevicePlatform.Android,
          permission: NotificationDevicePermission.Provisional,
        }),
      ).resolves.toEqual({ registeredAt: '2026-12-01T10:00:00.000Z' });
      expect(mocks.notificationSettings.checkIn).toHaveBeenCalledWith(
        'session-1',
        NotificationDevicePlatform.Android,
        NotificationDevicePermission.Provisional,
      );
    });

    it('refuses a request without a session, such as one with an API key', async () => {
      const auth = factory.auth({ apiKey: { id: 'key-1' } });

      await expect(
        sut.checkIn(auth, {
          platform: NotificationDevicePlatform.Ios,
          permission: NotificationDevicePermission.Allowed,
        }),
      ).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.notificationSettings.checkIn).not.toHaveBeenCalled();
    });
  });

  describe('getPreferences', () => {
    it('lists every kind with the stored value or the default', async () => {
      mocks.notificationSettings.getPreferences.mockResolvedValue([{ kind: 'memory', value: 'daily' }]);

      const { kinds } = await sut.getPreferences(factory.auth());

      expect(kinds.map(({ kind, value }) => [kind, value])).toEqual([
        ['spaceNewAssets', 'on'],
        ['spaceInvite', 'on'],
        ['memory', 'daily'],
        ['cleanup', 'off'],
      ]);
    });
  });

  describe('updatePreferences', () => {
    it('stores changed values and deletes the row of a value set back to its default', async () => {
      const auth = factory.auth();
      mocks.notificationSettings.getPreferences.mockResolvedValue([]);

      await sut.updatePreferences(auth, { values: { memory: 'daily', cleanup: 'off' } });

      expect(mocks.notificationSettings.updatePreferences).toHaveBeenCalledWith(
        auth.user.id,
        [{ kind: 'memory', value: 'daily' }],
        ['cleanup'],
      );
    });

    it.each([
      ['an unknown kind', { backupFailed: 'on' }],
      ['a value the kind does not allow', { memory: 'sometimes' }],
      ['one bad key among good ones', { memory: 'daily', cleanup: 'sometimes' }],
    ])('rejects %s and writes nothing', async (_label, values) => {
      await expect(sut.updatePreferences(factory.auth(), { values })).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.notificationSettings.updatePreferences).not.toHaveBeenCalled();
    });
  });

  describe('isUserEligible', () => {
    it('asks for a device seen within the last 30 days', async () => {
      const now = new Date('2026-12-31T00:00:00.000Z');
      mocks.notificationSettings.hasEligibleDevice.mockResolvedValue(true);

      await expect(sut.isUserEligible('user-1', now)).resolves.toBe(true);
      expect(mocks.notificationSettings.hasEligibleDevice).toHaveBeenCalledWith(
        'user-1',
        new Date('2026-12-01T00:00:00.000Z'),
      );
    });
  });

  describe('getEffectivePreference', () => {
    it.each([
      ['a stored value', 'daily', 'daily'],
      ['the default without a row', undefined, 'weekly'],
      ['the default for a stored value no longer allowed', 'hourly', 'weekly'],
    ])('gives %s', async (_label, stored, expected) => {
      mocks.notificationSettings.getPreference.mockResolvedValue(stored);
      await expect(sut.getEffectivePreference('user-1', 'memory')).resolves.toBe(expected);
    });

    it('throws for a kind the registry does not know', async () => {
      await expect(sut.getEffectivePreference('user-1', 'backupFailed')).rejects.toThrow(/backupFailed/);
    });
  });
});
