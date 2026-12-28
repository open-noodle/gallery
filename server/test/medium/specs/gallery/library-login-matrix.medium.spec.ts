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
import {
  AlbumUserRole,
  AssetVisibility,
  NotificationType,
  Permission,
  SyncRequestType,
  UserMetadataKey,
} from 'src/enum.js';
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
import { EventRepository, type ArgOf } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { NotificationRepository } from 'src/repositories/notification.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SessionRepository } from 'src/repositories/session.repository.js';
import { SharedLinkRepository } from 'src/repositories/shared-link.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserGroupRepository } from 'src/repositories/user-group.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { WebsocketRepository } from 'src/repositories/websocket.repository.js';
import { DB } from 'src/schema/index.js';
import { AlbumService } from 'src/services/album.service.js';
import { ApiKeyService } from 'src/services/api-key.service.js';
import { AssetService } from 'src/services/asset.service.js';
import { AuthService } from 'src/services/auth.service.js';
import { NotificationService } from 'src/services/notification.service.js';
import { PartnerService } from 'src/services/partner.service.js';
import { SessionService } from 'src/services/session.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { UserAdminService } from 'src/services/user-admin.service.js';
import { UserGroupService } from 'src/services/user-group.service.js';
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
      PartnerRepository,
      PersonRepository,
      SessionRepository,
      SharedLinkRepository,
      SharedSpaceRepository,
      SystemMetadataRepository,
      UserGroupRepository,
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

/** In how many albums, spaces and partnerships someone else put this account. */
const sharesOf = async (userId: string) => {
  const { rows } = await sql<{ count: number }>`select (
    (select count(*) from album_user where "userId" = ${userId}) +
    (select count(*) from shared_space_member where "userId" = ${userId}) +
    (select count(*) from partner where "sharedWithId" = ${userId}))::int as count`.execute(database);
  return rows[0].count;
};

const service = (world: World) => world.ctx.getService(LibraryLoginService);

const sessionsOf = (world: World, userId: string) => world.ctx.get(SessionRepository).getByUserId(userId);

