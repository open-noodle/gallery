import { RequestMethod } from '@nestjs/common';
import { METHOD_METADATA, PATH_METADATA } from '@nestjs/common/constants';
import { Reflector } from '@nestjs/core';
import { PassThrough } from 'node:stream';
import { controllers } from 'src/controllers/index.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { AssetVisibility, Permission } from 'src/enum.js';
import {
  LOGIN_SCOPES,
  enterLibrary,
  isOwnerOnlyEvent,
  refuseLocking,
  resolveAddedBy,
  tailorSync,
  tailorSyncItem,
} from 'src/gallery/utils/library-login.js';
import { getAuthenticatedOptions } from 'src/middleware/auth.guard.js';
import { factory } from 'test/small.factory.js';

const owner = { id: 'owner', quotaSizeInBytes: 100, quotaUsageInBytes: 40 };
const repository = { getOwner: () => Promise.resolve(owner) } as never;
const none = { getOwner: () => Promise.resolve() } as never;
const login = factory.auth({ user: { id: 'login', isAdmin: false }, session: { hasElevatedPermission: true } });

const reflector = new Reflector();
const enter = (auth: AuthDto, permission?: Permission | false, adminRoute = false, repo = repository) =>
  enterLibrary(repo, auth, { adminRoute, permission });

const getRoutes = () => {
  const routes = [];
  for (const controller of controllers) {
    const prefix = reflector.get<string>(PATH_METADATA, controller) ?? '';
    for (const name of Object.getOwnPropertyNames(controller.prototype)) {
      const handler = (controller.prototype as unknown as Record<string, () => void>)[name];
      if (typeof handler !== 'function') {
        continue;
      }
      const method = reflector.get<RequestMethod | undefined>(METHOD_METADATA, handler);
      const options = getAuthenticatedOptions(reflector, [handler, controller]);
      if (method === undefined || !options || options.public) {
        continue;
      }
      const suffix = reflector.get<string | undefined>(PATH_METADATA, handler);
      const path = [prefix, suffix].filter((part) => part && part !== '/').join('/');
      routes.push({ route: `${RequestMethod[method]} ${path}`, options });
    }
  }
  return routes;
};

