import { BadRequestException, ForbiddenException, UnauthorizedException } from '@nestjs/common';
import { DateTime } from 'luxon';
import { Readable } from 'node:stream';
import { DiskStorageBackend } from 'src/backends/disk-storage.backend.js';
import { SALT_ROUNDS } from 'src/constants.js';
import { UserAdmin } from 'src/database.js';
import { AuthDto, SignUpDto } from 'src/dtos/auth.dto.js';
import { AuthChallengeType, AuthType, JobName, Permission, SystemMetadataKey } from 'src/enum.js';
import { storageBackends } from 'src/gallery/utils/storage-backends.js';
import { getRelativeProfileImagePath } from 'src/gallery/utils/storage-keys.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { Resource } from 'src/resource-paths.js';
import { AuthService } from 'src/services/auth.service.js';
import type { UserMetadataItem } from 'src/types.js';
import { ApiKeyFactory } from 'test/factories/api-key.factory.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { OAuthProfileFactory } from 'test/factories/oauth-profile.factory.js';
import { SessionFactory } from 'test/factories/session.factory.js';
import { UserFactory } from 'test/factories/user.factory.js';
import { sharedLinkStub } from 'test/fixtures/shared-link.stub.js';
import { systemConfigStub } from 'test/fixtures/system-config.stub.js';
import { userStub } from 'test/fixtures/user.stub.js';
import { factory, newUuid } from 'test/small.factory.js';
import { ServiceMocks, expectResourceEvents, newTestService } from 'test/utils.js';

vi.mock('node:fs', async (importOriginal) => {
  const original = await importOriginal<typeof import('node:fs')>();
  return {
    ...original,
    createReadStream: vi.fn().mockReturnValue(Readable.from(Buffer.from('fake-image-data'))),
  };
});

const email = 'test@immich.com';
const loginDetails = {
  isSecure: true,
  clientIp: '127.0.0.1',
  deviceOS: '',
  deviceType: '',
  appVersion: null,
};

const dto = {
  email,
  password: 'password',
};

