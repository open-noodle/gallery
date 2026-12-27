/**
One library, two logins (specs/2026-12-27-library-logins-design.md): what a login may do to the library and to its
owner's account, with the real AuthService, services and database.

Actors: the owner (an administrator), a login by session and by API key, a login that is an administrator itself, an
ordinary account, and a login whose owner is deleted. Every operation signs in through `AuthService.authenticate` with
the route's own metadata, exactly as AuthGuard does. The expectations are the table below, not LOGIN_SCOPES; the rows of
the owner's account are compared before and after every operation; and the grid is snapshotted.

Mutation-checked: with `enterLibrary` returning the owner on every route, 32 of these fail (unlocking is
refused separately).
*/
import { hash } from 'bcrypt';
import { Kysely, sql } from 'kysely';
import { randomBytes } from 'node:crypto';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { AssetVisibility, NotificationType, Permission, SyncRequestType, UserMetadataKey } from 'src/enum.js';
import { LibraryLoginRepository } from 'src/gallery/repositories/library-login.repository.js';
import { LibraryLoginService } from 'src/gallery/services/library-login.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { ApiKeyRepository } from 'src/repositories/api-key.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { NotificationRepository } from 'src/repositories/notification.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SessionRepository } from 'src/repositories/session.repository.js';
import { SharedLinkRepository } from 'src/repositories/shared-link.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { WebsocketRepository } from 'src/repositories/websocket.repository.js';
import { DB } from 'src/schema/index.js';
import { AlbumService } from 'src/services/album.service.js';
import { ApiKeyService } from 'src/services/api-key.service.js';
import { AssetService } from 'src/services/asset.service.js';
import { AuthService } from 'src/services/auth.service.js';
import { NotificationService } from 'src/services/notification.service.js';
import { SessionService } from 'src/services/session.service.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { UserService } from 'src/services/user.service.js';
import { SyncTestContext, newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;
beforeAll(async () => {
  database = await getKyselyDB();
});

const PASSWORD = 'owner-password';
const LOGIN_PASSWORD = 'login-password';
const PIN = '123456';

const setup = async () => {
  const { sut: auth, ctx } = newMediumService(AuthService, {
    database,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumUserRepository,
      ApiKeyRepository,
      AssetRepository,
      ConfigRepository,
      CryptoRepository,
      DatabaseRepository,
      LibraryLoginRepository,
      NotificationRepository,
      PersonRepository,
      SessionRepository,
      SharedLinkRepository,
      SharedSpaceRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [
      EventRepository,
      JobRepository,
      LoggingRepository,
      ResourceRepository,
      StorageRepository,
      WebsocketRepository,
    ],
  });
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  ctx.getMock(JobRepository).queue.mockResolvedValue(void 0);
  ctx.getMock(JobRepository).queueAll.mockResolvedValue(void 0);
  ctx.getMock(ResourceRepository).send.mockReturnValue(void 0);
  ctx.getMock(WebsocketRepository).clientSend.mockReturnValue(void 0);

  const password = await hash(PASSWORD, 4);
  const loginPassword = await hash(LOGIN_PASSWORD, 4);
  const pinCode = await hash(PIN, 4);
  const { user: owner } = await ctx.newUser({ isAdmin: true, password, pinCode, name: 'Owner' });
  const { user: login } = await ctx.newUser({ password: loginPassword, name: 'Login' });
  const { user: adminLogin } = await ctx.newUser({ isAdmin: true, password: loginPassword });
  const { user: other } = await ctx.newUser({ password: loginPassword });
  const { user: deletedOwner } = await ctx.newUser({ deletedAt: new Date() });
  const { user: orphan } = await ctx.newUser({ password: loginPassword });
  const logins = ctx.get(LibraryLoginRepository);
  for (const id of [login.id, adminLogin.id]) {
    await logins.create(id, owner.id);
  }
  await logins.create(orphan.id, deletedOwner.id);

  const session = async (userId: string) => {
    const token = randomBytes(16).toString('hex');
    const hashed = ctx.get(CryptoRepository).hashSha256(token);
    await ctx.newSession({ userId, token: hashed, pinExpiresAt: new Date(Date.now() + 600_000) });
    return { 'x-immich-user-token': token };
  };
  const secret = randomBytes(16).toString('hex');
  await ctx.get(ApiKeyRepository).create({
    userId: login.id,
    name: 'key',
    permissions: [Permission.All],
    key: ctx.get(CryptoRepository).hashSha256(secret),
  });

  const actors = {
    owner: await session(owner.id),
    'login (session)': await session(login.id),
    'login (API key)': { 'x-api-key': secret },
    'login that is an administrator': await session(adminLogin.id),
    'other account': await session(other.id),
    'login of a deleted owner': await session(orphan.id),
  };
  const headers = { 'x-gallery-app': '99.0.0' };
  /** What AuthGuard does for a route. */
  const enter = (actor: keyof typeof actors, permission?: Permission | false, admin = false): Promise<AuthDto> =>
    auth.authenticate({
      headers: { ...headers, ...actors[actor] },
      queryParams: {},
      metadata: { adminRoute: admin, sharedLinkRoute: false, permission, uri: '/test' },
    });

  return { ctx, auth, enter, actors, owner, login, adminLogin, other, orphan };
};

type World = Awaited<ReturnType<typeof setup>>;
type Actor = keyof World['actors'];
const LOGINS: Actor[] = ['login (session)', 'login (API key)', 'login that is an administrator'];

/** Everything that makes up the owner's account: sign-in data, sessions, keys, settings, notifications. */
const accountOf = async (userId: string) => {
  const { rows } = await sql<{ account: unknown }>`select jsonb_build_object(
    'user', (select to_jsonb(u) - 'quotaUsageInBytes' - 'updatedAt' - 'updateId' from "user" u where id = ${userId}),
    'sessions', (select jsonb_agg(to_jsonb(s) - 'updatedAt' - 'updateId' - 'appVersion' - 'deviceOS' - 'deviceType' order by s.id) from session s where "userId" = ${userId}),
    'keys', (select jsonb_agg(to_jsonb(k) order by k.id) from api_key k where "userId" = ${userId}),
    'metadata', (select jsonb_agg(to_jsonb(m) order by m.key) from user_metadata m where "userId" = ${userId}),
    'notifications', (select jsonb_agg(to_jsonb(n) order by n.id) from notification n where "userId" = ${userId})
  ) as account`.execute(database);
  return rows[0].account;
};

const service = (world: World) => world.ctx.getService(LibraryLoginService);

describe('library logins', () => {
  // `admin`: which actors pass an administrator route. Their own rights decide, never the owner's.
  it('opens administrator routes by the rights of the login itself', async () => {
    const world = await setup();
    const passes: Record<Actor, boolean> = {
      owner: true,
      'login (session)': false,
      'login (API key)': false,
      'login that is an administrator': true,
      'other account': false,
      'login of a deleted owner': false,
    };
    const ids = Object.fromEntries(
      await Promise.all(
        (Object.keys(passes) as Actor[]).map(async (actor) => {
          const auth = await world.enter(actor, Permission.AdminUserUpdate, true).catch(() => {});
          return [actor, auth?.user.id];
        }),
      ),
    );
    expect(ids).toEqual({
      owner: world.owner.id,
      'login (session)': undefined,
      'login (API key)': undefined,
      'login that is an administrator': world.adminLogin.id,
      'other account': undefined,
      'login of a deleted owner': undefined,
    });
  });

  it('works in the library of the owner, and only while the owner exists', async () => {
    const world = await setup();
    const grid: Record<string, string> = {};
    const names = Object.fromEntries(
      Object.entries({ ...world }).flatMap(([name, value]) =>
        value && typeof value === 'object' && 'email' in value ? [[(value as { id: string }).id, name]] : [],
      ),
    );
    for (const actor of Object.keys(world.actors) as Actor[]) {
      for (const permission of [Permission.AssetRead, Permission.UserRead, Permission.PartnerCreate, undefined]) {
        const auth = await world.enter(actor, permission).catch((error: Error) => error);
        const answer =
          auth instanceof Error
            ? auth.message
            : `${names[auth.user.id]}, admin: ${auth.user.isAdmin}, elevated: ${!!auth.session?.hasElevatedPermission}`;
        grid[`${actor} | ${permission ?? 'no permission'}`] = answer;
      }
    }
    expect(grid).toMatchSnapshot();
  });

  describe.each(LOGINS)('%s: the account of the owner', (actor) => {
    // operation: what the route does, with the permission it names.
    const operations: Record<string, (world: World) => Promise<unknown>> = {
      'change password with the password of the owner': async ({ auth, enter }) =>
        auth.changePassword(await enter(actor, Permission.AuthChangePassword), {
          password: PASSWORD,
          newPassword: 'new-password',
          invalidateSessions: true,
        }),
      'change own password': async ({ auth, enter }) =>
        auth.changePassword(await enter(actor, Permission.AuthChangePassword), {
          password: LOGIN_PASSWORD,
          newPassword: 'new-password',
          invalidateSessions: true,
        }),
      'set a PIN code': async ({ auth, enter }) =>
        auth.setupPinCode(await enter(actor, Permission.PinCodeCreate), { pinCode: '654321' }),
      'reset the PIN code of the owner': async ({ auth, enter }) =>
        auth.resetPinCode(await enter(actor, Permission.PinCodeDelete), { password: PASSWORD }),
      'unlock with the PIN code of the owner': async ({ auth, enter }) =>
        auth.unlockSession(await enter(actor), { pinCode: PIN }),
      'create an API key': async ({ ctx, enter }) =>
        ctx.getService(ApiKeyService).create(await enter(actor, Permission.ApiKeyCreate), {
          name: 'new',
          permissions: [Permission.All],
        }),
      'sign out every session': async ({ ctx, enter }) =>
        ctx.getService(SessionService).deleteAll(await enter(actor, Permission.SessionDelete)),
      'change name and email': async ({ ctx, enter }) =>
        ctx.getService(UserService).updateMe(await enter(actor, Permission.UserUpdate), { name: 'Changed' }),
      'change preferences': async ({ ctx, enter }) =>
        ctx.getService(UserService).updateMyPreferences(await enter(actor, Permission.UserPreferenceUpdate), {
          memories: { enabled: false },
        }),
      'mark notifications read': async ({ ctx, enter, owner }) => {
        const [{ id }] = await database
          .selectFrom('notification')
          .select('id')
          .where('userId', '=', owner.id)
          .execute();
        return ctx.getService(NotificationService).updateAll(await enter(actor, Permission.NotificationUpdate), {
          ids: [id],
          readAt: new Date(),
        });
      },
    };
    const refused = new Set([
      'change password with the password of the owner',
      'reset the PIN code of the owner',
      'unlock with the PIN code of the owner',
      'mark notifications read',
    ]);

    it.each(Object.keys(operations))('%s', async (name) => {
      const world = await setup();
      await world.ctx
        .get(NotificationRepository)
        .create({ userId: world.owner.id, title: 'For the owner', type: NotificationType.SystemMessage });
      await world.ctx
        .get(UserRepository)
        .upsertMetadata(world.owner.id, { key: UserMetadataKey.Onboarding, value: { isOnboarded: true } });
      const before = await accountOf(world.owner.id);

      const result = await operations[name](world)
        .then(() => 'done')
        .catch(() => 'refused');

      expect(result).toBe(refused.has(name) ? 'refused' : 'done');
      expect(await accountOf(world.owner.id)).toEqual(before);
    });

    it('lists only its own sessions, keys and notifications, and reports itself without the rights of the owner', async () => {
      const { ctx, enter, owner, login, adminLogin } = await setup();
      const self = actor === 'login that is an administrator' ? adminLogin : login;
      await ctx
        .get(NotificationRepository)
        .create({ userId: owner.id, title: 'For the owner', type: NotificationType.SystemMessage });

      const sessions = await ctx.getService(SessionService).getAll(await enter(actor, Permission.SessionRead));
      const ownSessions = await ctx.get(SessionRepository).getByUserId(self.id);
      expect(sessions.map(({ id }) => id).sort()).toEqual(ownSessions.map(({ id }) => id).sort());
      const notifications = ctx.getService(NotificationService);
      expect(await notifications.search(await enter(actor, Permission.NotificationRead), {})).toEqual([]);

      const me = await ctx.getService(UserService).getMe(await enter(actor, Permission.UserRead));
      expect(me).toMatchObject({ id: owner.id, name: self.name, email: self.email, isAdmin: self.isAdmin });
    });
  });

  it('signs in under the id of the library, which the phone apps compare with their own', async () => {
    const { auth, owner, login } = await setup();
    const details = { clientIp: '', deviceOS: '', deviceType: '', isSecure: false, appVersion: null };
    const response = await auth.login({ email: login.email, password: LOGIN_PASSWORD }, details);
    expect(response).toMatchObject({ userId: owner.id, userEmail: login.email, isAdmin: false });
  });

  describe('locked photos', () => {
    it('stay with the owner, whatever PIN code the session was unlocked with', async () => {
      const { ctx, enter, owner } = await setup();
      const { asset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Locked });
      await ctx.newExif({ assetId: asset.id, city: 'Secret' });
      const timeline = ctx.getService(TimelineService);
      const assets = ctx.getService(AssetService);

      const read = async (actor: Actor) => {
        const auth = await enter(actor, Permission.AssetRead);
        const buckets = await timeline
          .getTimeBuckets(auth, { visibility: AssetVisibility.Locked })
          .then(() => true)
          .catch(() => false);
        const detail = await assets
          .get(auth, asset.id)
          .then(() => true)
          .catch(() => false);
        const unlock = await assets
          .updateAll(auth, { ids: [asset.id], visibility: AssetVisibility.Timeline })
          .then(() => true)
          .catch(() => false);
        return { buckets, detail, unlock };
      };

      for (const actor of LOGINS) {
        expect(await read(actor), actor).toEqual({ buckets: false, detail: false, unlock: false });
      }
      expect(await read('owner')).toEqual({ buckets: true, detail: true, unlock: true });
    });

    it('cannot be made by a login', async () => {
      const { ctx, enter, owner } = await setup();
      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      const auth = await enter('login (session)', Permission.AssetUpdate);
      const update = { ids: [asset.id], visibility: AssetVisibility.Locked };
      await expect(ctx.getService(AssetService).updateAll(auth, update)).rejects.toThrow('locked folder');
      const row = await ctx.get(AssetRepository).getById(asset.id);
      expect(row?.visibility).toBe(AssetVisibility.Timeline);
    });

    it('reach a phone of a login without content', async () => {
      const { ctx: world, enter, owner, login } = await setup();
      const { asset } = await world.newAsset({
        ownerId: owner.id,
        visibility: AssetVisibility.Locked,
        originalFileName: 'secret.jpg',
      });
      await world.newExif({ assetId: asset.id, city: 'Secret' });
      const { asset: open } = await world.newAsset({ ownerId: owner.id, originalFileName: 'open.jpg' });
      await world.newExif({ assetId: open.id, city: 'Open' });

      const sync = new SyncTestContext(database);
      const types = [SyncRequestType.AuthUsersV2, SyncRequestType.AssetsV2, SyncRequestType.AssetExifsV1];
      const streamOf = async (actor: Actor) => {
        const rows = await sync.syncStream(await enter(actor, Permission.SyncStream), types);
        return JSON.stringify(rows);
      };

      const forLogin = await streamOf('login (session)');
      expect(forLogin).toContain('open.jpg');
      expect(forLogin).toContain('"city":"Open"');
      expect(forLogin).not.toMatch(/secret/i);
      expect(forLogin).toContain(login.email);
      expect(forLogin).not.toContain(owner.email);
      expect(await streamOf('owner')).toMatch(/secret\.jpg.*Secret/);
    });
  });

  describe('the library', () => {
    it('is the owner’s: a login edits, deletes and shares in it', async () => {
      const { ctx, enter, owner, other } = await setup();
      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      await ctx.newExif({ assetId: asset.id, city: 'Open' });

      const album = await ctx
        .getService(AlbumService)
        .create(await enter('login (session)', Permission.AlbumCreate), { albumName: 'Ours', assetIds: [asset.id] });
      expect(album.albumUsers.find(({ role }) => role === 'owner')?.user.id).toBe(owner.id);

      await ctx.getService(AssetService).deleteAll(await enter('login (API key)', Permission.AssetDelete), {
        ids: [asset.id],
      });
      const row = await ctx.get(AssetRepository).getById(asset.id);
      expect(row?.deletedAt).not.toBeNull();

      const stranger = await enter('other account', Permission.AssetDelete);
      expect(stranger.user.id).toBe(other.id);
      await expect(ctx.getService(AssetService).deleteAll(stranger, { ids: [asset.id] })).rejects.toThrow();
    });

    it('tells the people who work in it who added a photo, and nobody else', async () => {
      const { ctx, enter, owner, login, other } = await setup();
      const { asset: byLogin } = await ctx.newAsset({ ownerId: owner.id });
      const { asset: byOwner } = await ctx.newAsset({ ownerId: owner.id });
      for (const { id } of [byLogin, byOwner]) {
        await ctx.newExif({ assetId: id, city: 'Open' });
      }
      const logins = ctx.get(LibraryLoginRepository);
      await logins.setAddedBy(byLogin.id, login.id);
      await logins.setAddedBy(byOwner.id, owner.id);
      const { album } = await ctx.newAlbum({ ownerId: owner.id }, [byLogin.id, byOwner.id]);
      await ctx.newAlbumUser({ albumId: album.id, userId: other.id });

      const addedBy = async (actor: Actor) => {
        const response = await ctx.getService(AssetService).get(await enter(actor, Permission.AssetRead), byLogin.id);
        return (response as { addedBy?: { name: string } }).addedBy?.name;
      };
      const filtered = async (actor: Actor, userId: string, albumId?: string) => {
        const auth = await enter(actor, Permission.AssetRead);
        const buckets = await ctx.getService(TimelineService).getTimeBuckets(auth, { addedById: userId, albumId });
        return buckets.reduce((sum, { count }) => sum + count, 0);
      };

      expect(await addedBy('owner')).toBe('Login');
      expect(await addedBy('login (session)')).toBe('Login');
      expect(await addedBy('other account')).toBeUndefined();
      expect(await filtered('owner', login.id)).toBe(1);
      expect(await filtered('login (session)', owner.id)).toBe(1);
      expect(await filtered('other account', login.id, album.id)).toBe(0);
    });
  });

  describe('setting up a login', () => {
    it('signs the account out, and records what the owner added until then', async () => {
      const world = await setup();
      const { ctx, other } = world;
      const { user: fresh } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: fresh.id });

      await service(world).create({ userId: other.id, ownerId: fresh.id });
      await expect(ctx.get(SessionRepository).getByUserId(other.id)).resolves.toEqual([]);
      await expect(ctx.get(LibraryLoginRepository).getAddedBy(asset.id)).resolves.toMatchObject({ id: fresh.id });

      await service(world).delete(other.id);
      await expect(ctx.get(LibraryLoginRepository).getOwner(other.id)).resolves.toBeUndefined();
      await expect(service(world).delete(other.id)).rejects.toThrow('its own library');
    });

    it('refuses chains, second libraries and accounts with photos', async () => {
      const world = await setup();
      const { ctx, owner, login, other } = world;
      const { user: withPhotos } = await ctx.newUser();
      await ctx.newAsset({ ownerId: withPhotos.id, deletedAt: new Date() });

      const create = (userId: string, ownerId: string) => service(world).create({ userId, ownerId });
      await expect(create(other.id, other.id)).rejects.toThrow('its own library');
      await expect(create(login.id, other.id)).rejects.toThrow('already works in another');
      await expect(create(owner.id, other.id)).rejects.toThrow('Other accounts work');
      await expect(create(other.id, login.id)).rejects.toThrow('The owner works in another');
      await expect(create(withPhotos.id, owner.id)).rejects.toThrow('photos of its own');
      const rows = await ctx.get(LibraryLoginRepository).getPeople(owner.id);
      expect(rows).toHaveLength(3);
    });
  });
});
