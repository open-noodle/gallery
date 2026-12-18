/**
New photos in a space and space invites, end to end (specs/2026-12-14-mobile-notifications-design.md, slice 2): the
real SharedSpaceService and SpaceNotificationService over the real repositories and database, read back through
upstream's NotificationService the way the web bell and the phones read them. Only the queue, the socket and the
event bus are mocked; the queued job is run by calling its handler.
*/
import { Kysely, sql } from 'kysely';
import {
  AssetVisibility,
  JobName,
  NotificationDevicePermission,
  NotificationDevicePlatform,
  NotificationType,
  SharedSpaceRole,
} from 'src/enum.js';
import { NotificationSettingsRepository } from 'src/gallery/repositories/notification-settings.repository.js';
import { SpaceNotificationRepository } from 'src/gallery/repositories/space-notification.repository.js';
import { SpaceNotificationService } from 'src/gallery/services/space-notification.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LibraryRepository } from 'src/repositories/library.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { NotificationRepository } from 'src/repositories/notification.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { WebsocketRepository } from 'src/repositories/websocket.repository.js';
import { DB } from 'src/schema/index.js';
import { NotificationService } from 'src/services/notification.service.js';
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
  const { sut, ctx } = newMediumService(SpaceNotificationService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      LibraryRepository,
      NotificationRepository,
      NotificationSettingsRepository,
      PartnerRepository,
      SharedSpaceRepository,
      SpaceNotificationRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [
      ResourceRepository,
      EventRepository,
      JobRepository,
      LoggingRepository,
      StorageRepository,
      WebsocketRepository,
    ],
  });
  ctx.getMock(JobRepository).queue.mockResolvedValue(void 0);
  ctx.getMock(JobRepository).queueAll.mockResolvedValue(void 0);
  ctx.getMock(EventRepository).emit.mockResolvedValue(void 0);
  return {
    sut,
    ctx,
    spaces: ctx.getService(SharedSpaceService),
    notifications: ctx.getService(NotificationService),
  };
};

type Ctx = ReturnType<typeof setup>['ctx'];
type Person = { id: string; email: string; name: string };

const authOf = (user: Person) => factory.auth({ user: { id: user.id, email: user.email, name: user.name } });

/** A user, with a phone that checked in with notifications allowed unless `phone` is false. */
const newPerson = async (ctx: MediumTestContext, name: string, { phone = true } = {}): Promise<Person> => {
  const { user } = await ctx.newUser({ name });
  if (phone) {
    const { session } = await ctx.newSession({ userId: user.id });
    await ctx
      .get(NotificationSettingsRepository)
      .checkIn(session.id as string, NotificationDevicePlatform.Ios, NotificationDevicePermission.Allowed);
  }
  return { id: user.id, email: user.email, name: user.name };
};

/** Anna owns the space; Bob and Carol are editors; Dave is a viewer. Everyone has a phone. */
const newWorld = async (ctx: Ctx) => {
  const anna = await newPerson(ctx, 'Anna');
  const bob = await newPerson(ctx, 'Bob');
  const carol = await newPerson(ctx, 'Carol');
  const dave = await newPerson(ctx, 'Dave');
  const { space } = await ctx.newSharedSpace({ name: 'Family', createdById: anna.id, faceRecognitionEnabled: false });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: anna.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: bob.id, role: SharedSpaceRole.Editor });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: carol.id, role: SharedSpaceRole.Editor });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: dave.id, role: SharedSpaceRole.Viewer });
  // Everyone joined an hour ago, so what follows is new to them.
  await ctx.database
    .updateTable('shared_space_member')
    .set({ joinedAt: sql`now() - interval '1 hour'` } as any)
    .where('spaceId', '=', space.id)
    .execute();
  return { anna, bob, carol, dave, spaceId: space.id };
};

const newAssets = async (ctx: Ctx, owner: Person, count: number) => {
  const ids: string[] = [];
  for (let i = 0; i < count; i++) {
    const { asset } = await ctx.newAsset({ ownerId: owner.id });
    ids.push(asset.id);
  }
  return ids;
};

const unread = (notifications: NotificationService, user: Person) =>
  notifications.search(authOf(user), { unread: true, type: NotificationType.Custom });

const allRows = (ctx: Ctx, user: Person) =>
  ctx.database.selectFrom('notification').selectAll().where('userId', '=', user.id).orderBy('createdAt').execute();