describe('library logins', () => {
  // Every signed-in route and whose account a login uses on it. A new route shows up here as a snapshot diff: check that
  // `library` cannot reach the owner's account, sign-in data or administrator rights, then accept with `-u`.
  it('classifies every route', async () => {
    const grid: Record<string, string[]> = { admin: [], library: [], login: [], refused: [] };
    for (const { route, options } of getRoutes()) {
      const metadata = { adminRoute: options.admin, permission: options.permission };
      const entered = await enterLibrary(repository, login, metadata).catch(() => {});
      const scope = entered ? (entered.user.id === 'owner' ? 'library' : 'login') : 'refused';
      grid[options.admin ? 'admin' : scope].push(route);
      if (options.admin) {
        expect(entered?.user.id, route).toBe('login');
      }
    }
    for (const routes of Object.values(grid)) {
      routes.sort();
    }
    expect(grid).toMatchSnapshot();
  });

  // Written by hand, not derived from LOGIN_SCOPES: these must never act as the owner.
  it.each([
    /^\w+ (admin|auth|oauth|passkeys|sessions|api-keys|notifications|users)(\/|$)/,
    /^(POST|PUT|PATCH|DELETE) (partners|cluster-groups|workflows)(\/|$)/,
    /^\w+ (system-config|system-metadata|jobs|queues|libraries|storage-migration|classification)(\/|$)/,
  ])('never acts as the owner on %s', async (pattern) => {
    const routes = getRoutes().filter(({ route }) => pattern.test(route));
    expect(routes.length).toBeGreaterThan(0);
    for (const { route, options } of routes) {
      const metadata = { adminRoute: options.admin, permission: options.permission };
      const entered = await enterLibrary(repository, login, metadata).catch(() => {});
      expect(entered?.user.id ?? 'refused', route).not.toBe('owner');
    }
  });

  describe('enterLibrary', () => {
    it('leaves an account that works in its own library alone', async () => {
      await expect(enter(login, Permission.AssetRead, false, none)).resolves.toBe(login);
    });

    it('takes only the id and the quota from the owner, never the rights', async () => {
      const { user, libraryLogin, session } = await enter(login, Permission.AssetRead);
      expect(user).toEqual({ ...login.user, ...owner });
      expect(user.isAdmin).toBe(false);
      expect(libraryLogin).toEqual({ login: login.user, owner });
      expect(session?.hasElevatedPermission).toBe(false);
    });

    it('stays the login without a permission, on admin routes and for the account itself', async () => {
      for (const [permission, admin] of [
        [undefined, false],
        [false, false],
        [Permission.All, false],
        [Permission.JobCreate, true],
        [Permission.UserRead, false],
      ] as const) {
        const { user, session } = await enter(login, permission, admin);
        expect(user.id).toBe('login');
        expect(session?.hasElevatedPermission).toBe(false);
      }
    });

    it('refuses what only the owner may do', async () => {
      await expect(enter(login, Permission.PartnerCreate)).rejects.toThrow('Only the owner of this library');
    });

    it('never touches a shared link', async () => {
      const link = { ...login, sharedLink: { id: 'link' } } as AuthDto;
      await expect(enter(link, Permission.AssetRead)).resolves.toBe(link);
    });

    it('classifies every permission', () => {
      expect(Object.keys(LOGIN_SCOPES).sort()).toEqual(Object.values(Permission).sort());
    });
  });

  it('refuses a login that locks a photo, and nobody else', async () => {
    const entered = await enterLibrary(repository, login, { adminRoute: false, permission: Permission.AssetUpdate });
    expect(() => refuseLocking(entered, AssetVisibility.Locked)).toThrow('locked folder');
    expect(() => refuseLocking(entered, AssetVisibility.Archive)).not.toThrow();
    expect(() => refuseLocking(login, AssetVisibility.Locked)).not.toThrow();
  });

  describe('resolveAddedBy', () => {
    const people = { getPeople: () => Promise.resolve([{ id: 'owner' }, { id: 'login' }]) } as never;

    it('records the login, or another account of the same library', async () => {
      const entered = await enterLibrary(repository, login, { adminRoute: false, permission: Permission.AssetUpload });
      await expect(resolveAddedBy(people, entered)).resolves.toBe('login');
      await expect(resolveAddedBy(people, entered, 'owner')).resolves.toBe('owner');
      await expect(resolveAddedBy(people, entered, 'stranger')).rejects.toThrow('addedById');
      await expect(resolveAddedBy(people, { ...entered, sharedLink: {} } as AuthDto, 'owner')).resolves.toBeUndefined();
    });
  });

  describe('sync', () => {
    const asset = { id: 'locked', visibility: AssetVisibility.Locked, checksum: 'sum', originalFileName: 'secret.jpg' };

    it('fits the rows to the login', async () => {
      const response = new PassThrough();
      const auth = await enterLibrary(repository, login, { adminRoute: false, permission: Permission.SyncStream });
      const locked = { getLockedAssetIds: () => Promise.resolve(new Set(['locked'])) } as never;
      await tailorSync(locked, auth, response, {} as never);
      const send = (type: string, data: object) => tailorSyncItem(response, { type, data })?.data;

      expect(send('AuthUserV2', { id: 'login', isAdmin: false, hasProfileImage: true })).toEqual({
        ...owner,
        isAdmin: false,
        hasProfileImage: false,
      });
      expect(send('UserMetadataV1', { userId: 'login', key: 'preferences' })).toEqual({
        userId: 'owner',
        key: 'preferences',
      });
      expect(send('AssetV2', { ...asset, thumbhash: 'hash' })).toMatchObject({
        id: 'locked',
        visibility: AssetVisibility.Locked,
        originalFileName: '',
        thumbhash: null,
        localDateTime: null,
      });
      expect(send('AssetExifV1', { assetId: 'locked', city: 'Paris' })).toBeUndefined();
      expect(send('AssetFaceDeleteV1', { assetFaceId: 'face' })).toEqual({ assetFaceId: 'face' });
      expect(send('AssetExifV1', { assetId: 'other' })).toEqual({ assetId: 'other' });
    });

    it('leaves every other stream alone', async () => {
      const response = new PassThrough();
      await tailorSync({} as never, login, response, {} as never);
      const item = { type: 'AssetV2', data: asset };
      expect(tailorSyncItem(response, item)).toBe(item);
    });
  });

  it('keeps notifications and locked photos from the sockets of a login', () => {
    expect(isOwnerOnlyEvent('on_notification', [{}])).toBe(true);
    expect(isOwnerOnlyEvent('on_asset_update', [{ visibility: AssetVisibility.Locked }])).toBe(true);
    expect(isOwnerOnlyEvent('AssetUploadReadyV2', [{ asset: { visibility: AssetVisibility.Locked } }])).toBe(true);
    expect(isOwnerOnlyEvent('on_asset_update', [{ visibility: AssetVisibility.Timeline }])).toBe(false);
    expect(isOwnerOnlyEvent('on_asset_stack_update', [])).toBe(false);
  });
});
