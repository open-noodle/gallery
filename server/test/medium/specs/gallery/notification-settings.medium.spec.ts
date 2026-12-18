/**
Mobile notification settings end to end (specs/2026-12-14-mobile-notifications-design.md, slice 1): the real
NotificationSettingsService and SharedSpaceService over the real repositories and database, through the same
service methods the controllers call.
*/
import { BadRequestException } from '@nestjs/common';
import { Kysely, sql } from 'kysely';
import { NotificationDevicePermission, NotificationDevicePlatform, SharedSpaceRole } from 'src/enum.js';
import { NotificationSettingsRepository } from 'src/gallery/repositories/notification-settings.repository.js';
import { NotificationSettingsService } from 'src/gallery/services/notification-settings.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SessionRepository } from 'src/repositories/session.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { MediumTestContext, newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

afterAll(async () => {
  await defaultDatabase.destroy();
});

const setup = () => {
  const { sut, ctx } = newMediumService(NotificationSettingsService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      DatabaseRepository,
      NotificationSettingsRepository,
      SessionRepository,
      SharedSpaceRepository,
      UserRepository,
    ],
    mock: [ResourceRepository, EventRepository, JobRepository, LoggingRepository, StorageRepository],
  });
  ctx.getMock(JobRepository).queue.mockResolvedValue(void 0);
  return { sut, ctx, spaces: ctx.getService(SharedSpaceService) };
};

const newPhoneUser = async (ctx: MediumTestContext) => {
  const { user } = await ctx.newUser();
  const { session } = await ctx.newSession({ userId: user.id });
  const auth = factory.auth({ user: { id: user.id, email: user.email }, session: { id: session.id as string } });
  return { user, session: { id: session.id as string }, auth };
};

const deviceOf = (db: Kysely<DB>, sessionId: string) =>
  db.selectFrom('notification_device').selectAll().where('sessionId', '=', sessionId).executeTakeFirst();

const preferenceRows = (db: Kysely<DB>, userId: string) =>
  db
    .selectFrom('notification_preference')
    .select(['kind', 'value'])
    .where('userId', '=', userId)
    .orderBy('kind')
    .execute();

const memoryOf = (kinds: Array<{ kind: string; value: string }>) =>
  kinds.find((entry) => entry.kind === 'memory')?.value;