const galleryOf = (row: { data?: unknown }) => (row.data as { gallery: Record<string, any> }).gallery;

const queuedSpaces = (ctx: Ctx) => {
  const job = ctx.getMock(JobRepository);
  return [...job.queue.mock.calls.map(([item]) => item), ...job.queueAll.mock.calls.flatMap(([items]) => items)]
    .filter((item) => item.name === JobName.SpaceNewAssetsNotify)
    .map((item) => (item.data as { spaceId: string }).spaceId);
};

/** Moves the space's additions so far back in time, so a later step is unambiguously newer. */
const ageAdditionsByAMinute = (ctx: Ctx, spaceId: string) =>
  ctx.database
    .updateTable('shared_space_asset')
    .set({ addedAt: sql`"addedAt" - interval '1 minute'` } as any)
    .where('spaceId', '=', spaceId)
    .execute();

describe('space notifications (medium)', () => {
  it('end to end: an add becomes one row per other member, readable in the bell, and opening the space reads it', async () => {
    const { sut, ctx, spaces, notifications } = setup();
    const { anna, bob, carol, dave, spaceId } = await newWorld(ctx);
    const assetIds = await newAssets(ctx, bob, 3);

    await spaces.addAssets(authOf(bob), spaceId, { assetIds });
    expect(queuedSpaces(ctx)).toEqual([spaceId]);
    await sut.handleSpaceNewAssets({ spaceId });

    // The adder hears nothing about their own photos.
    await expect(unread(notifications, bob)).resolves.toEqual([]);

    for (const member of [anna, carol, dave]) {
      const rows = await unread(notifications, member);
      expect(rows).toHaveLength(1);
      expect(rows[0]).toMatchObject({ type: NotificationType.Custom, title: 'Bob added 3 photos to Family' });
      expect(rows[0].data).toEqual({
        gallery: {
          v: 1,
          kind: 'spaceNewAssets',
          spaceId,
          spaceName: 'Family',
          actorIds: [bob.id],
          actorNames: ['Bob'],
          actorCount: 1,
          count: 3,
        },
      });
      expect(ctx.getMock(WebsocketRepository).clientSend).toHaveBeenCalledWith(
        'on_notification',
        member.id,
        expect.objectContaining({ id: rows[0].id }),
      );
    }

    // Opening the space on any device reads the row everywhere; the row stays.
    await spaces.markSpaceViewed(authOf(carol), spaceId);
    await expect(unread(notifications, carol)).resolves.toEqual([]);
    const [carolRow] = await allRows(ctx, carol);
    expect(carolRow.readAt).not.toBeNull();
    await expect(unread(notifications, anna)).resolves.toHaveLength(1);

    // A second pass with nothing new writes nothing more.
    await sut.handleSpaceNewAssets({ spaceId });
    expect(await allRows(ctx, anna)).toHaveLength(1);
  });

  it('counts only what was added since the watermark, and never edits an earlier row', async () => {
    const { sut, ctx, spaces, notifications } = setup();
    const { anna, bob, spaceId } = await newWorld(ctx);

    await spaces.addAssets(authOf(bob), spaceId, { assetIds: await newAssets(ctx, bob, 2) });
    await sut.handleSpaceNewAssets({ spaceId });
    const [first] = await allRows(ctx, anna);
    expect(galleryOf(first).count).toBe(2);

    await spaces.addAssets(authOf(bob), spaceId, { assetIds: await newAssets(ctx, bob, 1) });
    await sut.handleSpaceNewAssets({ spaceId });

    const rows = await allRows(ctx, anna);
    expect(rows.map((row) => galleryOf(row).count)).toEqual([2, 1]);
    expect(rows[0]).toEqual(first);
    await expect(unread(notifications, anna)).resolves.toHaveLength(2);
  });

  it('writes nothing for a member who looked at the space after the photos were added', async () => {
    const { sut, ctx, spaces } = setup();
    const { anna, bob, spaceId } = await newWorld(ctx);

    await spaces.addAssets(authOf(bob), spaceId, { assetIds: await newAssets(ctx, bob, 2) });
    await ageAdditionsByAMinute(ctx, spaceId);
    await spaces.markSpaceViewed(authOf(anna), spaceId);
    await sut.handleSpaceNewAssets({ spaceId });

    await expect(allRows(ctx, anna)).resolves.toEqual([]);
  });

  it('sums two adds within the debounce into one row naming both people, newest first', async () => {
    const { sut, ctx, spaces, notifications } = setup();
    const { dave, bob, carol, spaceId } = await newWorld(ctx);

    await spaces.addAssets(authOf(bob), spaceId, { assetIds: await newAssets(ctx, bob, 2) });
    await ageAdditionsByAMinute(ctx, spaceId);
    await spaces.addAssets(authOf(carol), spaceId, { assetIds: await newAssets(ctx, carol, 3) });
    expect(queuedSpaces(ctx)).toEqual([spaceId, spaceId]);
    await sut.handleSpaceNewAssets({ spaceId });

    const rows = await unread(notifications, dave);
    expect(rows).toHaveLength(1);
    expect(rows[0].title).toBe('Carol and 1 other added 5 photos to Family');
    expect(galleryOf(rows[0])).toMatchObject({
      actorIds: [carol.id, bob.id],
      actorNames: ['Carol', 'Bob'],
      actorCount: 2,
      count: 5,
    });
  });

  it('counts the photos of a linked album, and photos added to it later, but not trashed ones', async () => {
    const { sut, ctx, spaces, notifications } = setup();
    const { dave, bob, spaceId } = await newWorld(ctx);
    const [kept, trashed] = await newAssets(ctx, bob, 2);
    const { album } = await ctx.newAlbum({ ownerId: bob.id, albumName: 'Summer' }, [kept, trashed]);

    await spaces.linkAlbum(authOf(bob), spaceId, album.id);
    expect(queuedSpaces(ctx)).toEqual([spaceId]);
    await ctx.database.updateTable('asset').set({ deletedAt: new Date() }).where('id', '=', trashed).execute();
    await sut.handleSpaceNewAssets({ spaceId });

    let rows = await unread(notifications, dave);
    expect(rows).toHaveLength(1);
    expect(galleryOf(rows[0])).toMatchObject({ actorIds: [bob.id], count: 1 });

    // Later added to the linked album: counted, with the album's owner as the actor.
    await spaces.markSpaceViewed(authOf(dave), spaceId);
    await ctx.database
      .updateTable('shared_space_member')
      .set({ lastViewedAt: sql`now() - interval '1 second'` } as any)
      .where('userId', '=', dave.id)
      .execute();
    const [later] = await newAssets(ctx, bob, 1);
    await ctx.newAlbumAsset({ albumId: album.id, assetId: later });
    await sut.handleSpaceNewAssets({ spaceId });

    rows = await unread(notifications, dave);
    expect(rows).toHaveLength(1);
    expect(galleryOf(rows[0])).toMatchObject({ actorIds: [bob.id], count: 1 });
  });

  it('never notifies about a library scan into a library-linked space', async () => {
    const { sut, ctx, notifications } = setup();
    const { anna, dave, spaceId } = await newWorld(ctx);
    const { library } = await ctx.newLibrary({ ownerId: anna.id });
    await ctx.newSharedSpaceLibrary({ spaceId, libraryId: library.id, addedById: anna.id });

    // What a scan does: new assets in the library, nothing queued.
    await ctx.newAsset({ ownerId: anna.id, libraryId: library.id });
    await ctx.newAsset({ ownerId: anna.id, libraryId: library.id });
    expect(queuedSpaces(ctx)).toEqual([]);

    // Even if another add fires the space's job, the library arm is not counted.
    await sut.handleSpaceNewAssets({ spaceId });
    await expect(unread(notifications, dave)).resolves.toEqual([]);
  });

  it('does not count hidden or locked photos', async () => {
    const { sut, ctx, notifications } = setup();
    const { dave, bob, spaceId } = await newWorld(ctx);
    const { asset: hidden } = await ctx.newAsset({ ownerId: bob.id, visibility: AssetVisibility.Hidden });
    const { asset: locked } = await ctx.newAsset({ ownerId: bob.id, visibility: AssetVisibility.Locked });
    await ctx.newSharedSpaceAsset({ spaceId, assetId: hidden.id, addedById: bob.id });
    await ctx.newSharedSpaceAsset({ spaceId, assetId: locked.id, addedById: bob.id });

    await sut.handleSpaceNewAssets({ spaceId });

    await expect(unread(notifications, dave)).resolves.toEqual([]);
  });

  it('gives a member removed between the add and the job nothing', async () => {
    const { sut, ctx, spaces, notifications } = setup();
    const { anna, bob, dave, spaceId } = await newWorld(ctx);

    await spaces.addAssets(authOf(bob), spaceId, { assetIds: await newAssets(ctx, bob, 1) });
    await spaces.removeMember(authOf(anna), spaceId, dave.id);
    await sut.handleSpaceNewAssets({ spaceId });

    await expect(allRows(ctx, dave)).resolves.toEqual([]);
    await expect(unread(notifications, anna)).resolves.toHaveLength(1);
  });

  it('marks a removed or leaving member’s unread rows about the space read, and keeps them', async () => {
    const { sut, ctx, spaces, notifications } = setup();
    const { anna, bob, carol, dave, spaceId } = await newWorld(ctx);
    await spaces.addAssets(authOf(bob), spaceId, { assetIds: await newAssets(ctx, bob, 1) });
    await sut.handleSpaceNewAssets({ spaceId });

    await spaces.removeMember(authOf(anna), spaceId, dave.id);
    await spaces.removeMember(authOf(carol), spaceId, carol.id);

    for (const member of [dave, carol]) {
      await expect(unread(notifications, member)).resolves.toEqual([]);
      const rows = await allRows(ctx, member);
      expect(rows).toHaveLength(1);
      expect(rows[0].readAt).not.toBeNull();
    }
    await expect(unread(notifications, anna)).resolves.toHaveLength(1);
  });

  it('marks every member’s unread rows about a deleted space read, and leaves other spaces’ rows alone', async () => {
    const { sut, ctx, spaces, notifications } = setup();
    const { anna, bob, dave, spaceId } = await newWorld(ctx);
    const { space: other } = await ctx.newSharedSpace({ name: 'Other', createdById: bob.id });
    await ctx.newSharedSpaceMember({ spaceId: other.id, userId: bob.id, role: SharedSpaceRole.Owner });
    await ctx.newSharedSpaceMember({ spaceId: other.id, userId: dave.id, role: SharedSpaceRole.Viewer });
    await ctx.database
      .updateTable('shared_space_member')
      .set({ joinedAt: sql`now() - interval '1 hour'` } as any)
      .where('spaceId', '=', other.id)
      .execute();

    await spaces.addAssets(authOf(bob), spaceId, { assetIds: await newAssets(ctx, bob, 1) });
    await spaces.addAssets(authOf(bob), other.id, { assetIds: await newAssets(ctx, bob, 1) });
    await sut.handleSpaceNewAssets({ spaceId });
    await sut.handleSpaceNewAssets({ spaceId: other.id });

    await spaces.remove(authOf(anna), spaceId);

    await expect(unread(notifications, anna)).resolves.toEqual([]);
    expect(await allRows(ctx, anna)).toHaveLength(1);
    const daveUnread = await unread(notifications, dave);
    expect(daveUnread.map((row) => galleryOf(row).spaceId)).toEqual([other.id]);
  });

  it('notifies an invitee with a phone and the kind on, and nobody else', async () => {
    const { ctx, spaces, notifications } = setup();
    const { anna, bob, spaceId } = await newWorld(ctx);
    const erin = await newPerson(ctx, 'Erin');
    const frank = await newPerson(ctx, 'Frank', { phone: false });
    const gina = await newPerson(ctx, 'Gina');
    await ctx
      .get(NotificationSettingsRepository)
      .updatePreferences(gina.id, [{ kind: 'spaceInvite', value: 'off' }], []);

    await spaces.addMember(authOf(anna), spaceId, { userId: erin.id });
    await spaces.addMember(authOf(anna), spaceId, { userId: frank.id });
    await spaces.addMember(authOf(anna), spaceId, { userId: gina.id, role: SharedSpaceRole.Editor });

    const rows = await unread(notifications, erin);
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({ type: NotificationType.Custom, title: 'Anna invited you to Family' });
    expect(rows[0].data).toEqual({
      gallery: { v: 1, kind: 'spaceInvite', spaceId, spaceName: 'Family', inviterId: anna.id, inviterName: 'Anna' },
    });
    expect(ctx.getMock(WebsocketRepository).clientSend).toHaveBeenCalledWith(
      'on_notification',
      erin.id,
      expect.objectContaining({ id: rows[0].id }),
    );
    for (const nobody of [frank, gina, anna, bob]) {
      await expect(allRows(ctx, nobody)).resolves.toEqual([]);
    }

    // Opening the space reads the invite too.
    await spaces.markSpaceViewed(authOf(erin), spaceId);
    await expect(unread(notifications, erin)).resolves.toEqual([]);
  });
});
