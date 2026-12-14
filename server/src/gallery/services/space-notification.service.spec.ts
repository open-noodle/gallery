import { JobName, JobStatus, NotificationLevel, NotificationType } from 'src/enum.js';
import { SpaceNotificationService } from 'src/gallery/services/space-notification.service.js';
import { factory } from 'test/small.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

const NOW = new Date('2026-12-14T10:00:00.000Z');
const SPACE_ID = 'space-1';

const recipient = (overrides: Partial<Record<string, unknown>> = {}) => ({
  userId: 'member-1',
  joinedAt: new Date('2026-12-01T00:00:00.000Z'),
  lastViewedAt: null as Date | null,
  notifiedUpTo: null as Date | null,
  notifyNewAssets: true,
  notifyMutedUntil: null as Date | null,
  ...overrides,
});

const additions = (count: number) => ({
  count,
  lastAddedAt: count > 0 ? new Date('2026-12-14T09:55:00.000Z') : null,
  actors: count > 0 ? [{ id: 'anna', name: 'Anna' }] : [],
  actorCount: count > 0 ? 1 : 0,
});

// specs/2026-12-14-mobile-notifications-design.md, "Producers": the new-photos pass of one space.
describe(SpaceNotificationService.name, () => {
  let sut: SpaceNotificationService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    vi.useFakeTimers({ now: NOW, toFake: ['Date'] });
    ({ sut, mocks } = newTestService(SpaceNotificationService));
    mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: SPACE_ID, name: 'Family' }));
    mocks.spaceNotification.getNewAssetsRecipients.mockResolvedValue([recipient()]);
    mocks.spaceNotification.getUnseenAdditions.mockResolvedValue(additions(23));
    mocks.spaceNotification.advanceNotifiedUpTo.mockResolvedValue(true);
    mocks.notificationSettings.hasEligibleDevice.mockResolvedValue(true);
    mocks.notificationSettings.getPreference.mockResolvedValue(void 0);
    mocks.notification.create.mockImplementation((row: any) =>
      Promise.resolve({ id: 'row-1', createdAt: NOW, readAt: null, ...row }),
    );
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  const run = () => sut.handleSpaceNewAssets({ spaceId: SPACE_ID });

  describe('handleSpaceNewAssets', () => {
    it('writes one row per member with new photos from others, emits it, and moves the watermark', async () => {
      await expect(run()).resolves.toBe(JobStatus.Success);

      expect(mocks.notification.create).toHaveBeenCalledTimes(1);
      expect(mocks.notification.create).toHaveBeenCalledWith({
        userId: 'member-1',
        type: NotificationType.Custom,
        level: NotificationLevel.Info,
        title: 'Anna added 23 photos to Family',
        description: null,
        data: {
          gallery: {
            v: 1,
            kind: 'spaceNewAssets',
            spaceId: SPACE_ID,
            spaceName: 'Family',
            actorIds: ['anna'],
            actorNames: ['Anna'],
            actorCount: 1,
            count: 23,
          },
        },
      });
      expect(mocks.spaceNotification.advanceNotifiedUpTo).toHaveBeenCalledWith(
        SPACE_ID,
        'member-1',
        null,
        new Date('2026-12-14T09:55:00.000Z'),
      );
      expect(mocks.websocket.clientSend).toHaveBeenCalledWith(
        'on_notification',
        'member-1',
        expect.objectContaining({ id: 'row-1', type: NotificationType.Custom }),
      );
    });

    it('counts since the newest of the watermark, the last view and joining', async () => {
      const lastViewedAt = new Date('2026-12-14T09:00:00.000Z');
      const notifiedUpTo = new Date('2026-12-14T08:00:00.000Z');
      mocks.spaceNotification.getNewAssetsRecipients.mockResolvedValue([recipient({ lastViewedAt, notifiedUpTo })]);

      await run();

      expect(mocks.spaceNotification.getUnseenAdditions).toHaveBeenCalledWith(SPACE_ID, 'member-1', lastViewedAt);

      mocks.spaceNotification.getNewAssetsRecipients.mockResolvedValue([
        recipient({ lastViewedAt: new Date('2026-12-14T07:00:00.000Z'), notifiedUpTo }),
      ]);
      await run();
      expect(mocks.spaceNotification.getUnseenAdditions).toHaveBeenLastCalledWith(SPACE_ID, 'member-1', notifiedUpTo);

      // never looked and never notified: from joining, not from the space's beginning
      mocks.spaceNotification.getNewAssetsRecipients.mockResolvedValue([recipient()]);
      await run();
      expect(mocks.spaceNotification.getUnseenAdditions).toHaveBeenLastCalledWith(
        SPACE_ID,
        'member-1',
        new Date('2026-12-01T00:00:00.000Z'),
      );
    });

    it('writes nothing when there is nothing new since the member last looked', async () => {
      mocks.spaceNotification.getUnseenAdditions.mockResolvedValue(additions(0));

      await run();

      expect(mocks.notification.create).not.toHaveBeenCalled();
      expect(mocks.spaceNotification.advanceNotifiedUpTo).not.toHaveBeenCalled();
      expect(mocks.websocket.clientSend).not.toHaveBeenCalled();
    });

    it('skips a member who turned the space off', async () => {
      mocks.spaceNotification.getNewAssetsRecipients.mockResolvedValue([recipient({ notifyNewAssets: false })]);

      await run();

      expect(mocks.notification.create).not.toHaveBeenCalled();
    });

    it('skips a muted member, and notifies again once the mute has passed', async () => {
      mocks.spaceNotification.getNewAssetsRecipients.mockResolvedValue([
        recipient({ notifyMutedUntil: new Date('2026-12-21T00:00:00.000Z') }),
      ]);
      await run();
      expect(mocks.notification.create).not.toHaveBeenCalled();

      mocks.spaceNotification.getNewAssetsRecipients.mockResolvedValue([
        recipient({ notifyMutedUntil: new Date('2026-12-13T00:00:00.000Z') }),
      ]);
      await run();
      expect(mocks.notification.create).toHaveBeenCalledTimes(1);
    });

    it('skips a member who turned the kind off', async () => {
      mocks.notificationSettings.getPreference.mockResolvedValue('off');

      await run();

      expect(mocks.notificationSettings.getPreference).toHaveBeenCalledWith('member-1', 'spaceNewAssets');
      expect(mocks.notification.create).not.toHaveBeenCalled();
    });

    it('skips a member without a phone that checked in with notifications allowed in the last 30 days', async () => {
      mocks.notificationSettings.hasEligibleDevice.mockResolvedValue(false);

      await run();

      expect(mocks.notificationSettings.hasEligibleDevice).toHaveBeenCalledWith(
        'member-1',
        new Date('2026-11-14T10:00:00.000Z'),
      );
      expect(mocks.notification.create).not.toHaveBeenCalled();
    });

    it('writes nothing when another pass moved the watermark first', async () => {
      mocks.spaceNotification.advanceNotifiedUpTo.mockResolvedValue(false);

      await run();

      expect(mocks.notification.create).not.toHaveBeenCalled();
    });

    it('skips a space deleted before the job ran', async () => {
      mocks.sharedSpace.getById.mockResolvedValue(void 0);

      await expect(run()).resolves.toBe(JobStatus.Skipped);
      expect(mocks.notification.create).not.toHaveBeenCalled();
    });

    it('goes on with the other members when one fails', async () => {
      mocks.spaceNotification.getNewAssetsRecipients.mockResolvedValue([
        recipient({ userId: 'member-1' }),
        recipient({ userId: 'member-2' }),
      ]);
      mocks.spaceNotification.getUnseenAdditions.mockRejectedValueOnce(new Error('boom'));

      await expect(run()).resolves.toBe(JobStatus.Failed);
      expect(mocks.notification.create).toHaveBeenCalledTimes(1);
      expect(mocks.notification.create).toHaveBeenCalledWith(expect.objectContaining({ userId: 'member-2' }));
    });
  });

  describe('onAlbumAssetsAdd', () => {
    it('queues the new-photos pass of every space showing the album on its timeline', async () => {
      mocks.sharedSpace.getSpacesLinkedToAlbum.mockResolvedValue([
        { spaceId: 'space-1', showInTimeline: true },
        { spaceId: 'space-2', showInTimeline: false },
        { spaceId: 'space-3', showInTimeline: true },
      ] as any);

      await sut.onAlbumAssetsAdd({ albumId: 'album-1', assetIds: ['asset-1'] });

      expect(mocks.job.queueAll).toHaveBeenCalledWith([
        { name: JobName.SpaceNewAssetsNotify, data: { spaceId: 'space-1' } },
        { name: JobName.SpaceNewAssetsNotify, data: { spaceId: 'space-3' } },
      ]);
    });

    it('queues nothing for an album in no space', async () => {
      mocks.sharedSpace.getSpacesLinkedToAlbum.mockResolvedValue([]);

      await sut.onAlbumAssetsAdd({ albumId: 'album-1', assetIds: ['asset-1'] });

      expect(mocks.job.queueAll).not.toHaveBeenCalled();
    });

    it('never fails the album add', async () => {
      mocks.sharedSpace.getSpacesLinkedToAlbum.mockRejectedValue(new Error('boom'));

      await expect(sut.onAlbumAssetsAdd({ albumId: 'album-1', assetIds: ['asset-1'] })).resolves.toBeUndefined();
    });
  });
});
