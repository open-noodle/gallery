/*
Private mode: the settings page's "Show" (specs/2026-12-27-private-mode-design.md, "Web": "photos marked by hand with
Show"). It opens a timeline of the caller's own private photos (`TimeBucketDto.isPrivate`), which only the owner's
unlocked session is served. The truth table:

| Who asks (isPrivate=true)                     | gets                    |
| --------------------------------------------- | ----------------------- |
| Owner, unlocked (this session)                | their own private photo |
| Owner, locked session                         | nothing                 |
| Owner, API key                                | nothing                 |
| Partner (unlocked, with partners)             | nothing of the owner's  |
| Album viewer (unlocked, on the shared album)  | nothing of the owner's  |
| Server admin (unlocked, own timeline)         | nothing of the owner's  |

And `onlyOwnPrivateFor` on its own, without `notPrivateFor` beside it, is strict for every viewer kind.
*/
import { Kysely } from 'kysely';
import { AlbumUserRole, AssetStatus, AssetVisibility, TimeBucketSize } from 'src/enum.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { PrivateModeService } from 'src/gallery/services/private-mode.service.js';
import { PROCESSING, onlyOwnPrivateFor, type PrivateViewer } from 'src/gallery/utils/asset-private.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { SessionRepository } from 'src/repositories/session.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory, newUuid } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

const TAKEN = new Date('2024-03-15T12:00:00.000Z');

const seed = async () => {
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetRepository,
      ConfigRepository,
      CryptoRepository,
      DatabaseRepository,
      GalleryAssetRepository,
      GalleryPersonRepository,
      PartnerRepository,
      SessionRepository,
      SharedSpaceRepository,
      SpaceAlbumRepository,
      PrivateModeRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, StorageRepository],
  });

  const { user: owner } = await ctx.newUser();
  const { user: partner } = await ctx.newUser();
  const { user: viewer } = await ctx.newUser();
  const { user: admin } = await ctx.newUser({ isAdmin: true });
  await ctx.newPartner({ sharedById: owner.id, sharedWithId: partner.id, inTimeline: true });

  const labels = new Map<string, string>();
  const newAsset = async (label: string, ownerId: string) => {
    const id = newUuid();
    await ctx.newAsset({ id, ownerId, fileCreatedAt: TAKEN, fileModifiedAt: TAKEN, localDateTime: TAKEN });
    await ctx.newExif({ assetId: id, city: `city-${label}` });
    labels.set(id, label);
    return id;
  };
  const open = await newAsset('open', owner.id);
  const secret = await newAsset('secret', owner.id);
  // Each other actor has a private photo of their own, so "nothing of the owner's" is not "nothing at all".
  const partnerSecret = await newAsset('partnerSecret', partner.id);
  const viewerSecret = await newAsset('viewerSecret', viewer.id);
  const adminSecret = await newAsset('adminSecret', admin.id);
  await ctx.database
    .insertInto('asset_private')
    .values([secret, partnerSecret, viewerSecret, adminSecret].map((assetId) => ({ assetId })))
    .execute();

  const { album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'Shared' }, [open, secret]);
  await ctx.newAlbumUser({ albumId: album.id, userId: viewer.id, role: AlbumUserRole.Viewer });

  const newUnlocked = async (userId: string) => {
    const { session } = await ctx.newSession({ userId });
    await ctx.database
      .insertInto('session_private_unlock')
      .values({ sessionId: session.id, expiresAt: null })
      .execute();
    return session.id;
  };
  const { session: locked } = await ctx.newSession({ userId: owner.id });
  const sessions = {
    ownerUnlocked: await newUnlocked(owner.id),
    ownerLocked: locked.id,
    partnerUnlocked: await newUnlocked(partner.id),
    viewerUnlocked: await newUnlocked(viewer.id),
    adminUnlocked: await newUnlocked(admin.id),
  };
  const auth = (userId: string, sessionId: string, isAdmin = false) =>
    factory.auth({ user: { id: userId, isAdmin }, session: { id: sessionId } });

  return {
    ctx,
    labels,
    owner,
    partner,
    viewer,
    admin,
    albumId: album.id,
    sessions,
    auths: {
      ownerUnlocked: auth(owner.id, sessions.ownerUnlocked),
      ownerLocked: auth(owner.id, sessions.ownerLocked),
      ownerApiKey: factory.auth({ user: { id: owner.id }, apiKey: {} }),
      partnerUnlocked: auth(partner.id, sessions.partnerUnlocked),
      viewerUnlocked: auth(viewer.id, sessions.viewerUnlocked),
      adminUnlocked: auth(admin.id, sessions.adminUnlocked, true),
    },
  };
};

type World = Awaited<ReturnType<typeof seed>>;

const readPrivate = async (world: World, auth: World['auths']['ownerUnlocked'], dto: Record<string, unknown>) => {
  const timeline = world.ctx.getService(TimelineService);
  const request = { bucketSize: TimeBucketSize.Month, isPrivate: true, ...dto };
  const found: string[] = [];
  for (const { timeBucket } of await timeline.getTimeBuckets(auth, request)) {
    const bucket = JSON.parse(await timeline.getTimeBucket(auth, { ...request, timeBucket })) as { id: string[] };
    found.push(...bucket.id);
  }
  return found.map((id) => world.labels.get(id) ?? `unknown:${id}`).toSorted();
};

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