/** The events of UserAdminService reach the handler, as they do in the server. */
const administer = (world: World) => {
  world.ctx.getMock(EventRepository).emit.mockImplementation(async (event, ...args) => {
    if (event === 'UserTrash') {
      await service(world).onUserTrash(args[0] as ArgOf<'UserTrash'>);
    }
  });
  return world.ctx.getService(UserAdminService);
};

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

  // Nobody reaches a login by sharing with it: every way to add a person refuses one, whoever asks. "login" is the target
  // that must be refused; "stranger" is an ordinary account and must be added.
  describe('sharing with someone who works in another library', () => {
    const REFUSAL = 'share with its owner instead';
    type Share = (world: World, actor: Actor, targetId: string) => Promise<unknown>;
    const ways: Record<string, Share> = {
      'a new album': async ({ ctx, enter }, actor, userId) =>
        ctx.getService(AlbumService).create(await enter(actor, Permission.AlbumCreate), {
          albumName: 'Party',
          albumUsers: [{ userId, role: AlbumUserRole.Editor }],
        }),
      'an album': async ({ ctx, enter }, actor, userId) => {
        const auth = await enter(actor, Permission.AlbumUserCreate);
        const { album } = await ctx.newAlbum({ ownerId: auth.user.id });
        return ctx
          .getService(AlbumService)
          .addUsers(auth, album.id, { albumUsers: [{ userId, role: AlbumUserRole.Viewer }] });
      },
      'a space': async ({ ctx, enter }, actor, userId) => {
        const auth = await enter(actor, Permission.SharedSpaceMemberCreate);
        const { id } = await ctx.getService(SharedSpaceService).create(auth, { name: 'Family' });
        return ctx.getService(SharedSpaceService).addMember(auth, id, { userId });
      },
      partner: async ({ ctx, enter }, actor, sharedWithId) =>
        ctx.getService(PartnerService).create(await enter(actor, Permission.PartnerCreate), { sharedWithId }),
    };

    it.each(Object.keys(ways))('refuses a login and adds anyone else: %s', async (way) => {
      const world = await setup();
      const { ctx, login, adminLogin } = world;
      const { user: stranger } = await ctx.newUser();
      for (const actor of ['other account', 'owner', 'login (session)'] as Actor[]) {
        // A login may share as the owner would, except make a partner.
        const mayShare = way !== 'partner' || actor !== 'login (session)';
        for (const { id } of [login, adminLogin]) {
          await expect(ways[way](world, actor, id), actor).rejects.toThrow(
            mayShare ? REFUSAL : 'Only the owner of this library',
          );
          expect(await sharesOf(id), actor).toBe(0);
        }
      }
      await ways[way](world, 'other account', stranger.id);
      expect(await sharesOf(stranger.id)).toBe(1);
      await ways[way](world, 'other account', world.owner.id);
      const ownShares = await sharesOf(world.owner.id);
      expect(ownShares).toBeGreaterThan(0);
    });

    it('adds nobody when one of several is a login', async () => {
      const { ctx, enter, login, other } = await setup();
      const { user: stranger } = await ctx.newUser();
      const { album } = await ctx.newAlbum({ ownerId: other.id });
      const albumUsers = [stranger, login].map(({ id }) => ({ userId: id, role: AlbumUserRole.Viewer }));
      const auth = await enter('other account', Permission.AlbumUserCreate);
      await expect(ctx.getService(AlbumService).addUsers(auth, album.id, { albumUsers })).rejects.toThrow(REFUSAL);
      expect(await sharesOf(stranger.id)).toBe(0);
    });

    it('keeps what was shared before, and offers logins to nobody', async () => {
      const world = await setup();
      const { ctx, enter, owner, login, adminLogin, other } = world;
      const { user: joining } = await ctx.newUser();
      const { user: stranger } = await ctx.newUser();
      const { album } = await ctx.newAlbum({ ownerId: other.id });
      await ctx.newAlbumUser({ albumId: album.id, userId: joining.id });
      const auth = await enter('other account', Permission.UserRead);
      const groups = ctx.getService(UserGroupService);
      const group = await groups.create(auth, { name: 'Family' });
      await groups.setMembers(auth, group.id, { userIds: [joining.id, stranger.id] });
      const listed = async () => {
        const users = await ctx.getService(UserService).search(auth);
        return users.map(({ id }) => id);
      };
      const members = async () => {
        const { members } = await groups.get(auth, group.id);
        return members.map(({ userId }) => userId);
      };
      expect(await listed()).toContain(joining.id);
      expect(await members()).toHaveLength(2);

      await service(world).create({ userId: joining.id, ownerId: owner.id });
      const users = await listed();
      expect(users).toEqual(expect.arrayContaining([owner.id, other.id, stranger.id]));
      for (const { id } of [login, adminLogin, joining]) {
        expect(users).not.toContain(id);
      }
      expect(await members()).toEqual([stranger.id]);
      // An older client sends the whole list again, with the member it already had.
      const albumUsers = [joining, stranger].map(({ id }) => ({ userId: id, role: AlbumUserRole.Viewer }));
      await ctx.getService(AlbumService).addUsers(auth, album.id, { albumUsers });
      expect(await sharesOf(joining.id)).toBe(1);

      await service(world).delete(joining.id);
      expect(await listed()).toContain(joining.id);
      expect(await members()).toHaveLength(2);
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
      await expect(create(withPhotos.id, owner.id)).rejects.toMatchObject({
        message: expect.stringContaining('photos of its own'),
        response: { reason: 'has-photos' },
      });
      const rows = await ctx.get(LibraryLoginRepository).getPeople(owner.id);
      expect(rows).toHaveLength(3);
    });
  });

  describe('deleting the owner', () => {
    it.each([
      ['the normal delete', {}],
      ['a forced delete', { force: true }],
    ])('returns its logins to their own libraries and signs them out: %s', async (_, dto) => {
      const world = await setup();
      const { ctx, enter, owner, login, adminLogin, other } = world;
      const { user: otherOwner } = await ctx.newUser();
      const { user: otherLogin } = await ctx.newUser();
      await ctx.get(LibraryLoginRepository).create(otherLogin.id, otherOwner.id);
      await ctx.newSession({ userId: otherLogin.id });
      const sessions = [...(await sessionsOf(world, login.id)), ...(await sessionsOf(world, adminLogin.id))];
      expect(sessions).toHaveLength(2);

      await administer(world).delete(await enter('login that is an administrator'), owner.id, dto);

      for (const actor of ['login (session)', 'login that is an administrator'] as Actor[]) {
        await expect(enter(actor, Permission.AssetRead), actor).rejects.toThrow('Invalid user token');
      }
      for (const { id } of [login, adminLogin]) {
        expect(await sessionsOf(world, id)).toEqual([]);
      }
      for (const { id } of sessions) {
        expect(ctx.getMock(EventRepository).emit).toHaveBeenCalledWith('SessionDelete', { sessionId: id });
      }
      expect(await ctx.get(LibraryLoginRepository).getLogins([login.id, adminLogin.id])).toEqual([]);

      // Nobody else is touched.
      expect(await ctx.get(LibraryLoginRepository).getOwner(otherLogin.id)).toMatchObject({ id: otherOwner.id });
      expect(await sessionsOf(world, otherLogin.id)).toHaveLength(1);
      expect(await sessionsOf(world, other.id)).toHaveLength(1);
    });

    it('restoring the owner connects nobody; an administrator adds the login again, by the usual rules', async () => {
      const world = await setup();
      const { ctx, auth, enter, owner, login, adminLogin } = world;
      const logins = ctx.get(LibraryLoginRepository);
      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      await logins.setAddedBy(asset.id, login.id);
      const details = { clientIp: '', deviceOS: '', deviceType: '', isSecure: false, appVersion: null };
      const signIn = () => auth.login({ email: login.email, password: LOGIN_PASSWORD }, details);
      const join = (userId: string) => service(world).create({ userId, ownerId: owner.id });

      const admin = await enter('login that is an administrator');
      await administer(world).delete(admin, owner.id, {});
      expect(await signIn()).toMatchObject({ userId: login.id });
      await expect(join(login.id)).rejects.toThrow('User not found');

      await administer(world).restore(admin, owner.id);
      expect(await signIn()).toMatchObject({ userId: login.id });
      expect(await logins.getAddedBy(asset.id)).toMatchObject({ id: login.id });
      expect(await ctx.get(AssetRepository).getById(asset.id)).toMatchObject({ ownerId: owner.id });

      await join(login.id);
      expect(await sessionsOf(world, login.id)).toEqual([]);
      expect(await signIn()).toMatchObject({ userId: owner.id });

      // It uploaded to its own library meanwhile.
      await ctx.newAsset({ ownerId: adminLogin.id });
      await expect(join(adminLogin.id)).rejects.toThrow('photos of its own');
    });
  });
});