describe(AuthService.name, () => {
  let sut: AuthService;
  let mocks: ServiceMocks;

  beforeAll(() => {
    (storageBackends as any).diskBackend = new DiskStorageBackend('/data', {} as StorageRepository);
  });

  beforeEach(() => {
    ({ sut, mocks } = newTestService(AuthService));

    mocks.oauth.authorize.mockResolvedValue({ url: 'http://test', state: 'state', codeVerifier: 'codeVerifier' });
    mocks.oauth.getLogoutEndpoint.mockResolvedValue('http://end-session-endpoint');
  });

  it('should be defined', () => {
    expect(sut).toBeDefined();
  });

  describe('login', () => {
    it('should throw an error if password login is disabled', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.disabled);

      await expect(sut.login(dto, loginDetails)).rejects.toBeInstanceOf(UnauthorizedException);
    });

    it('should check the user exists', async () => {
      mocks.user.getByEmail.mockResolvedValue(void 0);

      await expect(sut.login(dto, loginDetails)).rejects.toBeInstanceOf(UnauthorizedException);

      expect(mocks.user.getByEmail).toHaveBeenCalledTimes(1);
    });

    it('should check the user has a password', async () => {
      mocks.user.getByEmail.mockResolvedValue({} as UserAdmin);

      await expect(sut.login(dto, loginDetails)).rejects.toBeInstanceOf(UnauthorizedException);

      expect(mocks.user.getByEmail).toHaveBeenCalledTimes(1);
    });

    it('should successfully log the user in', async () => {
      const user = UserFactory.create({ password: 'immich_password' });
      const session = SessionFactory.create();
      mocks.user.getByEmail.mockResolvedValue(user);
      mocks.session.create.mockResolvedValue(session);

      await expect(sut.login(dto, loginDetails)).resolves.toEqual({
        accessToken: 'cmFuZG9tLWJ5dGVz',
        userId: user.id,
        userEmail: user.email,
        name: user.name,
        profileImagePath: user.profileImagePath,
        isAdmin: user.isAdmin,
        isOnboarded: false,
        shouldChangePassword: user.shouldChangePassword,
      });

      expect(mocks.user.getByEmail).toHaveBeenCalledTimes(1);
    });
  });

  describe('changePassword', () => {
    it('should change the password', async () => {
      const user = UserFactory.create();
      const auth = AuthFactory.create(user);
      const dto = { password: 'old-password', newPassword: 'new-password' };

      mocks.user.getForChangePassword.mockResolvedValue({ id: user.id, password: 'hash-password' });
      mocks.user.update.mockResolvedValue(user);

      await sut.changePassword(auth, dto);

      expect(mocks.user.getForChangePassword).toHaveBeenCalledWith(user.id);
      expect(mocks.crypto.compareBcrypt).toHaveBeenCalledWith('old-password', 'hash-password');
      expect(mocks.event.emit).toHaveBeenCalledWith('AuthChangePassword', {
        userId: user.id,
        currentSessionId: auth.session?.id,
        shouldLogoutSessions: undefined,
      });
    });

    it('should clear shouldChangePassword', async () => {
      const user = UserFactory.create();
      const auth = AuthFactory.create(user);
      const dto = { password: 'old-password', newPassword: 'new-password' };

      mocks.user.getForChangePassword.mockResolvedValue({ id: user.id, password: 'hash-password' });
      mocks.user.update.mockResolvedValue(user);

      await sut.changePassword(auth, dto);

      expect(mocks.user.update).toHaveBeenCalledWith(user.id, {
        password: 'new-password (hashed)',
        shouldChangePassword: false,
      });
    });

    it('should throw when password does not match existing password', async () => {
      const user = UserFactory.create();
      const auth = AuthFactory.create(user);
      const dto = { password: 'old-password', newPassword: 'new-password' };

      mocks.crypto.compareBcrypt.mockReturnValue(false);

      mocks.user.getForChangePassword.mockResolvedValue({ id: user.id, password: 'hash-password' });

      await expect(sut.changePassword(auth, dto)).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should throw when user does not have a password', async () => {
      const user = UserFactory.create();
      const auth = AuthFactory.create(user);
      const dto = { password: 'old-password', newPassword: 'new-password' };

      mocks.user.getForChangePassword.mockResolvedValue({ id: user.id, password: '' });

      await expect(sut.changePassword(auth, dto)).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should tell the user about the changed account and the removed sessions', async () => {
      const user = UserFactory.create();
      mocks.user.getForChangePassword.mockResolvedValue({ id: user.id, password: 'hash-password' });
      mocks.user.update.mockResolvedValue(user);

      await sut.changePassword(AuthFactory.create(user), { password: 'old-password', newPassword: 'new-password' });

      expectResourceEvents(mocks, { userIds: [user.id], changed: [Resource.myUser(), Resource.sessions()] });
    });

    it('should change the password and logout other sessions', async () => {
      const user = UserFactory.create();
      const auth = AuthFactory.create(user);
      const dto = { password: 'old-password', newPassword: 'new-password', invalidateSessions: true };

      mocks.user.getForChangePassword.mockResolvedValue({ id: user.id, password: 'hash-password' });
      mocks.user.update.mockResolvedValue(user);

      await sut.changePassword(auth, dto);

      expect(mocks.user.getForChangePassword).toHaveBeenCalledWith(user.id);
      expect(mocks.crypto.compareBcrypt).toHaveBeenCalledWith('old-password', 'hash-password');
      expect(mocks.event.emit).toHaveBeenCalledWith('AuthChangePassword', {
        userId: user.id,
        invalidateSessions: true,
        currentSessionId: auth.session?.id,
      });
    });
  });

  describe('logout', () => {
    it('should return the end session endpoint', async () => {
      const auth = AuthFactory.create();

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.enabled);

      await expect(sut.logout(auth, AuthType.OAuth)).resolves.toEqual({
        successful: true,
        redirectUri: 'http://end-session-endpoint/',
      });
    });

    it('should include the id token hint for OAuth sessions', async () => {
      const auth = AuthFactory.from().session().build();

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.enabled);
      mocks.session.get.mockResolvedValue({
        id: auth.session!.id,
        expiresAt: null,
        oauthBearerToken: 'id-token',
        pinExpiresAt: null,
      });
      mocks.session.delete.mockResolvedValue();

      await expect(sut.logout(auth, AuthType.OAuth)).resolves.toEqual({
        successful: true,
        redirectUri: 'http://end-session-endpoint/?id_token_hint=id-token',
      });
    });

    it('should return the custom end session endpoint if provided', async () => {
      const auth = AuthFactory.create();

      mocks.systemMetadata.get.mockResolvedValue({
        oauth: { enabled: true, endSessionEndpoint: 'http://custom-logout-url' },
      });

      await expect(sut.logout(auth, AuthType.OAuth)).resolves.toEqual({
        successful: true,
        redirectUri: 'http://custom-logout-url/',
      });
    });

    it('should return the auto-discovered end session endpoint if custom endpoint is not provided', async () => {
      const auth = AuthFactory.create();

      mocks.systemMetadata.get.mockResolvedValue({
        oauth: { enabled: true, endSessionEndpoint: '' },
      });

      await expect(sut.logout(auth, AuthType.OAuth)).resolves.toEqual({
        successful: true,
        redirectUri: 'http://end-session-endpoint/',
      });
    });

    it('should return the default redirect', async () => {
      const auth = AuthFactory.create();

      await expect(sut.logout(auth, AuthType.Password)).resolves.toEqual({
        successful: true,
        redirectUri: '/auth/login?autoLaunch=0',
      });
    });

    it('should delete the access token', async () => {
      const auth = { user: { id: '123' }, session: { id: 'token123' } } as AuthDto;
      mocks.session.get.mockResolvedValue({
        id: auth.session!.id,
        expiresAt: null,
        oauthBearerToken: null,
        pinExpiresAt: null,
      });
      mocks.session.delete.mockResolvedValue();

      await expect(sut.logout(auth, AuthType.Password)).resolves.toEqual({
        successful: true,
        redirectUri: '/auth/login?autoLaunch=0',
      });

      expect(mocks.session.delete).toHaveBeenCalledWith('token123');
      expect(mocks.event.emit).toHaveBeenCalledWith('SessionDelete', { sessionId: 'token123' });
    });

    it('should return the default redirect if auth type is OAUTH but oauth is not enabled', async () => {
      const auth = { user: { id: '123' } } as AuthDto;

      await expect(sut.logout(auth, AuthType.OAuth)).resolves.toEqual({
        successful: true,
        redirectUri: '/auth/login?autoLaunch=0',
      });
    });
  });

  describe('backchannelLogout', () => {
    const dto = { logout_token: 'fake-jwt-token' };

    it('should throw a Bad Request Exception if OAuth is not enabled', async () => {
      await expect(sut.backchannelLogout(dto)).rejects.toBeInstanceOf(BadRequestException);
      await expect(sut.backchannelLogout(dto)).rejects.toThrow(
        'Received backchannel logout request but OAuth is not enabled',
      );
    });

    it('should throw a Bad Request Exception if the logout token validation fails', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.oauth.validateLogoutToken.mockRejectedValue(new Error('Token validation failed'));

      await expect(sut.backchannelLogout(dto)).rejects.toBeInstanceOf(BadRequestException);
      await expect(sut.backchannelLogout(dto)).rejects.toThrow('Error backchannel logout: token validation failed');
    });

    it('should throw a Bad Request Exception if there are no claims in the logout token', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.oauth.validateLogoutToken.mockResolvedValue(null);

      await expect(sut.backchannelLogout(dto)).rejects.toBeInstanceOf(BadRequestException);
      await expect(sut.backchannelLogout(dto)).rejects.toThrow('Invalid logout token: no claims found');
    });

    it('should throw a Bad Request Exception if there is neither the sub nor the sid claim', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.oauth.validateLogoutToken.mockResolvedValue({ sub: '', sid: '' });

      await expect(sut.backchannelLogout(dto)).rejects.toBeInstanceOf(BadRequestException);
      await expect(sut.backchannelLogout(dto)).rejects.toThrow(
        'Invalid logout token: it must contain either a sub or a sid claim',
      );
    });

    it('should invalidate the OAuth session(s) if the logout token is valid', async () => {
      const claims = { sub: 'fake-sub', sid: 'fake-sid' };
      const deletedSessionIds: string[] = ['fake-session-1', 'fake-session-2'];

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.oauth.validateLogoutToken.mockResolvedValue(claims);
      mocks.session.invalidateOAuth.mockResolvedValue(deletedSessionIds);
      mocks.event.emit.mockResolvedValue(void 0);
      mocks.event.emit.mockResolvedValue(void 0);

      await sut.backchannelLogout(dto);

      expect(mocks.session.invalidateOAuth).toHaveBeenCalledWith({
        oauthSid: claims.sid,
        oauthId: claims.sub,
      });

      expect(mocks.event.emit).toHaveBeenCalledWith('SessionDelete', { sessionId: 'fake-session-1' });
      expect(mocks.event.emit).toHaveBeenCalledWith('SessionDelete', { sessionId: 'fake-session-2' });
    });
  });

  describe('adminSignUp', () => {
    const dto: SignUpDto = { email: 'test@immich.com', password: 'password', name: 'immich admin' };

    it('should sign up the admin', async () => {
      mocks.user.create.mockResolvedValue({
        ...userStub.admin,
        ...dto,
        id: 'admin',
        name: 'immich admin',
        createdAt: new Date('2021-01-01'),
        metadata: [] as UserMetadataItem[],
      } as UserAdmin);

      await expect(sut.adminSignUp(dto)).resolves.toMatchObject({
        avatarColor: expect.any(String),
        id: 'admin',
        createdAt: new Date('2021-01-01'),
        email: 'test@immich.com',
        name: 'immich admin',
      });

      expect(mocks.user.create).toHaveBeenCalled();
      expect(mocks.systemMetadata.set).toHaveBeenCalledWith(SystemMetadataKey.Setup, { isComplete: true });
    });
  });

  const authenticateAs = (headers: Record<string, string>) => {
    const authUser = factory.authUser();
    mocks.apiKey.getKey.mockResolvedValue({
      ...factory.authApiKey({ permissions: [Permission.All] }),
      user: authUser,
    });
    return sut.authenticate({
      headers: { 'x-api-key': 'my_api_key', ...headers },
      queryParams: {},
      metadata: { adminRoute: false, sharedLinkRoute: false, uri: 'test' },
    });
  };

  describe('authenticate - client class', () => {
    it('should mark a stock or third-party client', async () => {
      await expect(authenticateAs({ 'user-agent': 'immich-android/3.3.3' })).resolves.toMatchObject({
        stockClient: true,
      });
    });

    it('should not mark a Gallery client', async () => {
      const auth = await authenticateAs({ 'x-gallery-app': '5.4.0' });
      expect(auth.stockClient).toBeUndefined();
    });
  });

  describe('validate - socket connections', () => {
    it('should throw when token is not provided', async () => {
      await expect(
        sut.authenticate({
          headers: {},
          queryParams: {},
          metadata: { adminRoute: false, sharedLinkRoute: false, uri: 'test', method: 'GET' },
        }),
      ).rejects.toBeInstanceOf(UnauthorizedException);
    });

    it('should validate using authorization header', async () => {
      const session = SessionFactory.create();
      const sessionWithToken = {
        id: session.id,
        updatedAt: session.updatedAt,
        user: UserFactory.create(),
        pinExpiresAt: null,
        appVersion: null,
        oauthSid: null,
      };

      mocks.session.getByToken.mockResolvedValue(sessionWithToken);

      await expect(
        sut.authenticate({
          headers: { authorization: 'Bearer auth_token' },
          queryParams: {},
          metadata: { adminRoute: false, sharedLinkRoute: false, uri: 'test', method: 'GET' },
        }),
      ).resolves.toEqual({
        stockClient: true,
        user: sessionWithToken.user,
        session: {
          id: session.id,
          hasElevatedPermission: false,
          explicit: true,
        },
      });
    });
  });

  describe('validate - shared key', () => {
    it('should not accept a non-existent key', async () => {
      mocks.sharedLink.getByKey.mockResolvedValue(void 0);

      await expect(
        sut.authenticate({
          headers: { 'x-immich-share-key': 'key' },
          queryParams: {},
          metadata: { adminRoute: false, sharedLinkRoute: true, uri: 'test', method: 'GET' },
        }),
      ).rejects.toBeInstanceOf(UnauthorizedException);
    });

    it('should not accept an expired key', async () => {
      mocks.sharedLink.getByKey.mockResolvedValue(sharedLinkStub.expired as any);

      await expect(
        sut.authenticate({
          headers: { 'x-immich-share-key': 'key' },
          queryParams: {},
          metadata: { adminRoute: false, sharedLinkRoute: true, uri: 'test', method: 'GET' },
        }),
      ).rejects.toBeInstanceOf(UnauthorizedException);
    });

    it('should not accept a key on a non-shared route', async () => {
      mocks.sharedLink.getByKey.mockResolvedValue(sharedLinkStub.valid as any);

      await expect(
        sut.authenticate({
          headers: { 'x-immich-share-key': 'key' },
          queryParams: {},
          metadata: { adminRoute: false, sharedLinkRoute: false, uri: 'test', method: 'GET' },
        }),
      ).rejects.toBeInstanceOf(ForbiddenException);
    });

    it('should not accept a key without a user', async () => {
      mocks.sharedLink.getByKey.mockResolvedValue(sharedLinkStub.expired as any);
      mocks.user.get.mockResolvedValue(void 0);

      await expect(
        sut.authenticate({
          headers: { 'x-immich-share-key': 'key' },
          queryParams: {},
          metadata: { adminRoute: false, sharedLinkRoute: true, uri: 'test', method: 'GET' },
        }),
      ).rejects.toBeInstanceOf(UnauthorizedException);
    });

    it('should accept a base64url key', async () => {
      const user = UserFactory.create();
      const sharedLink = { ...sharedLinkStub.valid, user } as any;

      mocks.sharedLink.getByKey.mockResolvedValue(sharedLink);
      mocks.user.get.mockResolvedValue(user);

      const buffer = sharedLink.key;
      const key = buffer.toString('base64url');

      await expect(
        sut.authenticate({
          headers: { 'x-immich-share-key': key },
          queryParams: {},
          metadata: { adminRoute: false, sharedLinkRoute: true, uri: 'test', method: 'GET' },
        }),
      ).resolves.toEqual({ stockClient: true, user, sharedLink });

      expect(mocks.sharedLink.getByKey).toHaveBeenCalledWith(buffer);
    });

    it('should accept a hex key', async () => {
      const user = UserFactory.create();
      const sharedLink = { ...sharedLinkStub.valid, user } as any;

      mocks.sharedLink.getByKey.mockResolvedValue(sharedLink);
      mocks.user.get.mockResolvedValue(user);

      const buffer = sharedLink.key;
      const key = buffer.toString('hex');

      await expect(
        sut.authenticate({
          headers: { 'x-immich-share-key': key },
          queryParams: {},
          metadata: { adminRoute: false, sharedLinkRoute: true, uri: 'test', method: 'GET' },
        }),
      ).resolves.toEqual({ stockClient: true, user, sharedLink });

      expect(mocks.sharedLink.getByKey).toHaveBeenCalledWith(buffer);
    });
  });

  describe('validate - shared link slug', () => {
    it('should not accept a non-existent slug', async () => {
      mocks.sharedLink.getBySlug.mockResolvedValue(void 0);

      await expect(
        sut.authenticate({
          headers: { 'x-immich-share-slug': 'slug' },
          queryParams: {},
          metadata: { adminRoute: false, sharedLinkRoute: true, uri: 'test', method: 'GET' },
        }),
      ).rejects.toBeInstanceOf(UnauthorizedException);
    });

    it('should accept a valid slug', async () => {
      const user = UserFactory.create();
      const sharedLink = { ...sharedLinkStub.valid, slug: 'slug-123', user } as any;

      mocks.sharedLink.getBySlug.mockResolvedValue(sharedLink);
      mocks.user.get.mockResolvedValue(user);

      await expect(
        sut.authenticate({
          headers: { 'x-immich-share-slug': 'slug-123' },
          queryParams: {},
          metadata: { adminRoute: false, sharedLinkRoute: true, uri: 'test', method: 'GET' },
        }),
      ).resolves.toEqual({ stockClient: true, user, sharedLink });

      expect(mocks.sharedLink.getBySlug).toHaveBeenCalledWith('slug-123');
    });
  });

  describe('validate - user token', () => {
    it('should throw if no token is found', async () => {
      mocks.session.getByToken.mockResolvedValue(void 0);

      await expect(
        sut.authenticate({
          headers: { 'x-immich-user-token': 'auth_token' },
          queryParams: {},
          metadata: { adminRoute: false, sharedLinkRoute: false, uri: 'test', method: 'GET' },
        }),
      ).rejects.toBeInstanceOf(UnauthorizedException);
    });

    it('should return an auth dto', async () => {
      const session = SessionFactory.create();
      const sessionWithToken = {
        id: session.id,
        updatedAt: session.updatedAt,
        user: UserFactory.create(),
        pinExpiresAt: null,
        appVersion: null,
        oauthSid: null,
      };

      mocks.session.getByToken.mockResolvedValue(sessionWithToken);

      await expect(
        sut.authenticate({
          headers: { cookie: 'immich_access_token=auth_token' },
          queryParams: {},
          metadata: { adminRoute: false, sharedLinkRoute: false, uri: 'test', method: 'GET' },
        }),
      ).resolves.toEqual({
        stockClient: true,
        user: sessionWithToken.user,
        session: {
          id: session.id,
          hasElevatedPermission: false,
          explicit: false,
        },
      });
    });

    describe('cross-origin requests', () => {
      const cookie = 'immich_access_token=auth_token';
      const metadata = { adminRoute: false, sharedLinkRoute: false, uri: 'test' };

      beforeEach(() => {
        const session = SessionFactory.create();
        mocks.session.getByToken.mockResolvedValue({
          id: session.id,
          updatedAt: session.updatedAt,
          user: UserFactory.create(),
          pinExpiresAt: null,
          appVersion: null,
        });
      });

      it.each([
        { name: 'a same-site request', headers: { cookie, 'sec-fetch-site': 'same-site' }, method: 'POST' },
        { name: 'a cross-site request', headers: { cookie, 'sec-fetch-site': 'cross-site' }, method: 'DELETE' },
        {
          name: 'a mismatched origin without fetch metadata',
          headers: { cookie, origin: 'https://blog.immich.cloud', host: 'immich.cloud' },
          method: 'POST',
        },
        {
          name: 'another port on the same host',
          headers: { cookie, origin: 'https://immich.cloud:8080', host: 'immich.cloud:2283' },
          method: 'POST',
        },
        { name: 'an opaque origin', headers: { cookie, origin: 'null', host: 'immich.cloud' }, method: 'POST' },
        {
          name: 'a request without a known method',
          headers: { cookie, 'sec-fetch-site': 'same-site' },
          method: undefined,
        },
        {
          name: 'a websocket handshake from another origin',
          headers: { cookie, upgrade: 'websocket', origin: 'https://blog.immich.cloud', host: 'immich.cloud' },
          method: 'GET',
        },
      ])('should block $name', async ({ headers, method }) => {
        await expect(
          sut.authenticate({ headers, queryParams: {}, metadata: { ...metadata, method } }),
        ).rejects.toBeInstanceOf(ForbiddenException);
        expect(mocks.session.getByToken).not.toHaveBeenCalled();
      });

      it.each([
        { name: 'a same-origin request', headers: { cookie, 'sec-fetch-site': 'same-origin' }, method: 'POST' },
        { name: 'a user-initiated request', headers: { cookie, 'sec-fetch-site': 'none' }, method: 'POST' },
        { name: 'a cross-site navigation', headers: { cookie, 'sec-fetch-site': 'cross-site' }, method: 'GET' },
        {
          name: 'a matching origin without fetch metadata',
          headers: { cookie, origin: 'https://immich.cloud', host: 'immich.cloud' },
          method: 'POST',
        },
        { name: 'a request without browser headers', headers: { cookie }, method: 'POST' },
        {
          name: 'a cross-site request that does not use the cookie',
          headers: { cookie, authorization: 'Bearer auth_token', 'sec-fetch-site': 'cross-site' },
          method: 'POST',
        },
        {
          name: 'a websocket handshake from the same origin',
          headers: { cookie, upgrade: 'websocket', origin: 'https://immich.cloud', host: 'immich.cloud' },
          method: 'GET',
        },
      ])('should allow $name', async ({ headers, method }) => {
        await expect(
          sut.authenticate({ headers, queryParams: {}, metadata: { ...metadata, method } }),
        ).resolves.toBeDefined();
      });
    });

    it('should throw if admin route and not an admin', async () => {
      const session = SessionFactory.create();
      const sessionWithToken = {
        id: session.id,
        updatedAt: session.updatedAt,
        user: UserFactory.create(),
        isPendingSyncReset: false,
        pinExpiresAt: null,
        appVersion: null,
        oauthSid: null,
      };

      mocks.session.getByToken.mockResolvedValue(sessionWithToken);

      await expect(
        sut.authenticate({
          headers: { cookie: 'immich_access_token=auth_token' },
          queryParams: {},
          metadata: { adminRoute: true, sharedLinkRoute: false, uri: 'test', method: 'GET' },
        }),
      ).rejects.toBeInstanceOf(ForbiddenException);
    });

    it('should update when access time exceeds an hour', async () => {
      const session = SessionFactory.create({ updatedAt: DateTime.now().minus({ hours: 2 }).toJSDate() });
      const sessionWithToken = {
        id: session.id,
        updatedAt: session.updatedAt,
        user: UserFactory.create(),
        isPendingSyncReset: false,
        pinExpiresAt: null,
        appVersion: null,
        oauthSid: null,
      };

      mocks.session.getByToken.mockResolvedValue(sessionWithToken);
      mocks.session.update.mockResolvedValue(session);

      await expect(
        sut.authenticate({
          headers: { cookie: 'immich_access_token=auth_token' },
          queryParams: {},
          metadata: { adminRoute: false, sharedLinkRoute: false, uri: 'test', method: 'GET' },
        }),
      ).resolves.toBeDefined();

      expect(mocks.session.update).toHaveBeenCalled();
    });
  });

  const setDemoMode = (enabled: boolean) => {
    const env = mocks.config.getEnv();
    mocks.config.getEnv.mockReturnValue({
      ...env,
      demo: { enabled, autoLogin: false, email: 'demo@gallery.app', password: 'demo' },
    });
  };

  const mockSessionFor = (user: UserAdmin) => {
    const session = SessionFactory.create();
    mocks.session.getByToken.mockResolvedValue({
      id: session.id,
      updatedAt: session.updatedAt,
      user,
      pinExpiresAt: null,
      appVersion: null,
    });
  };

  const authenticateAdmin = (method: string, uri: string) =>
    sut.authenticate({
      headers: { cookie: 'immich_access_token=auth_token' },
      queryParams: {},
      metadata: { adminRoute: true, sharedLinkRoute: false, uri, method },
    });

  describe('demo admin preview', () => {
    const demoUser = UserFactory.create({ email: 'demo@gallery.app', isAdmin: false });
    const nonDemoUser = UserFactory.create({ email: 'visitor@gallery.app', isAdmin: false });

    it.each([
      '/admin/users',
      '/api/admin/users',
      '/api/admin/users/user-id',
      '/api/admin/users/user-id/preferences',
      '/api/admin/users/user-id/statistics',
      '/api/admin/users/user-id/sessions',
      '/api/libraries',
      '/api/libraries/library-id',
      '/api/libraries/library-id/statistics',
      '/api/jobs',
      '/api/queues',
      '/api/queues/library',
      '/api/queues/library/jobs',
      '/api/system-config',
      '/api/system-config/defaults',
      '/api/system-config/storage-template-options',
      '/api/system-metadata/version-check-state',
      '/api/server/statistics',
      '/api/storage-migration/estimate',
      '/api/storage-migration/status',
      '/api/admin/integrity/summary',
      '/api/admin/integrity/report',
      '/api/admin/database-backups',
      '/api/admin/face-repair/scan/latest',
      '/api/admin/face-repair/scan/defaults',
      '/api/admin/face-repair/scan/person/person-id',
      '/api/admin/face-repair/person/person-id',
      '/api/admin/face-repair/decline',
      '/api/admin/face-repair/resolutions',
      '/api/admin/face-repair/owner/owner-id/people',
      '/api/admin/face-repair/faces/asset-face-id/thumbnail',
      '/api/admin/face-repair/faces/asset-face-id/preview',
    ])('allows the configured demo user to read allowlisted admin route %s in demo mode', async (uri) => {
      setDemoMode(true);
      mockSessionFor(demoUser);

      await expect(authenticateAdmin('GET', uri)).resolves.toMatchObject({
        user: expect.objectContaining({ email: 'demo@gallery.app', isAdmin: false }),
      });
    });

    it('blocks the configured demo user from non-allowlisted admin reads', async () => {
      setDemoMode(true);
      mockSessionFor(demoUser);

      await expect(authenticateAdmin('GET', '/api/admin/notifications')).rejects.toBeInstanceOf(ForbiddenException);
    });

    it.each(['/api/storage-migration/start', '/api/storage-migration/rollback/batch-id'])(
      'blocks the configured demo user from %s',
      async (uri) => {
        setDemoMode(true);
        mockSessionFor(demoUser);

        await expect(authenticateAdmin('POST', uri)).rejects.toBeInstanceOf(ForbiddenException);
      },
    );

    // The maintenance allowlist entries are anchored so that only the summary/list endpoints open up.
    // Their sub-routes serve actual file content (a database dump, a flagged file, a CSV export) and
    // must stay closed even though they are GETs under an allowlisted prefix.
    it.each([
      '/api/admin/database-backups/immich-db-backup-20260722T000000-v5.2.0-pg14.sql.gz',
      '/api/admin/integrity/report/report-id/file',
      '/api/admin/integrity/report/untracked-file/csv',
    ])('blocks the configured demo user from file-serving maintenance sub-route %s', async (uri) => {
      setDemoMode(true);
      mockSessionFor(demoUser);

      await expect(authenticateAdmin('GET', uri)).rejects.toBeInstanceOf(ForbiddenException);
    });

    // The face-repair allowlist is read-only by intent, and almost read-only by construction: a GET is
    // matched against DEMO_ADMIN_PREVIEW_READ_ROUTES, and the ONLY non-GET that can pass is a POST on the
    // separate, one-entry DEMO_ADMIN_PREVIEW_READ_POST_ROUTES list (cluster-faces, covered below). Everything
    // else must still be refused when the method mutates.
    it.each([
      ['POST', '/api/admin/face-repair/scan'],
      ['POST', '/api/admin/face-repair/resolve'],
      ['POST', '/api/admin/face-repair/decline'],
      ['DELETE', '/api/admin/face-repair/decline'],
      ['POST', '/api/admin/face-repair/unconfirm'],
      ['POST', '/api/admin/face-repair/resolutions/remove'],
      ['POST', '/api/admin/face-repair/owner/owner-id/people'],
      // The GET-only read routes must not become POST-able just because ONE POST is now allowed.
      ['POST', '/api/admin/face-repair/scan/person/person-id'],
      ['POST', '/api/admin/face-repair/resolutions'],
      // ...and the cluster-faces exception is POST-only: no other method rides in on it.
      ['DELETE', '/api/admin/face-repair/scan/person/person-id/cluster-faces'],
      ['PUT', '/api/admin/face-repair/scan/person/person-id/cluster-faces'],
    ])('blocks the demo user from %s %s', async (method, uri) => {
      setDemoMode(true);
      mockSessionFor(demoUser);

      await expect(authenticateAdmin(method, uri)).rejects.toBeInstanceOf(ForbiddenException);
    });

    it('blocks the demo user from an unanchored face-repair path', async () => {
      setDemoMode(true);
      mockSessionFor(demoUser);

      await expect(authenticateAdmin('GET', '/api/admin/face-repair/resolutions/export')).rejects.toBeInstanceOf(
        ForbiddenException,
      );
    });

    // The two file-serving face routes are anchored like everything else: opening the crop and the source
    // photo must not open anything nested beneath them.
    it.each([
      '/api/admin/face-repair/faces/asset-face-id/preview/original',
      '/api/admin/face-repair/faces/asset-face-id/thumbnail/original',
    ])('blocks the demo user from the sub-route %s', async (uri) => {
      setDemoMode(true);
      mockSessionFor(demoUser);

      await expect(authenticateAdmin('GET', uri)).rejects.toBeInstanceOf(ForbiddenException);
    });

    // The single POST-shaped READ. Manual review reads its whole face grid from this route, and it cannot be
    // a GET because it takes an exclude-list body — while it was refused, the page told every visitor the
    // person had no faces in their cluster.
    it('allows the demo user to POST cluster-faces', async () => {
      setDemoMode(true);
      mockSessionFor(demoUser);

      await expect(
        authenticateAdmin('POST', '/api/admin/face-repair/scan/person/person-id/cluster-faces'),
      ).resolves.toMatchObject({
        user: expect.objectContaining({ email: 'demo@gallery.app', isAdmin: false }),
      });
    });

    it('blocks a path that merely starts with the cluster-faces route', async () => {
      setDemoMode(true);
      mockSessionFor(demoUser);

      await expect(
        authenticateAdmin('POST', '/api/admin/face-repair/scan/person/person-id/cluster-faces/delete'),
      ).rejects.toBeInstanceOf(ForbiddenException);
    });

    // The POST carve-out is for the DEMO user on a demo instance only — it is not a hole any non-admin can
    // walk through, and it closes with demo mode.
    it('blocks a non-demo user from the cluster-faces POST', async () => {
      setDemoMode(true);
      mockSessionFor(nonDemoUser);

      await expect(
        authenticateAdmin('POST', '/api/admin/face-repair/scan/person/person-id/cluster-faces'),
      ).rejects.toBeInstanceOf(ForbiddenException);
    });

    it('blocks the cluster-faces POST when demo mode is off', async () => {
      setDemoMode(false);
      mockSessionFor(demoUser);

      await expect(
        authenticateAdmin('POST', '/api/admin/face-repair/scan/person/person-id/cluster-faces'),
      ).rejects.toBeInstanceOf(ForbiddenException);
    });

    it('blocks demo user mutating admin requests before route handlers can run', async () => {
      setDemoMode(true);
      mockSessionFor(demoUser);

      await expect(authenticateAdmin('PUT', '/api/system-config')).rejects.toBeInstanceOf(ForbiddenException);
    });

    it('blocks non-demo non-admin users from demo preview admin routes', async () => {
      setDemoMode(true);
      mockSessionFor(nonDemoUser);

      await expect(authenticateAdmin('GET', '/api/admin/users')).rejects.toBeInstanceOf(ForbiddenException);
    });

    it('does not grant demo preview access when demo mode is off', async () => {
      setDemoMode(false);
      mockSessionFor(demoUser);

      await expect(authenticateAdmin('GET', '/api/admin/users')).rejects.toBeInstanceOf(ForbiddenException);
    });
  });

  describe('validate - api key', () => {
    it('should throw an error if no api key is found', async () => {
      mocks.apiKey.getKey.mockResolvedValue(void 0);

      await expect(
        sut.authenticate({
          headers: { 'x-api-key': 'auth_token' },
          queryParams: {},
          metadata: { adminRoute: false, sharedLinkRoute: false, uri: 'test', method: 'GET' },
        }),
      ).rejects.toBeInstanceOf(UnauthorizedException);
      expect(mocks.apiKey.getKey).toHaveBeenCalledWith(Buffer.from('auth_token (hashed)'));
    });

    it('should throw an error if api key has insufficient permissions', async () => {
      const authUser = UserFactory.create();
      const authApiKey = ApiKeyFactory.create({ permissions: [] });

      mocks.apiKey.getKey.mockResolvedValue({ ...authApiKey, user: authUser });

      const result = sut.authenticate({
        headers: { 'x-api-key': 'auth_token' },
        queryParams: {},
        metadata: {
          adminRoute: false,
          sharedLinkRoute: false,
          uri: 'test',
          method: 'GET',
          permission: Permission.AssetRead,
        },
      });

      await expect(result).rejects.toBeInstanceOf(ForbiddenException);
      await expect(result).rejects.toThrow('Missing required permission: asset.read');
    });

    it('should default to requiring the all permission when omitted', async () => {
      const authUser = UserFactory.create();
      const authApiKey = ApiKeyFactory.create({ permissions: [Permission.AssetRead] });

      mocks.apiKey.getKey.mockResolvedValue({ ...authApiKey, user: authUser });

      const result = sut.authenticate({
        headers: { 'x-api-key': 'auth_token' },
        queryParams: {},
        metadata: { adminRoute: false, sharedLinkRoute: false, uri: 'test', method: 'GET' },
      });
      await expect(result).rejects.toBeInstanceOf(ForbiddenException);
      await expect(result).rejects.toThrow('Missing required permission: all');
    });

    it('should not require any permission when metadata is set to `false`', async () => {
      const authUser = UserFactory.create();
      const authApiKey = ApiKeyFactory.from({ permissions: [Permission.ActivityRead] })
        .user(authUser)
        .build();

      mocks.apiKey.getKey.mockResolvedValue(authApiKey);

      const result = sut.authenticate({
        headers: { 'x-api-key': 'auth_token' },
        queryParams: {},
        metadata: { adminRoute: false, sharedLinkRoute: false, uri: 'test', method: 'GET', permission: false },
      });
      await expect(result).resolves.toEqual({
        stockClient: true,
        user: authUser,
        apiKey: expect.objectContaining(authApiKey),
      });
    });

    it('should return an auth dto', async () => {
      const authUser = UserFactory.create();
      const authApiKey = ApiKeyFactory.from({ permissions: [Permission.All] })
        .user(authUser)
        .build();

      mocks.apiKey.getKey.mockResolvedValue(authApiKey);

      await expect(
        sut.authenticate({
          headers: { 'x-api-key': 'auth_token' },
          queryParams: {},
          metadata: { adminRoute: false, sharedLinkRoute: false, uri: 'test', method: 'GET' },
        }),
      ).resolves.toEqual({ stockClient: true, user: authUser, apiKey: expect.objectContaining(authApiKey) });
      expect(mocks.apiKey.getKey).toHaveBeenCalledWith(Buffer.from('auth_token (hashed)'));
    });
  });

  describe('getMobileRedirect', () => {
    it('should pass along the query params', () => {
      expect(sut.getMobileRedirect('https://immich.app?code=123&state=456')).toEqual(
        'app.immich:///oauth-callback?code=123&state=456',
      );
    });

    it('should work if called without query params', () => {
      expect(sut.getMobileRedirect('https://immich.app')).toEqual('app.immich:///oauth-callback?');
    });

    it('should preserve every query param, including an error response', () => {
      expect(sut.getMobileRedirect('https://immich.app?error=access_denied&error_description=nope&state=456')).toEqual(
        'app.immich:///oauth-callback?error=access_denied&error_description=nope&state=456',
      );
    });

    it('should preserve percent-encoded values', () => {
      expect(sut.getMobileRedirect('https://immich.app?code=a%2Fb%3Dc&state=456')).toEqual(
        'app.immich:///oauth-callback?code=a%2Fb%3Dc&state=456',
      );
    });
  });

  describe('authorize', () => {
    it('should fail if oauth is disabled', async () => {
      mocks.systemMetadata.get.mockResolvedValue({ oauth: { enabled: false } });

      await expect(sut.authorize({ redirectUri: 'https://demo.immich.app' })).rejects.toBeInstanceOf(
        BadRequestException,
      );
    });

    it('should authorize the user', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithMobileOverride);

      await sut.authorize({ redirectUri: 'https://demo.immich.app' });
    });
  });

  describe('callback', () => {
    it('should throw an error if OAuth is not enabled', async () => {
      await expect(
        sut.callback({ url: '', state: 'xyz789', codeVerifier: 'foo' }, {}, loginDetails),
      ).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should not allow auto registering', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.user.getByEmail.mockResolvedValue(void 0);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile: OAuthProfileFactory.create() });

      await expect(
        sut.callback(
          { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
          {},
          loginDetails,
        ),
      ).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.user.getByEmail).toHaveBeenCalledTimes(1);
    });

    it('should link an existing user', async () => {
      const user = UserFactory.create();
      const rawProfile = OAuthProfileFactory.create();

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile });
      mocks.user.getByEmail.mockResolvedValue(user);
      mocks.user.update.mockResolvedValue(user);
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foobar' },
        {},
        loginDetails,
      );

      expect(mocks.user.getByEmail).toHaveBeenCalledTimes(1);
      expect(mocks.user.update).toHaveBeenCalledWith(user.id, { oauthId: rawProfile.sub });
    });

    it('should store the OAuth bearer token on the new session', async () => {
      const user = UserFactory.create();
      const rawProfile = OAuthProfileFactory.create();

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile,
        sid: 'oauth-sid',
        idToken: 'oauth-bearer-token',
      });
      mocks.user.getByEmail.mockResolvedValue(user);
      mocks.user.update.mockResolvedValue(user);
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foobar' },
        {},
        loginDetails,
      );

      expect(mocks.session.create).toHaveBeenCalledWith(
        expect.objectContaining({ oauthSid: 'oauth-sid', oauthBearerToken: 'oauth-bearer-token' }),
      );
    });

    it('should normalize the email from the OAuth profile before linking', async () => {
      const user = UserFactory.create();
      const rawProfile = OAuthProfileFactory.create({ email: '  TEST@IMMICH.CLOUD  ' });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile });
      mocks.user.getByEmail.mockResolvedValue(user);
      mocks.user.update.mockResolvedValue(user);
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foobar' },
        {},
        loginDetails,
      );

      expect(mocks.user.getByEmail).toHaveBeenCalledWith('test@immich.cloud');
      expect(mocks.user.update).toHaveBeenCalledWith(user.id, { oauthId: rawProfile.sub });
    });

    it('should not link to a user with a different oauth sub', async () => {
      const user = UserFactory.create({ oauthId: 'existing-sub' });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithAutoRegister);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile: OAuthProfileFactory.create() });
      mocks.user.getByEmail.mockResolvedValueOnce(user);
      mocks.user.getAdmin.mockResolvedValue(UserFactory.create({ isAdmin: true }));

      await expect(
        sut.callback(
          { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foobar' },
          {},
          loginDetails,
        ),
      ).rejects.toThrow(BadRequestException);

      expect(mocks.user.update).not.toHaveBeenCalled();
      expect(mocks.user.create).not.toHaveBeenCalled();
    });

    it('should allow auto registering by default', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.enabled);
      mocks.user.getByEmail.mockResolvedValue(void 0);
      mocks.user.getAdmin.mockResolvedValue(UserFactory.create({ isAdmin: true }));
      mocks.user.create.mockResolvedValue(UserFactory.create({ oauthId: 'oauth-id' }));
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile: OAuthProfileFactory.create() });
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foobar' },
        {},
        loginDetails,
      );

      expect(mocks.user.getByEmail).toHaveBeenCalledTimes(2); // second call is for domain check before create
      expect(mocks.user.create).toHaveBeenCalledTimes(1);
    });

    it('should throw an error if user should be auto registered but the email claim does not exist', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.enabled);
      mocks.user.getByEmail.mockResolvedValue(void 0);
      mocks.user.getAdmin.mockResolvedValue(UserFactory.create({ isAdmin: true }));
      mocks.user.create.mockResolvedValue(UserFactory.create());
      mocks.session.create.mockResolvedValue(SessionFactory.create());
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile: { sub: 'sub' } });

      await expect(
        sut.callback(
          { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foobar' },
          {},
          loginDetails,
        ),
      ).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.user.getByEmail).not.toHaveBeenCalled();
      expect(mocks.user.create).not.toHaveBeenCalled();
    });

    for (const url of [
      'app.immich:/oauth-callback?code=abc123',
      'app.immich://oauth-callback?code=abc123',
      'app.immich:///oauth-callback?code=abc123',
    ]) {
      it(`should use the mobile redirect override for a url of ${url}`, async () => {
        mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithMobileOverride);
        mocks.user.getByOAuthId.mockResolvedValue(UserFactory.create());
        mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile: OAuthProfileFactory.create() });
        mocks.session.create.mockResolvedValue(SessionFactory.create());

        await sut.callback({ url, state: 'xyz789', codeVerifier: 'foo' }, {}, loginDetails);

        expect(mocks.oauth.getProfileAndOAuthSid).toHaveBeenCalledWith(
          expect.objectContaining({}),
          'http://mobile-redirect?code=abc123',
          'xyz789',
          'foo',
        );
      });
    }

    it('should use the default quota', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithStorageQuota);
      mocks.user.getByEmail.mockResolvedValue(void 0);
      mocks.user.getAdmin.mockResolvedValue(UserFactory.create({ isAdmin: true }));
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create(),
      });
      mocks.user.create.mockResolvedValue(UserFactory.create({ oauthId: 'oauth-id' }));
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.create).toHaveBeenCalledWith(expect.objectContaining({ quotaSizeInBytes: 1_073_741_824 }));
    });

    it('should infer name from given and family names', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.enabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ name: undefined, given_name: 'Given', family_name: 'Family' }),
      });
      mocks.user.getByEmail.mockResolvedValue(void 0);
      mocks.user.getAdmin.mockResolvedValue(UserFactory.create({ isAdmin: true }));
      mocks.user.create.mockResolvedValue(UserFactory.create());
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.create).toHaveBeenCalledWith(expect.objectContaining({ name: 'Given Family' }));
    });

    it('should fallback to email when no username is provided', async () => {
      const rawProfile = OAuthProfileFactory.create({ name: undefined, given_name: undefined, family_name: undefined });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.enabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile });
      mocks.user.getByEmail.mockResolvedValue(void 0);
      mocks.user.getAdmin.mockResolvedValue(UserFactory.create({ isAdmin: true }));
      mocks.user.create.mockResolvedValue(UserFactory.create());
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.create).toHaveBeenCalledWith(expect.objectContaining({ name: rawProfile.email }));
    });

    it('should ignore an invalid storage quota', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithStorageQuota);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ immich_quota: 'abc' }),
      });
      mocks.user.getAdmin.mockResolvedValue(UserFactory.create({ isAdmin: true }));
      mocks.user.getByEmail.mockResolvedValue(void 0);
      mocks.user.create.mockResolvedValue(UserFactory.create({ oauthId: 'oauth-id' }));
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.create).toHaveBeenCalledWith(expect.objectContaining({ quotaSizeInBytes: 1_073_741_824 }));
    });

    it('should ignore an invalid negative quota', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithStorageQuota);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ immich_quota: -5 }),
      });
      mocks.user.getAdmin.mockResolvedValue(UserFactory.create({ isAdmin: true }));
      mocks.user.getByEmail.mockResolvedValue(void 0);
      mocks.user.create.mockResolvedValue(UserFactory.create({ oauthId: 'oauth-id' }));
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.create).toHaveBeenCalledWith(expect.objectContaining({ quotaSizeInBytes: 1_073_741_824 }));
    });

    it('should set unlimited quota for -1', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithStorageQuota);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ immich_quota: -1 }),
      });
      mocks.user.getAdmin.mockResolvedValue(UserFactory.create({ isAdmin: true }));
      mocks.user.getByEmail.mockResolvedValue(void 0);
      mocks.user.create.mockResolvedValue(UserFactory.create({ oauthId: 'oauth-id' }));
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.create).toHaveBeenCalledWith(expect.objectContaining({ quotaSizeInBytes: null }));
    });

    it('should set quota for 0 quota', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithStorageQuota);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ immich_quota: 0 }),
      });
      mocks.user.getAdmin.mockResolvedValue(UserFactory.create({ isAdmin: true }));
      mocks.user.getByEmail.mockResolvedValue(void 0);
      mocks.user.create.mockResolvedValue(UserFactory.create({ oauthId: 'oauth-id' }));
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.create).toHaveBeenCalledWith(expect.objectContaining({ quotaSizeInBytes: 0 }));
    });

    it('should use a valid storage quota', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithStorageQuota);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ immich_quota: 5 }),
      });
      mocks.user.getByEmail.mockResolvedValue(void 0);
      mocks.user.getAdmin.mockResolvedValue(UserFactory.create({ isAdmin: true }));
      mocks.user.getByOAuthId.mockResolvedValue(void 0);
      mocks.user.create.mockResolvedValue(UserFactory.create({ oauthId: 'oauth-id' }));
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.create).toHaveBeenCalledWith(expect.objectContaining({ quotaSizeInBytes: 5_368_709_120 }));
    });

    it('should sync the profile picture', async () => {
      const fileId = newUuid();
      const user = UserFactory.create({ oauthId: 'oauth-id' });
      const rawProfile = OAuthProfileFactory.create({ picture: 'https://auth.immich.cloud/profiles/1.jpg' });
      const pictureBytes = new Uint8Array([1, 2, 3, 4, 5]);

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile });
      mocks.user.getByOAuthId.mockResolvedValue(user);
      mocks.crypto.randomUUID.mockReturnValue(fileId);
      mocks.oauth.getProfilePicture.mockResolvedValue(pictureBytes.buffer);
      mocks.user.update.mockResolvedValue(user);
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.update).toHaveBeenCalledWith(user.id, {
        profileImagePath: expect.stringContaining(`/data/profile/${user.id}/${fileId}.webp`),
        profileChangedAt: expect.any(Date),
      });
      expect(mocks.oauth.getProfilePicture).toHaveBeenCalledWith(rawProfile.picture);
      expect(mocks.media.decodeImage).toHaveBeenCalledWith(
        Buffer.from(pictureBytes.buffer, pictureBytes.byteOffset, pictureBytes.byteLength),
        expect.objectContaining({ strict: true }),
      );
      expect(mocks.media.generateThumbnail).toHaveBeenCalledWith(
        expect.anything(),
        expect.objectContaining({ format: 'webp' }),
        expect.stringContaining(`/data/profile/${user.id}/${fileId}.webp`),
      );
    });

    it('should not update the user when thumbnail processing fails on the OAuth picture', async () => {
      const user = UserFactory.create({ oauthId: 'oauth-id' });
      const rawProfile = OAuthProfileFactory.create({ picture: 'https://auth.immich.cloud/profiles/1.jpg' });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile });
      mocks.user.getByOAuthId.mockResolvedValue(user);
      mocks.oauth.getProfilePicture.mockResolvedValue(new Uint8Array([1, 2, 3, 4, 5]).buffer);
      mocks.media.generateThumbnail.mockRejectedValue(new Error('not an image'));
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await expect(
        sut.callback(
          { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
          {},
          loginDetails,
        ),
      ).resolves.toBeDefined();

      expect(mocks.user.update).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalled();
    });

    it('should not sync the profile picture if the user already has one', async () => {
      const oauthId = 'oauth-id';
      const user = UserFactory.create({ oauthId, profileImagePath: 'not-empty' });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({
          sub: oauthId,
          email: user.email,
          picture: 'https://auth.immich.cloud/profiles/1.jpg',
        }),
      });
      mocks.user.getByOAuthId.mockResolvedValue(user);
      mocks.user.update.mockResolvedValue(user);
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.update).not.toHaveBeenCalled();
      expect(mocks.oauth.getProfilePicture).not.toHaveBeenCalled();
    });

    describe('syncProfilePicture with S3 backend', () => {
      let mockS3Backend: { put: ReturnType<typeof vi.fn>; getServeStrategy: ReturnType<typeof vi.fn> };

      beforeEach(() => {
        mockS3Backend = {
          put: vi.fn().mockResolvedValue(void 0),
          getServeStrategy: vi.fn(),
        };
        (storageBackends as any).s3Backend = mockS3Backend;
        (storageBackends as any).writeBackendType = 's3';
      });

      afterEach(() => {
        (storageBackends as any).s3Backend = void 0;
        (storageBackends as any).writeBackendType = 'disk';
      });

      it('should upload OAuth profile picture to S3 and store relative path', async () => {
        const fileId = newUuid();
        const user = UserFactory.create({ oauthId: 'oauth-id' });
        const profile = OAuthProfileFactory.create({ picture: 'https://auth.immich.cloud/profiles/1.jpg' });

        mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
        mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile: profile });
        mocks.user.getByOAuthId.mockResolvedValue(user);
        mocks.crypto.randomUUID.mockReturnValue(fileId);
        mocks.oauth.getProfilePicture.mockResolvedValue(new Uint8Array([1, 2, 3, 4, 5]).buffer);
        mocks.user.update.mockResolvedValue(user);
        mocks.session.create.mockResolvedValue(SessionFactory.create());

        await sut.callback(
          { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
          {},
          loginDetails,
        );

        // OAuth profile pictures now flow through the thumbnail pipeline, which produces
        // a file named `{uuid}.{thumbnail-format}`. The default thumbnail format is webp.
        const expectedRelativeKey = getRelativeProfileImagePath(user.id, `${fileId}.webp`);
        expect(mockS3Backend.put).toHaveBeenCalledWith(expectedRelativeKey, expect.anything(), {
          contentType: 'image/webp',
        });
        expect(mocks.user.update).toHaveBeenCalledWith(user.id, {
          profileImagePath: expectedRelativeKey,
          profileChangedAt: expect.any(Date),
        });
      });

      it('should use the configured thumbnail format as the S3 content type', async () => {
        const fileId = newUuid();
        const user = UserFactory.create({ oauthId: 'oauth-id' });
        const profile = OAuthProfileFactory.create({ picture: 'https://auth.immich.cloud/profiles/1.png' });

        mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
        mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile: profile });
        mocks.user.getByOAuthId.mockResolvedValue(user);
        mocks.crypto.randomUUID.mockReturnValue(fileId);
        // Regardless of the OAuth picture mime, the S3 object mirrors the locally-generated
        // thumbnail, so content type is derived from the thumbnail file extension.
        mocks.oauth.getProfilePicture.mockResolvedValue(new Uint8Array([1, 2, 3]).buffer);
        mocks.user.update.mockResolvedValue(user);
        mocks.session.create.mockResolvedValue(SessionFactory.create());

        await sut.callback(
          { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
          {},
          loginDetails,
        );

        expect(mockS3Backend.put).toHaveBeenCalledWith(expect.any(String), expect.anything(), {
          contentType: 'image/webp',
        });
      });

      it('should run the OAuth picture through the thumbnail pipeline before S3 upload', async () => {
        const fileId = newUuid();
        const user = UserFactory.create({ oauthId: 'oauth-id' });
        const profile = OAuthProfileFactory.create({ picture: 'https://auth.immich.cloud/profiles/1.jpg' });

        mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
        mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile: profile });
        mocks.user.getByOAuthId.mockResolvedValue(user);
        mocks.crypto.randomUUID.mockReturnValue(fileId);
        mocks.oauth.getProfilePicture.mockResolvedValue(new Uint8Array([1, 2, 3, 4, 5]).buffer);
        mocks.user.update.mockResolvedValue(user);
        mocks.session.create.mockResolvedValue(SessionFactory.create());

        await sut.callback(
          { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
          {},
          loginDetails,
        );

        // The thumbnail pipeline writes the resized image to the local profile folder
        // before the S3 upload reads it back with createReadStream.
        expect(mocks.media.decodeImage).toHaveBeenCalledWith(
          expect.any(Buffer),
          expect.objectContaining({ strict: true }),
        );
        expect(mocks.media.generateThumbnail).toHaveBeenCalledWith(
          expect.anything(),
          expect.any(Object),
          `/data/profile/${user.id}/${fileId}.webp`,
        );
      });

      it('should queue deletion of local temp file after S3 upload for OAuth picture', async () => {
        const fileId = newUuid();
        const user = UserFactory.create({ oauthId: 'oauth-id' });
        const profile = OAuthProfileFactory.create({ picture: 'https://auth.immich.cloud/profiles/1.jpg' });

        mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
        mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile: profile });
        mocks.user.getByOAuthId.mockResolvedValue(user);
        mocks.crypto.randomUUID.mockReturnValue(fileId);
        mocks.oauth.getProfilePicture.mockResolvedValue(new Uint8Array([1, 2, 3, 4, 5]).buffer);
        mocks.user.update.mockResolvedValue(user);
        mocks.session.create.mockResolvedValue(SessionFactory.create());

        await sut.callback(
          { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
          {},
          loginDetails,
        );

        expect(mocks.job.queue).toHaveBeenCalledWith({
          name: JobName.FileDelete,
          data: { files: [`/data/profile/${user.id}/${fileId}.webp`] },
        });
      });

      it('should catch and log S3 upload failure without crashing', async () => {
        const fileId = newUuid();
        const user = UserFactory.create({ oauthId: 'oauth-id' });
        const profile = OAuthProfileFactory.create({ picture: 'https://auth.immich.cloud/profiles/1.jpg' });

        mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
        mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile: profile });
        mocks.user.getByOAuthId.mockResolvedValue(user);
        mocks.crypto.randomUUID.mockReturnValue(fileId);
        mocks.oauth.getProfilePicture.mockResolvedValue(new Uint8Array([1, 2, 3, 4, 5]).buffer);
        mocks.user.update.mockResolvedValue(user);
        mocks.session.create.mockResolvedValue(SessionFactory.create());
        mockS3Backend.put.mockRejectedValue(new Error('S3 upload failed'));

        await expect(
          sut.callback(
            { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
            {},
            loginDetails,
          ),
        ).resolves.not.toThrow();

        expect(mocks.user.update).not.toHaveBeenCalledWith(
          user.id,
          expect.objectContaining({ profileImagePath: expect.any(String) }),
        );
      });
    });

    it('should only allow "admin" and "user" for the role claim', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithAutoRegister);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ immich_role: 'foo' }),
      });
      mocks.user.getByEmail.mockResolvedValue(void 0);
      mocks.user.getAdmin.mockResolvedValue(UserFactory.create({ isAdmin: true }));
      mocks.user.getByOAuthId.mockResolvedValue(void 0);
      mocks.user.create.mockResolvedValue(UserFactory.create({ oauthId: 'oauth-id' }));
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.create).toHaveBeenCalledWith(expect.objectContaining({ isAdmin: false }));
    });

    it('should create an admin user if the role claim is set to admin', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithAutoRegister);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ immich_role: 'admin' }),
      });
      mocks.user.getByEmail.mockResolvedValue(void 0);
      mocks.user.getByOAuthId.mockResolvedValue(void 0);
      mocks.user.create.mockResolvedValue(UserFactory.create({ oauthId: 'oauth-id' }));
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.create).toHaveBeenCalledWith(expect.objectContaining({ isAdmin: true }));
      expect(mocks.systemMetadata.set).toHaveBeenCalledWith(SystemMetadataKey.Setup, { isComplete: true });
    });

    it('should accept a custom role claim', async () => {
      mocks.systemMetadata.get.mockResolvedValue({
        oauth: { ...systemConfigStub.oauthWithAutoRegister.oauth, roleClaim: 'my_role' },
      });
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ my_role: 'admin' }),
      });
      mocks.user.getByEmail.mockResolvedValue(void 0);
      mocks.user.getByOAuthId.mockResolvedValue(void 0);
      mocks.user.create.mockResolvedValue(UserFactory.create({ oauthId: 'oauth-id' }));
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.create).toHaveBeenCalledWith(expect.objectContaining({ isAdmin: true }));
    });

    it('should create an admin user if the role claim is an array containing admin', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithAutoRegister);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ immich_role: ['user', 'admin'] }),
      });
      mocks.user.getByEmail.mockResolvedValue(void 0);
      mocks.user.getByOAuthId.mockResolvedValue(void 0);
      mocks.user.create.mockResolvedValue(UserFactory.create({ oauthId: 'oauth-id' }));
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.create).toHaveBeenCalledWith(expect.objectContaining({ isAdmin: true }));
    });

    it('should create a standard user if the role claim is an array containing only user', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithAutoRegister);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ immich_role: ['user'] }),
      });
      mocks.user.getByEmail.mockResolvedValue(void 0);
      mocks.user.getByOAuthId.mockResolvedValue(void 0);
      mocks.user.getAdmin.mockResolvedValue(UserFactory.create({ isAdmin: true }));
      mocks.user.create.mockResolvedValue(UserFactory.create({ oauthId: 'oauth-id' }));
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.create).toHaveBeenCalledWith(expect.objectContaining({ isAdmin: false }));
      expect(mocks.systemMetadata.set).not.toHaveBeenCalledWith(SystemMetadataKey.Setup, expect.anything());
    });

    it('should sync the storage quota on subsequent logins when the claim is present', async () => {
      const user = UserFactory.create({ oauthId: 'oauth-id', quotaSizeInBytes: 1_073_741_824 });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithStorageQuota);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ sub: user.oauthId!, immich_quota: 5 }),
      });
      mocks.user.getByOAuthId.mockResolvedValue(user);
      mocks.user.update.mockResolvedValue({ ...user, quotaSizeInBytes: 5_368_709_120 });
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.syncUsage).toHaveBeenCalledWith(user.id);
      expect(mocks.user.update).toHaveBeenCalledWith(user.id, {
        quotaSizeInBytes: 5_368_709_120,
        updatedAt: expect.any(Date),
      });
    });

    it('should sync unlimited quota on subsequent logins when the claim is -1', async () => {
      const user = UserFactory.create({ oauthId: 'oauth-id', quotaSizeInBytes: 1_073_741_824 });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithStorageQuota);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ sub: user.oauthId!, immich_quota: -1 }),
      });
      mocks.user.getByOAuthId.mockResolvedValue(user);
      mocks.user.update.mockResolvedValue({ ...user, quotaSizeInBytes: null });
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.syncUsage).not.toHaveBeenCalled();
      expect(mocks.user.update).toHaveBeenCalledWith(user.id, {
        quotaSizeInBytes: null,
        updatedAt: expect.any(Date),
      });
    });

    it('should not sync the storage label on subsequent logins with the default claim', async () => {
      const user = UserFactory.create({ oauthId: 'oauth-id', storageLabel: 'custom-label' });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithAutoRegister);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ sub: user.oauthId!, preferred_username: 'idp-username' }),
      });
      mocks.user.getByOAuthId.mockResolvedValue(user);
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.update).not.toHaveBeenCalled();
      expect(mocks.user.getByStorageLabel).not.toHaveBeenCalled();
    });

    it('should sync the storage label on subsequent logins when a custom claim is configured', async () => {
      const user = UserFactory.create({ oauthId: 'oauth-id', storageLabel: 'custom-label' });

      mocks.systemMetadata.get.mockResolvedValue({
        oauth: { ...systemConfigStub.oauthWithAutoRegister.oauth, storageLabelClaim: 'immich_label' },
      });
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ sub: user.oauthId!, immich_label: 'synced-label' }),
      });
      mocks.user.getByOAuthId.mockResolvedValue(user);
      mocks.user.getByStorageLabel.mockResolvedValue(void 0);
      mocks.user.update.mockResolvedValue({ ...user, storageLabel: 'synced-label' });
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.update).toHaveBeenCalledWith(user.id, {
        storageLabel: 'synced-label',
        updatedAt: expect.any(Date),
      });
    });

    it('should sync a storage label with dots on subsequent logins when a custom claim is configured', async () => {
      const user = UserFactory.create({ oauthId: 'oauth-id', storageLabel: 'custom-label' });

      mocks.systemMetadata.get.mockResolvedValue({
        oauth: { ...systemConfigStub.oauthWithAutoRegister.oauth, storageLabelClaim: 'immich_label' },
      });
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ sub: user.oauthId!, immich_label: 'synced.label' }),
      });
      mocks.user.getByOAuthId.mockResolvedValue(user);
      mocks.user.getByStorageLabel.mockResolvedValue(void 0);
      mocks.user.update.mockResolvedValue({ ...user, storageLabel: 'synced-label' });
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.update).toHaveBeenCalledWith(user.id, {
        storageLabel: 'synced.label',
        updatedAt: expect.any(Date),
      });
    });

    it('should sync an empty storage label as null on subsequent logins when a custom claim is configured', async () => {
      const user = UserFactory.create({ oauthId: 'oauth-id', storageLabel: 'custom-label' });

      mocks.systemMetadata.get.mockResolvedValue({
        oauth: { ...systemConfigStub.oauthWithAutoRegister.oauth, storageLabelClaim: 'immich_label' },
      });
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ sub: user.oauthId!, immich_label: '' }),
      });
      mocks.user.getByOAuthId.mockResolvedValue(user);
      mocks.user.getByStorageLabel.mockResolvedValue(void 0);
      mocks.user.update.mockResolvedValue(user);
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.update).toHaveBeenCalledWith(user.id, {
        storageLabel: null,
        updatedAt: expect.any(Date),
      });
    });

    it('should promote an existing user to admin if the role claim contains admin on login', async () => {
      const oauthId = 'oauth-id';
      const user = UserFactory.create({ isAdmin: false, oauthId });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ sub: oauthId, immich_role: 'admin' }),
      });
      mocks.user.getByOAuthId.mockResolvedValue(user);
      mocks.user.update.mockResolvedValue({ ...user, isAdmin: true });
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.update).toHaveBeenCalledWith(user.id, { isAdmin: true });
    });

    it('should demote an existing admin if the role claim only contains user on login', async () => {
      const oauthId = 'oauth-id';
      const user = UserFactory.create({ isAdmin: true, oauthId });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ sub: oauthId, immich_role: ['user'] }),
      });
      mocks.user.getByOAuthId.mockResolvedValue(user);
      mocks.user.update.mockResolvedValue({ ...user, isAdmin: false });
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.update).toHaveBeenCalledWith(user.id, { isAdmin: false });
    });

    it('should not change isAdmin for an existing user if the role claim is blank', async () => {
      const oauthId = 'oauth-id';
      const user = UserFactory.create({ isAdmin: true, oauthId });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ sub: oauthId }),
      });
      mocks.user.getByOAuthId.mockResolvedValue(user);
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.update).not.toHaveBeenCalled();
    });

    it('should not update claims on subsequent logins when they are absent from the profile', async () => {
      const user = UserFactory.create({ oauthId: 'oauth-id', isAdmin: true, quotaSizeInBytes: 1_073_741_824 });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithStorageQuota);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ sub: user.oauthId! }),
      });
      mocks.user.getByOAuthId.mockResolvedValue(user);
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.update).not.toHaveBeenCalled();
      expect(mocks.user.syncUsage).not.toHaveBeenCalled();
    });

    // TODO re-enable in v4
    it.skip('should update quota to default value on subsequent logins when it is absent from the profile', async () => {
      const user = UserFactory.create({ oauthId: 'oauth-id' });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithStorageQuota);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: OAuthProfileFactory.create({ sub: user.oauthId! }),
      });
      mocks.user.getByOAuthId.mockResolvedValue(user);
      mocks.user.update.mockResolvedValueOnce({ ...user, quotaSizeInBytes: null });
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.update).toHaveBeenCalledWith(
        user.id,
        expect.objectContaining({ quotaSizeInBytes: 1_073_741_824 }),
      );
    });

    it('should re-evaluate the role claim for a user linked by email', async () => {
      const user = UserFactory.create({ isAdmin: false });
      const rawProfile = OAuthProfileFactory.create({ immich_role: 'admin' });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile });
      mocks.user.getByEmail.mockResolvedValue(user);
      mocks.user.update.mockResolvedValueOnce({ ...user, oauthId: rawProfile.sub });
      mocks.user.update.mockResolvedValueOnce({ ...user, oauthId: rawProfile.sub, isAdmin: true });
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foobar' },
        {},
        loginDetails,
      );

      expect(mocks.user.update).toHaveBeenCalledWith(user.id, { oauthId: rawProfile.sub });
      expect(mocks.user.update).toHaveBeenCalledWith(user.id, { isAdmin: true });
    });
  });

  describe('link', () => {
    it('should link an account', async () => {
      const user = UserFactory.create();
      const auth = AuthFactory.from(user).apiKey({ permissions: [] }).build();
      const rawProfile = OAuthProfileFactory.create();

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.enabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile });
      mocks.user.update.mockResolvedValue(user);

      await sut.link(
        auth,
        { url: 'http://immich/user-settings?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
      );

      expect(mocks.user.update).toHaveBeenCalledWith(auth.user.id, { oauthId: rawProfile.sub });
    });

    it('should link an account and update the session with the oauthSid', async () => {
      const user = UserFactory.create();
      const session = SessionFactory.create();
      const auth = AuthFactory.from(user).session(session).build();

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.enabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: { sub: 'sub' },
        sid: session.oauthSid ?? undefined,
        idToken: session.oauthBearerToken ?? undefined,
      });
      mocks.user.update.mockResolvedValue(user);
      mocks.session.update.mockResolvedValue(session);

      await sut.link(
        auth,
        { url: 'http://immich/user-settings?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
      );

      expect(mocks.session.update).toHaveBeenCalledWith(session.id, {
        oauthSid: session.oauthSid,
        oauthBearerToken: session.oauthBearerToken,
      });
      expect(mocks.user.update).toHaveBeenCalledWith(auth.user.id, { oauthId: 'sub' });
    });

    it('should tell the user about the linked account', async () => {
      const user = UserFactory.create();
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.enabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile: OAuthProfileFactory.create() });
      mocks.user.update.mockResolvedValue(user);

      await sut.link(
        AuthFactory.create(user),
        { url: 'http://immich/user-settings?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
      );

      expectResourceEvents(mocks, { userIds: [user.id], changed: [Resource.myUser()] });
    });

    it('should not link an already linked oauth.sub', async () => {
      const authUser = UserFactory.create();
      const authApiKey = ApiKeyFactory.create({ permissions: [] });
      const auth = { user: authUser, apiKey: authApiKey };

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.enabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile: OAuthProfileFactory.create() });
      mocks.user.getByOAuthId.mockResolvedValue({ id: 'other-user' } as UserAdmin);

      await expect(
        sut.link(auth, { url: 'http://immich/user-settings?code=abc123', state: 'xyz789', codeVerifier: 'foo' }, {}),
      ).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.user.update).not.toHaveBeenCalled();
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });
  });

  describe('unlink', () => {
    it('should unlink an account', async () => {
      const user = UserFactory.create();
      const auth = AuthFactory.from(user).apiKey({ permissions: [] }).build();

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.enabled);
      mocks.user.update.mockResolvedValue(user);

      await sut.unlink(auth);

      expect(mocks.user.update).toHaveBeenCalledWith(auth.user.id, { oauthId: null });
    });

    it('should unlink an account and remove the OAuth data from the session', async () => {
      const user = UserFactory.create();
      const session = SessionFactory.create();
      const auth = AuthFactory.from(user).session(session).build();

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.enabled);
      mocks.session.update.mockResolvedValue(session);
      mocks.user.update.mockResolvedValue(user);

      await sut.unlink(auth);

      expect(mocks.session.update).toHaveBeenCalledWith(session.id, { oauthSid: null, oauthBearerToken: null });
      expect(mocks.user.update).toHaveBeenCalledWith(auth.user.id, { oauthId: null });
    });

    it('should tell the user about the unlinked account', async () => {
      const user = UserFactory.create();
      mocks.user.update.mockResolvedValue(user);

      await sut.unlink(AuthFactory.create(user));

      expectResourceEvents(mocks, { userIds: [user.id], changed: [Resource.myUser()] });
    });
  });

  describe('setupPinCode', () => {
    it('should setup a PIN code', async () => {
      const user = UserFactory.create();
      const auth = AuthFactory.create(user);
      const dto = { pinCode: '123456' };

      mocks.user.getForPinCode.mockResolvedValue({ pinCode: null, password: '' });
      mocks.user.update.mockResolvedValue(user);

      await sut.setupPinCode(auth, dto);

      expect(mocks.user.getForPinCode).toHaveBeenCalledWith(user.id);
      expect(mocks.crypto.hashBcrypt).toHaveBeenCalledWith('123456', SALT_ROUNDS);
      expect(mocks.user.update).toHaveBeenCalledWith(user.id, { pinCode: expect.any(String) });
    });

    it('should tell the user about the new PIN code', async () => {
      const user = UserFactory.create();
      mocks.user.getForPinCode.mockResolvedValue({ pinCode: null, password: '' });
      mocks.user.update.mockResolvedValue(user);

      await sut.setupPinCode(AuthFactory.create(user), { pinCode: '123456' });

      expectResourceEvents(mocks, { userIds: [user.id], changed: [Resource.authStatus()] });
    });

    it('should fail if the user already has a PIN code', async () => {
      const user = UserFactory.create();
      const auth = AuthFactory.create(user);

      mocks.user.getForPinCode.mockResolvedValue({ pinCode: '123456 (hashed)', password: '' });

      await expect(sut.setupPinCode(auth, { pinCode: '123456' })).rejects.toThrow('User already has a PIN code');
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });
  });

  describe('changePinCode', () => {
    it('should change the PIN code', async () => {
      const user = UserFactory.create();
      const auth = AuthFactory.create(user);
      const dto = { pinCode: '123456', newPinCode: '012345' };

      mocks.user.getForPinCode.mockResolvedValue({ pinCode: '123456 (hashed)', password: '' });
      mocks.user.update.mockResolvedValue(user);
      mocks.crypto.compareBcrypt.mockImplementation((a, b) => `${a} (hashed)` === b);

      await sut.changePinCode(auth, dto);

      expect(mocks.crypto.compareBcrypt).toHaveBeenCalledWith('123456', '123456 (hashed)');
      expect(mocks.user.update).toHaveBeenCalledWith(user.id, { pinCode: '012345 (hashed)' });
    });

    it('should fail if the PIN code does not match', async () => {
      const user = UserFactory.create();
      mocks.user.getForPinCode.mockResolvedValue({ pinCode: '123456 (hashed)', password: '' });
      mocks.crypto.compareBcrypt.mockImplementation((a, b) => `${a} (hashed)` === b);

      await expect(
        sut.changePinCode(AuthFactory.create(user), { pinCode: '000000', newPinCode: '012345' }),
      ).rejects.toThrow('Wrong PIN code');
    });
  });

  describe('resetPinCode', () => {
    it('should reset the PIN code', async () => {
      const currentSession = SessionFactory.create();
      const user = UserFactory.create();
      mocks.user.getForPinCode.mockResolvedValue({ pinCode: '123456 (hashed)', password: '' });
      mocks.crypto.compareBcrypt.mockImplementation((a, b) => `${a} (hashed)` === b);
      mocks.session.lockAll.mockResolvedValue(void 0);
      mocks.session.update.mockResolvedValue(currentSession);

      await sut.resetPinCode(AuthFactory.create(user), { pinCode: '123456' });

      expect(mocks.user.update).toHaveBeenCalledWith(user.id, { pinCode: null });
      expect(mocks.session.lockAll).toHaveBeenCalledWith(user.id);
    });

    it('should tell the user about the removed PIN code', async () => {
      const user = UserFactory.create();
      mocks.user.getForPinCode.mockResolvedValue({ pinCode: '123456 (hashed)', password: '' });
      mocks.crypto.compareBcrypt.mockImplementation((a, b) => `${a} (hashed)` === b);
      mocks.session.lockAll.mockResolvedValue(void 0);

      await sut.resetPinCode(AuthFactory.create(user), { pinCode: '123456' });

      expectResourceEvents(mocks, { userIds: [user.id], changed: [Resource.authStatus()] });
    });

    it('should throw if the PIN code does not match', async () => {
      const user = UserFactory.create();
      mocks.user.getForPinCode.mockResolvedValue({ pinCode: '123456 (hashed)', password: '' });
      mocks.crypto.compareBcrypt.mockImplementation((a, b) => `${a} (hashed)` === b);

      await expect(sut.resetPinCode(AuthFactory.create(user), { pinCode: '000000' })).rejects.toThrow('Wrong PIN code');
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });
  });

  describe('unlockSession', () => {
    it('should tell the user about the unlocked session', async () => {
      const user = UserFactory.create();
      const session = SessionFactory.create({ userId: user.id });
      mocks.user.getForPinCode.mockResolvedValue({ pinCode: '123456 (hashed)', password: '' });
      mocks.crypto.compareBcrypt.mockImplementation((a, b) => `${a} (hashed)` === b);
      mocks.session.update.mockResolvedValue(session);

      await sut.unlockSession(AuthFactory.from(user).session(session).build(), { pinCode: '123456' });

      expectResourceEvents(mocks, { userIds: [user.id], changed: [Resource.authStatus()] });
    });

    it('should not unlock with a wrong PIN code', async () => {
      const auth = AuthFactory.from().session().build();
      mocks.user.getForPinCode.mockResolvedValue({ pinCode: '123456 (hashed)', password: '' });
      mocks.crypto.compareBcrypt.mockImplementation((a, b) => `${a} (hashed)` === b);

      await expect(sut.unlockSession(auth, { pinCode: '000000' })).rejects.toThrow('Wrong PIN code');

      expect(mocks.session.update).not.toHaveBeenCalled();
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });
  });

  describe('lockSession', () => {
    it('should tell the user about the locked session', async () => {
      const user = UserFactory.create();
      const session = SessionFactory.create({ userId: user.id });
      mocks.session.update.mockResolvedValue(session);

      await sut.lockSession(AuthFactory.from(user).session(session).build());

      expectResourceEvents(mocks, { userIds: [user.id], changed: [Resource.authStatus()] });
    });

    it('should require a session', async () => {
      await expect(sut.lockSession(AuthFactory.create())).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.session.update).not.toHaveBeenCalled();
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should reset the PIN code using password', async () => {
      const user = factory.userAdmin();
      mocks.user.getForPinCode.mockResolvedValue({ pinCode: '123456 (hashed)', password: 'password (hashed)' });
      mocks.crypto.compareBcrypt.mockImplementation((a, b) => `${a} (hashed)` === b);
      mocks.session.lockAll.mockResolvedValue(void 0);

      await sut.resetPinCode(factory.auth({ user }), { password: 'password' });

      expect(mocks.user.update).toHaveBeenCalledWith(user.id, { pinCode: null });
      expect(mocks.session.lockAll).toHaveBeenCalledWith(user.id);
    });

    it('should throw if no pinCode and no password provided', async () => {
      const user = factory.userAdmin();
      mocks.user.getForPinCode.mockResolvedValue({ pinCode: '123456 (hashed)', password: '' });

      await expect(sut.resetPinCode(factory.auth({ user }), {})).rejects.toThrow(
        'Either password or pinCode is required',
      );
    });

    it('should throw if user does not have a PIN code', async () => {
      const user = factory.userAdmin();
      mocks.user.getForPinCode.mockResolvedValue({ pinCode: null, password: '' });

      await expect(sut.resetPinCode(factory.auth({ user }), { pinCode: '123456' })).rejects.toThrow(
        'User does not have a PIN code',
      );
    });

    it('should throw if the password does not match', async () => {
      const user = factory.userAdmin();
      mocks.user.getForPinCode.mockResolvedValue({ pinCode: '123456 (hashed)', password: 'password (hashed)' });
      mocks.crypto.compareBcrypt.mockReturnValue(false);

      await expect(sut.resetPinCode(factory.auth({ user }), { password: 'wrong' })).rejects.toThrow('Wrong password');
    });
  });

  describe('setupPinCode', () => {
    it('should throw if user is not found', async () => {
      const user = factory.userAdmin();
      const auth = factory.auth({ user });

      mocks.user.getForPinCode.mockResolvedValue(void 0 as any);

      await expect(sut.setupPinCode(auth, { pinCode: '123456' })).rejects.toBeInstanceOf(UnauthorizedException);
    });
  });

  // NOTE: the "admin setup is disabled" guard moved out of AuthService in upstream #30311.
  // It is now enforced by AuthGuard via `@Authenticated({ public: true, setup: true })` on
  // POST /auth/admin-sign-up, and covered by auth.guard.spec.ts + a medium test upstream.

  describe('getAuthStatus', () => {
    it('should return the auth status for a user with a PIN code', async () => {
      const user = factory.userAdmin();
      const auth = factory.auth({ user, session: { id: newUuid() } });
      auth.session!.hasElevatedPermission = true;

      mocks.user.getForPinCode.mockResolvedValue({ pinCode: 'hashed-pin', password: 'hashed-password' });
      mocks.session.get.mockResolvedValue({
        ...factory.session(),
        expiresAt: new Date('2025-01-01'),
        pinExpiresAt: new Date('2025-01-01'),
      });

      const result = await sut.getAuthStatus(auth);

      expect(result).toEqual({
        pinCode: true,
        password: true,
        isElevated: true,
        expiresAt: new Date('2025-01-01').toISOString(),
        pinExpiresAt: new Date('2025-01-01').toISOString(),
      });
    });

    it('should return the auth status for a user without a PIN code', async () => {
      const user = factory.userAdmin();
      const auth = factory.auth({ user });

      mocks.user.getForPinCode.mockResolvedValue({ pinCode: null, password: '' });

      const result = await sut.getAuthStatus(auth);

      expect(result).toEqual({
        pinCode: false,
        password: false,
        isElevated: false,
        expiresAt: undefined,
        pinExpiresAt: undefined,
      });
    });

    it('should throw if user is not found', async () => {
      const auth = factory.auth();
      mocks.user.getForPinCode.mockResolvedValue(void 0 as any);

      await expect(sut.getAuthStatus(auth)).rejects.toBeInstanceOf(UnauthorizedException);
    });
  });

  describe('unlockSession', () => {
    it('should unlock the session with a valid PIN code', async () => {
      const user = factory.userAdmin();
      const sessionId = newUuid();
      const auth = factory.auth({ user, session: { id: sessionId } });

      mocks.user.getForPinCode.mockResolvedValue({ pinCode: '123456 (hashed)', password: '' });
      mocks.crypto.compareBcrypt.mockImplementation((a, b) => `${a} (hashed)` === b);
      mocks.session.update.mockResolvedValue(factory.session());

      await sut.unlockSession(auth, { pinCode: '123456' });

      expect(mocks.session.update).toHaveBeenCalledWith(sessionId, {
        pinExpiresAt: expect.any(Date),
      });
    });

    it('should throw if no session is present', async () => {
      const auth = factory.auth();

      await expect(sut.unlockSession(auth, { pinCode: '123456' })).rejects.toThrow(
        'This endpoint can only be used with a session token',
      );
    });

    it('should throw if pin code is wrong', async () => {
      const user = factory.userAdmin();
      const auth = factory.auth({ user, session: { id: newUuid() } });

      mocks.user.getForPinCode.mockResolvedValue({ pinCode: '123456 (hashed)', password: '' });
      mocks.crypto.compareBcrypt.mockReturnValue(false);

      await expect(sut.unlockSession(auth, { pinCode: '000000' })).rejects.toThrow('Wrong PIN code');
    });
  });

  describe('lockSession', () => {
    it('should lock the session', async () => {
      const sessionId = newUuid();
      const auth = factory.auth({ session: { id: sessionId } });
      mocks.session.update.mockResolvedValue(factory.session());

      await sut.lockSession(auth);

      expect(mocks.session.update).toHaveBeenCalledWith(sessionId, { pinExpiresAt: null });
    });

    it('should throw if no session is present', async () => {
      const auth = factory.auth();

      await expect(sut.lockSession(auth)).rejects.toThrow('This endpoint can only be used with a session token');
    });
  });

  describe('validate - session with elevated permission', () => {
    it('should return hasElevatedPermission true when pinExpiresAt is in the future', async () => {
      const session = factory.session({ updatedAt: new Date() });
      const futureDate = DateTime.now().plus({ minutes: 10 }).toJSDate();
      const sessionWithToken = {
        id: session.id,
        updatedAt: session.updatedAt,
        user: factory.authUser(),
        pinExpiresAt: futureDate,
        appVersion: null,
      };

      mocks.session.getByToken.mockResolvedValue(sessionWithToken);

      const result = await sut.authenticate({
        headers: { 'x-immich-user-token': 'auth_token' },
        queryParams: {},
        metadata: { adminRoute: false, sharedLinkRoute: false, uri: 'test', method: 'GET' },
      });

      expect(result.session?.hasElevatedPermission).toBe(true);
    });

    it('should return hasElevatedPermission false when pinExpiresAt is in the past', async () => {
      const session = factory.session({ updatedAt: new Date() });
      const pastDate = DateTime.now().minus({ minutes: 10 }).toJSDate();
      const sessionWithToken = {
        id: session.id,
        updatedAt: session.updatedAt,
        user: factory.authUser(),
        pinExpiresAt: pastDate,
        appVersion: null,
      };

      mocks.session.getByToken.mockResolvedValue(sessionWithToken);

      const result = await sut.authenticate({
        headers: { 'x-immich-user-token': 'auth_token' },
        queryParams: {},
        metadata: { adminRoute: false, sharedLinkRoute: false, uri: 'test', method: 'GET' },
      });

      expect(result.session?.hasElevatedPermission).toBe(false);
    });

    it('should extend pinExpiresAt when within 5 minutes of expiry', async () => {
      const session = factory.session({ updatedAt: new Date() });
      const nearExpiry = DateTime.now().plus({ minutes: 3 }).toJSDate();
      const sessionWithToken = {
        id: session.id,
        updatedAt: session.updatedAt,
        user: factory.authUser(),
        pinExpiresAt: nearExpiry,
        appVersion: null,
      };

      mocks.session.getByToken.mockResolvedValue(sessionWithToken);
      mocks.session.update.mockResolvedValue(session);

      await sut.authenticate({
        headers: { 'x-immich-user-token': 'auth_token' },
        queryParams: {},
        metadata: { adminRoute: false, sharedLinkRoute: false, uri: 'test', method: 'GET' },
      });

      expect(mocks.session.update).toHaveBeenCalledWith(session.id, {
        pinExpiresAt: expect.any(Date),
      });
    });
  });

  describe('validate - query params', () => {
    it('should validate using session key query param', async () => {
      const session = factory.session();
      const sessionWithToken = {
        id: session.id,
        updatedAt: session.updatedAt,
        user: factory.authUser(),
        pinExpiresAt: null,
        appVersion: null,
      };

      mocks.session.getByToken.mockResolvedValue(sessionWithToken);

      await expect(
        sut.authenticate({
          headers: {},
          queryParams: { sessionKey: 'session_token' },
          metadata: { adminRoute: false, sharedLinkRoute: false, uri: 'test', method: 'GET' },
        }),
      ).resolves.toEqual({
        stockClient: true,
        user: sessionWithToken.user,
        session: {
          id: session.id,
          explicit: true,
          hasElevatedPermission: false,
        },
      });
    });

    it('should validate using api key query param', async () => {
      const authUser = factory.authUser();
      const authApiKey = factory.authApiKey({ permissions: [Permission.All] });

      mocks.apiKey.getKey.mockResolvedValue({ ...authApiKey, user: authUser });

      await expect(
        sut.authenticate({
          headers: {},
          queryParams: { apiKey: 'my_api_key' },
          metadata: { adminRoute: false, sharedLinkRoute: false, uri: 'test', method: 'GET' },
        }),
      ).resolves.toEqual({ stockClient: true, user: authUser, apiKey: expect.objectContaining(authApiKey) });
    });

    it('should validate shared link key from query params', async () => {
      const user = factory.userAdmin();
      const sharedLink = { ...sharedLinkStub.valid, user } as any;

      mocks.sharedLink.getByKey.mockResolvedValue(sharedLink);

      await expect(
        sut.authenticate({
          headers: {},
          queryParams: { key: sharedLink.key.toString('base64url') },
          metadata: { adminRoute: false, sharedLinkRoute: true, uri: 'test', method: 'GET' },
        }),
      ).resolves.toEqual({ stockClient: true, user, sharedLink });
    });
  });

  describe('callback - state and codeVerifier from cookies', () => {
    it('should throw if state is missing from both dto and cookies', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);

      await expect(sut.callback({ url: 'http://test', codeVerifier: 'foo' }, {}, loginDetails)).rejects.toThrow(
        'OAuth state is missing',
      );
    });

    it('should throw if code verifier is missing from both dto and cookies', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);

      await expect(sut.callback({ url: 'http://test', state: 'foo' }, {}, loginDetails)).rejects.toThrow(
        'OAuth code verifier is missing',
      );
    });

    it('should use state from cookie when not in dto', async () => {
      const oauthId = 'oauth-id';
      const user = factory.userAdmin({ oauthId });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile: { sub: oauthId } });
      mocks.user.getByOAuthId.mockResolvedValue(user);
      mocks.session.create.mockResolvedValue(factory.session());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', codeVerifier: 'foo' },
        { cookie: 'immich_oauth_state=cookie-state' },
        loginDetails,
      );

      expect(mocks.oauth.getProfileAndOAuthSid).toHaveBeenCalledWith(
        expect.anything(),
        expect.any(String),
        'cookie-state',
        'foo',
      );
    });

    it('should use code verifier from cookie when not in dto', async () => {
      const oauthId = 'oauth-id';
      const user = factory.userAdmin({ oauthId });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile: { sub: oauthId } });
      mocks.user.getByOAuthId.mockResolvedValue(user);
      mocks.session.create.mockResolvedValue(factory.session());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'foo' },
        { cookie: 'immich_oauth_code_verifier=cookie-verifier' },
        loginDetails,
      );

      expect(mocks.oauth.getProfileAndOAuthSid).toHaveBeenCalledWith(
        expect.anything(),
        expect.any(String),
        'foo',
        'cookie-verifier',
      );
    });
  });

  describe('link - state and codeVerifier validation', () => {
    it('should throw if state is missing', async () => {
      const auth = factory.auth();

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.enabled);

      await expect(
        sut.link(auth, { url: 'http://immich/user-settings?code=abc123', codeVerifier: 'foo' }, {}),
      ).rejects.toThrow('OAuth state is missing');
    });

    it('should throw if code verifier is missing', async () => {
      const auth = factory.auth();

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.enabled);

      await expect(
        sut.link(auth, { url: 'http://immich/user-settings?code=abc123', state: 'foo' }, {}),
      ).rejects.toThrow('OAuth code verifier is missing');
    });

    it('should allow linking when duplicate is the same user', async () => {
      const oauthId = 'oauth-id';
      const user = factory.userAdmin({ oauthId });
      const auth = factory.auth({ user, apiKey: { permissions: [] } });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.enabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile: { sub: oauthId } });
      mocks.user.getByOAuthId.mockResolvedValue(user as any);
      mocks.user.update.mockResolvedValue(user);

      await sut.link(
        auth,
        { url: 'http://immich/user-settings?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
      );

      expect(mocks.user.update).toHaveBeenCalledWith(auth.user.id, { oauthId: user.oauthId });
    });
  });

  describe('callback - profile name handling', () => {
    it('should use given_name and family_name when name is not available', async () => {
      const oauthId = 'oauth-id';
      const user = factory.userAdmin({ oauthId });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.enabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: {
          sub: oauthId,
          email: user.email,
          given_name: 'John',
          family_name: 'Doe',
        },
      });
      mocks.user.getByEmail.mockResolvedValue(void 0);
      mocks.user.getAdmin.mockResolvedValue(factory.userAdmin({ isAdmin: true }));
      mocks.user.create.mockResolvedValue(user);
      mocks.session.create.mockResolvedValue(factory.session());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.create).toHaveBeenCalledWith(expect.objectContaining({ name: 'John Doe' }));
    });

    it('should use profile name when available', async () => {
      const oauthId = 'oauth-id';
      const user = factory.userAdmin({ oauthId });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.enabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: {
          sub: oauthId,
          email: user.email,
          name: 'Full Name',
          given_name: 'John',
          family_name: 'Doe',
        },
      });
      mocks.user.getByEmail.mockResolvedValue(void 0);
      mocks.user.getAdmin.mockResolvedValue(factory.userAdmin({ isAdmin: true }));
      mocks.user.create.mockResolvedValue(user);
      mocks.session.create.mockResolvedValue(factory.session());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.user.create).toHaveBeenCalledWith(expect.objectContaining({ name: 'Full Name' }));
    });
  });

  describe('callback - profile picture error handling', () => {
    it('should handle errors when syncing profile picture', async () => {
      const oauthId = 'oauth-id';
      const user = factory.userAdmin({ oauthId });

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: {
          sub: oauthId,
          email: user.email,
          picture: 'https://auth.immich.cloud/profiles/1.jpg',
        },
      });
      mocks.user.getByOAuthId.mockResolvedValue(user);
      mocks.oauth.getProfilePicture.mockRejectedValue(new Error('network error'));
      mocks.session.create.mockResolvedValue(factory.session());

      // should not throw - the error is caught and logged
      await expect(
        sut.callback(
          { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
          {},
          loginDetails,
        ),
      ).resolves.toBeDefined();
    });

    it('should queue file deletion for old profile path', async () => {
      const fileId = newUuid();
      const oauthId = 'oauth-id';
      const user = factory.userAdmin({ oauthId, profileImagePath: '/old/profile.jpg' });
      // Need profileImagePath to be empty for syncProfilePicture to be called
      const userNoProfile = { ...user, profileImagePath: '' };

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({
        rawProfile: {
          sub: oauthId,
          email: userNoProfile.email,
          picture: 'https://auth.immich.cloud/profiles/1.jpg',
        },
      });
      mocks.user.getByOAuthId.mockResolvedValue(userNoProfile);
      mocks.crypto.randomUUID.mockReturnValue(fileId);
      mocks.oauth.getProfilePicture.mockResolvedValue(new Uint8Array([1, 2, 3]).buffer);
      mocks.user.update.mockResolvedValue(userNoProfile);
      mocks.session.create.mockResolvedValue(factory.session());

      await sut.callback(
        { url: 'http://immich/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      // no old path so no file delete should be queued
      expect(mocks.job.queue).not.toHaveBeenCalledWith(expect.objectContaining({ name: JobName.FileDelete }));
    });
  });

  describe('logout - oauth logout endpoint returns empty', () => {
    it('should return login URL when oauth logout endpoint is empty', async () => {
      const auth = factory.auth();

      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.enabled);
      mocks.oauth.getLogoutEndpoint.mockResolvedValue('');

      await expect(sut.logout(auth, AuthType.OAuth)).resolves.toEqual({
        successful: true,
        redirectUri: '/auth/login?autoLaunch=0',
      });
    });
  });

  describe('validate - session token header', () => {
    it('should validate using x-immich-session-token header', async () => {
      const session = factory.session();
      const sessionWithToken = {
        id: session.id,
        updatedAt: session.updatedAt,
        user: factory.authUser(),
        pinExpiresAt: null,
        appVersion: null,
      };

      mocks.session.getByToken.mockResolvedValue(sessionWithToken);

      await expect(
        sut.authenticate({
          headers: { 'x-immich-session-token': 'session_token' },
          queryParams: {},
          metadata: { adminRoute: false, sharedLinkRoute: false, uri: 'test', method: 'GET' },
        }),
      ).resolves.toEqual({
        stockClient: true,
        user: sessionWithToken.user,
        session: {
          id: session.id,
          explicit: true,
          hasElevatedPermission: false,
        },
      });
    });
  });

  describe('resolveRedirectUri (via callback)', () => {
    // Both the legacy and the branded scheme must map onto the https override,
    // so an old app and a new app can both talk to the same server.
    for (const url of [
      'app.immich:/oauth-callback?code=abc123',
      'app.immich://oauth-callback?code=abc123',
      'app.immich:///oauth-callback?code=abc123',
      'de.opennoodle.gallery:/oauth-callback?code=abc123',
      'de.opennoodle.gallery://oauth-callback?code=abc123',
      'de.opennoodle.gallery:///oauth-callback?code=abc123',
      'com.example.fork:///oauth-callback?code=abc123',
    ]) {
      it(`should apply the mobile redirect override to ${url}`, async () => {
        mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithMobileOverride);
        mocks.user.getByOAuthId.mockResolvedValue(UserFactory.create());
        mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile: OAuthProfileFactory.create() });
        mocks.session.create.mockResolvedValue(SessionFactory.create());

        await sut.callback({ url, state: 'xyz789', codeVerifier: 'foo' }, {}, loginDetails);

        expect(mocks.oauth.getProfileAndOAuthSid).toHaveBeenCalledWith(
          expect.objectContaining({}),
          'http://mobile-redirect?code=abc123',
          'xyz789',
          'foo',
        );
      });
    }

    // The web login flow shares this code path. An https callback must pass through untouched.
    it('should not rewrite an https callback url even when the override is enabled', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithMobileOverride);
      mocks.user.getByOAuthId.mockResolvedValue(UserFactory.create());
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile: OAuthProfileFactory.create() });
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'https://gallery.example.com/auth/login?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.oauth.getProfileAndOAuthSid).toHaveBeenCalledWith(
        expect.objectContaining({}),
        'https://gallery.example.com/auth/login?code=abc123',
        'xyz789',
        'foo',
      );
    });

    // A path that merely starts with /oauth-callback must not be partially rewritten.
    it('should not rewrite a lookalike path', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithMobileOverride);
      mocks.user.getByOAuthId.mockResolvedValue(UserFactory.create());
      mocks.oauth.getProfileAndOAuthSid.mockResolvedValue({ rawProfile: OAuthProfileFactory.create() });
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await sut.callback(
        { url: 'app.immich:///oauth-callback-not-really?code=abc123', state: 'xyz789', codeVerifier: 'foo' },
        {},
        loginDetails,
      );

      expect(mocks.oauth.getProfileAndOAuthSid).toHaveBeenCalledWith(
        expect.objectContaining({}),
        'app.immich:///oauth-callback-not-really?code=abc123',
        'xyz789',
        'foo',
      );
    });
  });

  describe('authorize with redirect override', () => {
    it('should send the branded redirect uri straight through when the override is disabled', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthEnabled);
      mocks.oauth.authorize.mockResolvedValue({ url: 'http://idp/authorize', state: 's', codeVerifier: 'v' });

      await sut.authorize({ redirectUri: 'de.opennoodle.gallery:///oauth-callback' });

      expect(mocks.oauth.authorize).toHaveBeenCalledWith(
        expect.objectContaining({}),
        'de.opennoodle.gallery:///oauth-callback',
        undefined,
        undefined,
      );
    });

    it('should swap a branded redirect uri for the override when it is enabled', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.oauthWithMobileOverride);
      mocks.oauth.authorize.mockResolvedValue({ url: 'http://idp/authorize', state: 's', codeVerifier: 'v' });

      await sut.authorize({ redirectUri: 'de.opennoodle.gallery:///oauth-callback' });

      expect(mocks.oauth.authorize).toHaveBeenCalledWith(
        expect.objectContaining({}),
        'http://mobile-redirect',
        undefined,
        undefined,
      );
    });
  });

  describe('createCode', () => {
    const codeChallenge = 'E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM';

    it('should reject an api key', async () => {
      const auth = AuthFactory.from().apiKey().build();

      await expect(sut.createCode(auth, { codeChallenge })).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.authChallenge.create).not.toHaveBeenCalled();
    });

    it('should store the hashed code for the user', async () => {
      const auth = AuthFactory.from().session().build();
      mocks.authChallenge.create.mockResolvedValue({} as any);

      await expect(sut.createCode(auth, { codeChallenge })).resolves.toEqual({ code: 'cmFuZG9tLWJ5dGVz' });

      expect(mocks.authChallenge.create).toHaveBeenCalledWith({
        type: AuthChallengeType.AppLogin,
        challenge: 'Y21GdVpHOXRMV0o1ZEdWeiAoaGFzaGVkKQ',
        userId: auth.user.id,
        codeChallenge,
        expiresAt: expect.any(Date),
      });
    });
  });

  describe('exchangeCode', () => {
    const dto = { code: 'the-code', codeVerifier: 'v'.repeat(43) };

    it('should create a session for the user of the code', async () => {
      const user = UserFactory.create();
      mocks.authChallenge.consume.mockResolvedValue({ id: newUuid(), userId: user.id });
      mocks.user.get.mockResolvedValue(user);
      mocks.session.create.mockResolvedValue(SessionFactory.create());

      await expect(sut.exchangeCode(dto, loginDetails)).resolves.toEqual(
        expect.objectContaining({ accessToken: 'cmFuZG9tLWJ5dGVz', userId: user.id }),
      );

      expect(mocks.authChallenge.consume).toHaveBeenCalledWith({
        type: AuthChallengeType.AppLogin,
        challenge: 'dGhlLWNvZGUgKGhhc2hlZCk',
        codeChallenge: 'dnZ2dnZ2dnZ2dnZ2dnZ2dnZ2dnZ2dnZ2dnZ2dnZ2dnZ2dnZ2dnZ2dnZ2diAoaGFzaGVkKQ',
      });
      expect(mocks.session.create).toHaveBeenCalledWith(expect.objectContaining({ userId: user.id }));
    });

    it('should reject an unknown code', async () => {
      mocks.authChallenge.consume.mockResolvedValue(void 0);

      await expect(sut.exchangeCode(dto, loginDetails)).rejects.toBeInstanceOf(UnauthorizedException);

      expect(mocks.session.create).not.toHaveBeenCalled();
    });
  });
});