describe('private mode: Show my private photos (TimeBucketDto.isPrivate)', () => {
  it('gives the unlocked owner only their private photos, on their timeline and in their album', async () => {
    const world = await seed();
    const { auths, owner, albumId } = world;

    expect(await readPrivate(world, auths.ownerUnlocked, { userId: owner.id, withPartners: true })).toEqual(['secret']);
    expect(await readPrivate(world, auths.ownerUnlocked, { albumId })).toEqual(['secret']);
    // Control: the same session without the filter sees both, so the filter is what narrows.
    expect(await readPrivate(world, auths.ownerUnlocked, { userId: owner.id, isPrivate: undefined })).toEqual([
      'open',
      'secret',
    ]);
  });

  it('gives the owner nothing on a locked session or an API key', async () => {
    const world = await seed();
    const { auths, owner, albumId } = world;

    for (const auth of [auths.ownerLocked, auths.ownerApiKey]) {
      expect(await readPrivate(world, auth, { userId: owner.id })).toEqual([]);
      expect(await readPrivate(world, auth, { albumId })).toEqual([]);
    }
  });

  it("gives nobody else the owner's private photos, even on their own unlocked session", async () => {
    const world = await seed();
    const { auths, partner, viewer, admin, albumId } = world;

    expect(await readPrivate(world, auths.partnerUnlocked, { userId: partner.id, withPartners: true })).toEqual([
      'partnerSecret',
    ]);
    expect(await readPrivate(world, auths.viewerUnlocked, { albumId })).toEqual([]);
    expect(await readPrivate(world, auths.viewerUnlocked, { userId: viewer.id })).toEqual(['viewerSecret']);
    expect(await readPrivate(world, auths.adminUnlocked, { userId: admin.id })).toEqual(['adminSecret']);
  });

  it('onlyOwnPrivateFor alone is strict for every kind of viewer', async () => {
    const { ctx, labels, owner, partner, sessions } = await seed();
    const read = async (viewer: PrivateViewer | undefined) => {
      const rows = await ctx.database
        .selectFrom('asset')
        .select('asset.id')
        .where((eb) => onlyOwnPrivateFor(eb as never, viewer))
        .execute();
      return rows
        .map(({ id }) => labels.get(id))
        .filter((label) => label !== undefined)
        .toSorted();
    };

    expect(await read({ userId: owner.id, sessionId: sessions.ownerUnlocked })).toEqual(['secret']);
    expect(await read({ userId: owner.id, sessionId: sessions.ownerLocked })).toEqual([]);
    expect(await read({ userId: partner.id, sessionId: sessions.partnerUnlocked })).toEqual(['partnerSecret']);
    expect(await read(undefined)).toEqual([]);
    expect(await read(PROCESSING)).toEqual([]);
    expect(await read({ userId: owner.id, workflowAssetIds: labels.keys().toArray() })).toEqual([]);
  });
});

/*
The share notices: `GET /private-mode/albums/{id}` counts the caller's own private photos in an album they can read.

| Who asks                                  | gets                                  |
| ----------------------------------------- | ------------------------------------- |
| Owner, unlocked or locked session         | their own private photos in the album |
| Owner, API key                            | refused                               |
| Album viewer with a private photo in it   | only their own                        |
| Server admin, not a member                | refused (no AlbumRead)                |
Not counted: a trashed private photo, a Live Photo's video half, another member's private photo.
*/
describe('private mode: the private count of an album (share notices)', () => {
  it('counts only the caller’s own private photos, for a login session that can read the album', async () => {
    const { ctx, auths, owner, viewer, albumId } = await seed();
    const service = ctx.getService(PrivateModeService);

    // The viewer adds a private photo of their own; a trashed private photo and a private video half of the owner's
    // are in the album too, and none of them count for the owner.
    const viewerInAlbum = newUuid();
    await ctx.newAsset({ id: viewerInAlbum, ownerId: viewer.id, fileCreatedAt: TAKEN, localDateTime: TAKEN });
    const trashed = newUuid();
    await ctx.newAsset({ id: trashed, ownerId: owner.id, deletedAt: new Date(), status: AssetStatus.Trashed });
    const videoHalf = newUuid();
    await ctx.newAsset({ id: videoHalf, ownerId: owner.id, visibility: AssetVisibility.Hidden });
    await ctx.database
      .insertInto('asset_private')
      .values([viewerInAlbum, trashed, videoHalf].map((assetId) => ({ assetId })))
      .execute();
    await ctx.database
      .insertInto('album_asset')
      .values([viewerInAlbum, trashed, videoHalf].map((assetId) => ({ albumId, assetId })))
      .execute();

    expect(await service.getAlbumPrivateCount(auths.ownerUnlocked, albumId)).toEqual({ privateCount: 1 });
    expect(await service.getAlbumPrivateCount(auths.ownerLocked, albumId)).toEqual({ privateCount: 1 });
    expect(await service.getAlbumPrivateCount(auths.viewerUnlocked, albumId)).toEqual({ privateCount: 1 });
  });

  it('refuses an API key and a user who cannot read the album', async () => {
    const { ctx, auths, albumId } = await seed();
    const service = ctx.getService(PrivateModeService);

    await expect(service.getAlbumPrivateCount(auths.ownerApiKey, albumId)).rejects.toThrow('Only a login session');
    await expect(service.getAlbumPrivateCount(auths.adminUnlocked, albumId)).rejects.toThrow();
    await expect(service.getAlbumPrivateCount(auths.partnerUnlocked, albumId)).rejects.toThrow();
  });
});