describe('notification settings (medium)', () => {
  describe('device check-in', () => {
    it('records the caller session, updates it on the next check-in, and goes when the session does', async () => {
      const { sut, ctx } = setup();
      const db = ctx.database;
      const { auth, session } = await newPhoneUser(ctx);

      const first = await sut.checkIn(auth, {
        platform: NotificationDevicePlatform.Ios,
        permission: NotificationDevicePermission.Provisional,
      });
      const created = await deviceOf(db, session.id);
      expect(created).toMatchObject({ platform: 'ios', permission: 'provisional' });
      expect(new Date(first.registeredAt)).toEqual(created!.registeredAt);

      // Age the row so the second check-in's stamp is visibly newer.
      await db
        .updateTable('notification_device')
        .set({ registeredAt: sql`now() - interval '2 days'`, lastSeenAt: sql`now() - interval '2 days'` } as any)
        .where('sessionId', '=', session.id)
        .execute();
      const aged = await deviceOf(db, session.id);

      const second = await sut.checkIn(auth, {
        platform: NotificationDevicePlatform.Ios,
        permission: NotificationDevicePermission.Allowed,
      });
      const updated = await deviceOf(db, session.id);
      expect(updated!.permission).toBe('allowed');
      expect(updated!.registeredAt).toEqual(aged!.registeredAt);
      expect(new Date(second.registeredAt)).toEqual(aged!.registeredAt);
      expect(updated!.lastSeenAt.getTime()).toBeGreaterThan(aged!.lastSeenAt.getTime());

      // Signing out deletes the session.
      await ctx.get(SessionRepository).delete(session.id);
      await expect(deviceOf(db, session.id)).resolves.toBeUndefined();
    });

    it('refuses a request without a session, such as one with an API key, and records nothing', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const auth = factory.auth({ user: { id: user.id }, apiKey: { id: 'key' } });

      await expect(
        sut.checkIn(auth, {
          platform: NotificationDevicePlatform.Android,
          permission: NotificationDevicePermission.Allowed,
        }),
      ).rejects.toBeInstanceOf(BadRequestException);
      const devices = await ctx.database
        .selectFrom('notification_device')
        .innerJoin('session', 'session.id', 'notification_device.sessionId')
        .where('session.userId', '=', user.id)
        .selectAll()
        .execute();
      expect(devices).toEqual([]);
    });
  });

  describe('preferences', () => {
    it('lists every kind with its default and allowed values for a user who never changed one', async () => {
      const { sut, ctx } = setup();
      const { auth } = await newPhoneUser(ctx);

      await expect(sut.getPreferences(auth)).resolves.toEqual({
        kinds: [
          { kind: 'spaceNewAssets', value: 'on', allowedValues: ['on', 'off'], default: 'on' },
          { kind: 'spaceInvite', value: 'on', allowedValues: ['on', 'off'], default: 'on' },
          { kind: 'memory', value: 'weekly', allowedValues: ['daily', 'weekly', 'off'], default: 'weekly' },
          { kind: 'cleanup', value: 'off', allowedValues: ['on', 'off'], default: 'off' },
        ],
      });
    });

    it('stores a change, keeps other kinds on a partial update, and deletes a row set back to the default', async () => {
      const { sut, ctx } = setup();
      const db = ctx.database;
      const { auth, user } = await newPhoneUser(ctx);

      const afterDaily = await sut.updatePreferences(auth, { values: { memory: 'daily' } });
      expect(memoryOf(afterDaily.kinds)).toBe('daily');
      await expect(preferenceRows(db, user.id)).resolves.toEqual([{ kind: 'memory', value: 'daily' }]);
      const reread = await sut.getPreferences(auth);
      expect(memoryOf(reread.kinds)).toBe('daily');
      await expect(sut.getEffectivePreference(user.id, 'memory')).resolves.toBe('daily');

      await sut.updatePreferences(auth, { values: { cleanup: 'on' } });
      await expect(preferenceRows(db, user.id)).resolves.toEqual([
        { kind: 'cleanup', value: 'on' },
        { kind: 'memory', value: 'daily' },
      ]);

      await sut.updatePreferences(auth, { values: { memory: 'weekly' } });
      await expect(preferenceRows(db, user.id)).resolves.toEqual([{ kind: 'cleanup', value: 'on' }]);
      await expect(sut.getEffectivePreference(user.id, 'memory')).resolves.toBe('weekly');
      await expect(sut.getEffectivePreference(user.id, 'cleanup')).resolves.toBe('on');
    });

    it.each([
      ['an unknown kind', { cleanup: 'on', backupFailed: 'off' }],
      ['a value the kind does not allow', { cleanup: 'on', memory: 'sometimes' }],
    ])('rejects %s and changes nothing', async (_label, values) => {
      const { sut, ctx } = setup();
      const db = ctx.database;
      const { auth, user } = await newPhoneUser(ctx);
      await sut.updatePreferences(auth, { values: { memory: 'daily' } });

      await expect(sut.updatePreferences(auth, { values })).rejects.toBeInstanceOf(BadRequestException);
      await expect(preferenceRows(db, user.id)).resolves.toEqual([{ kind: 'memory', value: 'daily' }]);
    });
  });

  describe('isUserEligible', () => {
    const DAY = 24 * 60 * 60 * 1000;

    const withDevice = async (
      ctx: MediumTestContext,
      sut: NotificationSettingsService,
      permission: NotificationDevicePermission,
      daysAgo: number,
    ) => {
      const phone = await newPhoneUser(ctx);
      await sut.checkIn(phone.auth, { platform: NotificationDevicePlatform.Android, permission });
      await ctx.database
        .updateTable('notification_device')
        .set({ lastSeenAt: new Date(Date.now() - daysAgo * DAY) })
        .where('sessionId', '=', phone.session.id)
        .execute();
      return phone;
    };

    it.each([
      ['an allowed device seen today', NotificationDevicePermission.Allowed, 0, true],
      ['a provisional device seen 29 days ago', NotificationDevicePermission.Provisional, 29, true],
      ['only a denied device', NotificationDevicePermission.Denied, 0, false],
      ['an allowed device last seen 31 days ago', NotificationDevicePermission.Allowed, 31, false],
    ])('with %s', async (_label, permission, daysAgo, expected) => {
      const { sut, ctx } = setup();
      const { user } = await withDevice(ctx, sut, permission, daysAgo);
      await expect(sut.isUserEligible(user.id)).resolves.toBe(expected);
    });

    it('is false without any device, and another user’s device does not count', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      await withDevice(ctx, sut, NotificationDevicePermission.Allowed, 0);
      await expect(sut.isUserEligible(user.id)).resolves.toBe(false);
    });

    it('is false once the user signs the phone out', async () => {
      const { sut, ctx } = setup();
      const { user, session } = await withDevice(ctx, sut, NotificationDevicePermission.Allowed, 0);
      await ctx.get(SessionRepository).delete(session.id);
      await expect(sut.isUserEligible(user.id)).resolves.toBe(false);
    });
  });

  describe('per-space settings', () => {
    it('a member sets their own, sees them on their own row, and nobody else’s row carries them', async () => {
      const { ctx, spaces } = setup();
      const db = ctx.database;
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id, faceRecognitionEnabled: false });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Viewer });
      const memberAuth = factory.auth({ user: { id: member.id, email: member.email } });
      const ownerAuth = factory.auth({ user: { id: owner.id, email: owner.email } });

      const muted = await spaces.updateMemberPreferences(memberAuth, space.id, {
        notifyNewAssets: false,
        notifyMutedUntil: new Date('2030-01-01T00:00:00.000Z'),
      });
      expect(muted).toMatchObject({ notifyNewAssets: false, notifyMutedUntil: '2030-01-01T00:00:00.000Z' });

      const row = await db
        .selectFrom('shared_space_member')
        .select(['notifyNewAssets', 'notifyMutedUntil', 'notifiedUpTo'])
        .where('spaceId', '=', space.id)
        .where('userId', '=', member.id)
        .executeTakeFirstOrThrow();
      expect(row).toEqual({
        notifyNewAssets: false,
        notifyMutedUntil: new Date('2030-01-01T00:00:00.000Z'),
        notifiedUpTo: null,
      });

      // Partial: unmuting leaves the on/off switch as it was.
      const unmuted = await spaces.updateMemberPreferences(memberAuth, space.id, { notifyMutedUntil: null });
      expect(unmuted).toMatchObject({ notifyNewAssets: false, notifyMutedUntil: null });

      const asMember = await spaces.getMembers(memberAuth, space.id);
      expect(asMember.find((m) => m.userId === member.id)).toMatchObject({ notifyNewAssets: false });
      expect(asMember.find((m) => m.userId === owner.id)).not.toHaveProperty('notifyNewAssets');

      const asOwner = await spaces.getMembers(ownerAuth, space.id);
      expect(asOwner.find((m) => m.userId === member.id)).not.toHaveProperty('notifyNewAssets');
      expect(asOwner.find((m) => m.userId === member.id)).not.toHaveProperty('notifyMutedUntil');
      expect(asOwner.find((m) => m.userId === owner.id)).toMatchObject({
        notifyNewAssets: true,
        notifyMutedUntil: null,
      });
    });

    it('an owner changing a member’s role through updateMember cannot change their notification settings', async () => {
      const { ctx, spaces } = setup();
      const db = ctx.database;
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id, faceRecognitionEnabled: false });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Viewer });

      const response = await spaces.updateMember(factory.auth({ user: { id: owner.id } }), space.id, member.id, {
        role: SharedSpaceRole.Editor,
        notifyNewAssets: false,
        notifyMutedUntil: new Date('2030-01-01T00:00:00.000Z'),
      } as any);
      expect(response.role).toBe(SharedSpaceRole.Editor);
      expect(response).not.toHaveProperty('notifyNewAssets');

      const row = await db
        .selectFrom('shared_space_member')
        .select(['role', 'notifyNewAssets', 'notifyMutedUntil'])
        .where('spaceId', '=', space.id)
        .where('userId', '=', member.id)
        .executeTakeFirstOrThrow();
      expect(row).toEqual({ role: SharedSpaceRole.Editor, notifyNewAssets: true, notifyMutedUntil: null });
    });
  });
});
