import { NotificationLevel, NotificationType } from 'src/enum.js';
import {
  SPACE_NEW_ASSETS_DEBOUNCE_MS,
  SPACE_NEW_ASSETS_MAX_WAIT_MS,
  spaceInviteNotification,
  spaceNewAssetsDelay,
  spaceNewAssetsNotification,
  wantsSpaceNewAssets,
} from 'src/gallery/utils/space-notifications.js';

const MINUTE = 60_000;

// specs/2026-12-14-mobile-notifications-design.md, "Producers" and "API contract".
describe('space notifications', () => {
  describe('spaceNewAssetsDelay', () => {
    const first = Date.parse('2026-12-14T10:00:00.000Z');

    it('waits about five minutes after the first add', () => {
      expect(SPACE_NEW_ASSETS_DEBOUNCE_MS).toBe(5 * MINUTE);
      expect(spaceNewAssetsDelay(first, first)).toBe(5 * MINUTE);
    });

    it('re-arms the full delay on each later add', () => {
      expect(spaceNewAssetsDelay(first + 4 * MINUTE, first)).toBe(5 * MINUTE);
      expect(spaceNewAssetsDelay(first + 20 * MINUTE, first)).toBe(5 * MINUTE);
    });

    it('never waits past thirty minutes from the first pending add', () => {
      expect(SPACE_NEW_ASSETS_MAX_WAIT_MS).toBe(30 * MINUTE);
      expect(spaceNewAssetsDelay(first + 27 * MINUTE, first)).toBe(3 * MINUTE);
      expect(spaceNewAssetsDelay(first + 30 * MINUTE, first)).toBe(0);
      expect(spaceNewAssetsDelay(first + 45 * MINUTE, first)).toBe(0);
    });

    it('fires by the max wait under a steady trickle of adds every four minutes', () => {
      let fireAt = Infinity;
      // bounded, so a missing cap fails instead of looping forever
      for (let now = first; now < fireAt && now < first + 24 * 60 * MINUTE; now += 4 * MINUTE) {
        fireAt = now + spaceNewAssetsDelay(now, first);
      }
      expect(fireAt).toBeLessThanOrEqual(first + 30 * MINUTE);
    });
  });

  describe('wantsSpaceNewAssets', () => {
    const now = new Date('2026-12-14T10:00:00.000Z');

    it('is on for a member with the space on and no mute', () => {
      expect(wantsSpaceNewAssets({ notifyNewAssets: true, notifyMutedUntil: null }, now)).toBe(true);
    });

    it('is off for a member who turned the space off', () => {
      expect(wantsSpaceNewAssets({ notifyNewAssets: false, notifyMutedUntil: null }, now)).toBe(false);
    });

    it('is off while muted and on again once the mute has passed', () => {
      expect(
        wantsSpaceNewAssets({ notifyNewAssets: true, notifyMutedUntil: new Date('2026-12-21T00:00:00.000Z') }, now),
      ).toBe(false);
      expect(
        wantsSpaceNewAssets({ notifyNewAssets: true, notifyMutedUntil: new Date('2026-12-13T00:00:00.000Z') }, now),
      ).toBe(true);
    });
  });

  describe('spaceNewAssetsNotification', () => {
    const space = { id: 'space-1', name: 'Family' };

    it('names one actor with the count and the space', () => {
      const row = spaceNewAssetsNotification({
        userId: 'user-1',
        space,
        count: 23,
        actors: [{ id: 'anna', name: 'Anna' }],
        actorCount: 1,
      });

      expect(row).toEqual({
        userId: 'user-1',
        type: NotificationType.Custom,
        level: NotificationLevel.Info,
        title: 'Anna added 23 photos to Family',
        description: null,
        data: {
          gallery: {
            v: 1,
            kind: 'spaceNewAssets',
            spaceId: 'space-1',
            spaceName: 'Family',
            actorIds: ['anna'],
            actorNames: ['Anna'],
            actorCount: 1,
            count: 23,
          },
        },
      });
    });

    it('says "photo" for one', () => {
      const row = spaceNewAssetsNotification({
        userId: 'user-1',
        space,
        count: 1,
        actors: [{ id: 'anna', name: 'Anna' }],
        actorCount: 1,
      });
      expect(row.title).toBe('Anna added 1 photo to Family');
    });

    it('names the newest actor and counts the others, keeping at most three names, newest first', () => {
      const row = spaceNewAssetsNotification({
        userId: 'user-1',
        space,
        count: 40,
        actors: [
          { id: 'tom', name: 'Tom' },
          { id: 'anna', name: 'Anna' },
          { id: 'eve', name: 'Eve' },
          { id: 'bob', name: 'Bob' },
        ],
        actorCount: 4,
      });

      expect(row.title).toBe('Tom and 3 others added 40 photos to Family');
      expect((row.data as { gallery: unknown }).gallery).toMatchObject({
        actorIds: ['tom', 'anna', 'eve'],
        actorNames: ['Tom', 'Anna', 'Eve'],
        actorCount: 4,
        count: 40,
      });
    });

    it('says "1 other" for two actors', () => {
      const row = spaceNewAssetsNotification({
        userId: 'user-1',
        space,
        count: 2,
        actors: [
          { id: 'tom', name: 'Tom' },
          { id: 'anna', name: 'Anna' },
        ],
        actorCount: 2,
      });
      expect(row.title).toBe('Tom and 1 other added 2 photos to Family');
    });
  });

  describe('spaceInviteNotification', () => {
    it('names the inviter and the space', () => {
      expect(
        spaceInviteNotification({
          userId: 'user-2',
          space: { id: 'space-1', name: 'Family' },
          inviter: { id: 'anna', name: 'Anna' },
        }),
      ).toEqual({
        userId: 'user-2',
        type: NotificationType.Custom,
        level: NotificationLevel.Info,
        title: 'Anna invited you to Family',
        description: null,
        data: {
          gallery: {
            v: 1,
            kind: 'spaceInvite',
            spaceId: 'space-1',
            spaceName: 'Family',
            inviterId: 'anna',
            inviterName: 'Anna',
          },
        },
      });
    });
  });
});
