import { CallHandler, ExecutionContext, ForbiddenException } from '@nestjs/common';
import { of } from 'rxjs';
import { DemoInterceptor } from 'src/middleware/demo.interceptor.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';

const createContext = (method: string, path: string, user?: { email: string; isAdmin?: boolean }) => {
  const request = {
    method,
    path,
    user: user ? { user: { email: user.email, isAdmin: user.isAdmin ?? false } } : undefined,
  };
  return {
    switchToHttp: () => ({ getRequest: () => request }),
  } as unknown as ExecutionContext;
};

describe('DemoInterceptor', () => {
  let interceptor: DemoInterceptor;
  let configRepository: { getEnv: ReturnType<typeof vi.fn> };
  let callHandler: CallHandler;

  beforeEach(() => {
    configRepository = { getEnv: vi.fn() };
    callHandler = { handle: vi.fn().mockReturnValue(of({})) };
    interceptor = new DemoInterceptor(configRepository as unknown as ConfigRepository);
  });

  it('should allow all requests when demo mode is off', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: false, email: '', password: '' } });
    const context = createContext('DELETE', '/api/assets', { email: 'demo@test.com' });
    interceptor.intercept(context, callHandler);
    expect(callHandler.handle).toHaveBeenCalled();
  });

  it('should block mutating requests for admin users in demo mode', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: true, email: 'demo@test.com', password: '' } });
    const context = createContext('DELETE', '/api/assets', { email: 'admin@test.com', isAdmin: true });

    expect(() => interceptor.intercept(context, callHandler)).toThrow(ForbiddenException);
    expect(callHandler.handle).not.toHaveBeenCalled();
  });

  it('should allow GET requests for admin users in demo mode', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: true, email: 'demo@test.com', password: '' } });
    const context = createContext('GET', '/api/admin/users', { email: 'admin@test.com', isAdmin: true });

    interceptor.intercept(context, callHandler);

    expect(callHandler.handle).toHaveBeenCalled();
  });

  it('should allow GET requests for demo user', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: true, email: 'demo@test.com', password: '' } });
    const context = createContext('GET', '/api/assets', { email: 'demo@test.com' });
    interceptor.intercept(context, callHandler);
    expect(callHandler.handle).toHaveBeenCalled();
  });

  it('should allow POST /search/metadata for demo user', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: true, email: 'demo@test.com', password: '' } });
    const context = createContext('POST', '/api/search/metadata', { email: 'demo@test.com' });
    interceptor.intercept(context, callHandler);
    expect(callHandler.handle).toHaveBeenCalled();
  });

  it('should block POST /assets for demo user', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: true, email: 'demo@test.com', password: '' } });
    const context = createContext('POST', '/api/assets', { email: 'demo@test.com' });
    expect(() => interceptor.intercept(context, callHandler)).toThrow(ForbiddenException);
  });

  it('should block DELETE requests for demo user', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: true, email: 'demo@test.com', password: '' } });
    const context = createContext('DELETE', '/api/assets', { email: 'demo@test.com' });
    expect(() => interceptor.intercept(context, callHandler)).toThrow(ForbiddenException);
  });

  it('should block PUT requests for demo user', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: true, email: 'demo@test.com', password: '' } });
    const context = createContext('PUT', '/api/assets', { email: 'demo@test.com' });
    expect(() => interceptor.intercept(context, callHandler)).toThrow(ForbiddenException);
  });

  it('should allow POST /download/info for demo user', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: true, email: 'demo@test.com', password: '' } });
    const context = createContext('POST', '/api/download/info', { email: 'demo@test.com' });
    interceptor.intercept(context, callHandler);
    expect(callHandler.handle).toHaveBeenCalled();
  });

  it('should allow POST /auth/logout for demo user', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: true, email: 'demo@test.com', password: '' } });
    const context = createContext('POST', '/api/auth/logout', { email: 'demo@test.com' });
    interceptor.intercept(context, callHandler);
    expect(callHandler.handle).toHaveBeenCalled();
  });

  it('should allow POST /auth/validateToken for demo user', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: true, email: 'demo@test.com', password: '' } });
    const context = createContext('POST', '/api/auth/validateToken', { email: 'demo@test.com' });
    interceptor.intercept(context, callHandler);
    expect(callHandler.handle).toHaveBeenCalled();
  });

  // Everyone shares this account: a visitor who changes its password or PIN locks out every other sign-in.
  it('should allow signing in and out, and no other auth write', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: true, email: 'demo@test.com', password: '' } });
    const user = { email: 'demo@test.com' };
    const allowed = [
      'login',
      'demo-login',
      'logout',
      'validateToken',
      'code',
      'exchange',
      'session/lock',
      'session/unlock',
    ];
    for (const route of allowed) {
      interceptor.intercept(createContext('POST', `/api/auth/${route}`, user), callHandler);
    }
    expect(callHandler.handle).toHaveBeenCalledTimes(allowed.length);

    for (const route of [
      'change-password',
      'Change-Password',
      'change-password/',
      'pin-code',
      'PIN-code',
      'admin-sign-up',
    ]) {
      expect(() => interceptor.intercept(createContext('POST', `/api/auth/${route}`, user), callHandler)).toThrow(
        ForbiddenException,
      );
    }
  });

  it('should allow PUT /users/me/preferences for demo user', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: true, email: 'demo@test.com', password: '' } });
    const context = createContext('PUT', '/api/users/me/preferences', { email: 'demo@test.com' });
    interceptor.intercept(context, callHandler);
    expect(callHandler.handle).toHaveBeenCalled();
  });

  it('should allow PUT /users/me/onboarding for demo user', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: true, email: 'demo@test.com', password: '' } });
    const context = createContext('PUT', '/api/users/me/onboarding', { email: 'demo@test.com' });
    interceptor.intercept(context, callHandler);
    expect(callHandler.handle).toHaveBeenCalled();
  });

  // The v4 web app sends PATCH for preferences; the prefix must not open the rest of the profile with it.
  it('should allow PATCH /users/me/preferences but no other PATCH for demo user', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: true, email: 'demo@test.com', password: '' } });
    const user = { email: 'demo@test.com' };
    interceptor.intercept(createContext('PATCH', '/api/users/me/preferences', user), callHandler);
    expect(callHandler.handle).toHaveBeenCalledTimes(1);

    for (const path of ['/api/users/me', '/api/assets', '/api/admin/config', '/api/albums/album-id']) {
      expect(() => interceptor.intercept(createContext('PATCH', path, user), callHandler)).toThrow(ForbiddenException);
    }
  });

  it('should allow the v4 reads that are POSTs, and none of their write siblings', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: true, email: 'demo@test.com', password: '' } });
    const user = { email: 'demo@test.com' };
    for (const path of [
      '/api/tags/assets/search',
      '/api/admin/config/storage-template/preview',
      '/api/assets/spaces',
    ]) {
      interceptor.intercept(createContext('POST', path, user), callHandler);
    }
    expect(callHandler.handle).toHaveBeenCalledTimes(3);

    for (const [method, path] of [
      ['POST', '/api/assets'],
      ['PUT', '/api/assets/spaces'],
      ['PUT', '/api/tags/assets'],
      ['DELETE', '/api/tags/assets'],
      ['POST', '/api/tags'],
      ['PUT', '/api/admin/config'],
      ['POST', '/api/admin/notifications/test-apprise'],
      ['POST', '/api/uploads'],
    ]) {
      expect(() => interceptor.intercept(createContext(method, path, user), callHandler)).toThrow(ForbiddenException);
    }
  });

  // The one POST that is a READ. Listing a person's cluster takes an exclude-list body, so it could not be a
  // GET; blocking it here is what made the Face Repair console's manual review page report an empty cluster
  // for every person on the demo. It is matched by exact anchored path, NOT by prefix like SAFE_POST_PREFIXES
  // above — the tests below are what hold that distinction in place.
  it('should allow the cluster-faces POST for demo user', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: true, email: 'demo@test.com', password: '' } });
    const context = createContext('POST', '/api/admin/face-repair/scan/person/person-id/cluster-faces', {
      email: 'demo@test.com',
    });
    interceptor.intercept(context, callHandler);
    expect(callHandler.handle).toHaveBeenCalled();
  });

  it('should still block every other face-repair POST for demo user', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: true, email: 'demo@test.com', password: '' } });
    for (const path of [
      '/api/admin/face-repair/resolve',
      '/api/admin/face-repair/scan',
      '/api/admin/face-repair/unconfirm',
      '/api/admin/face-repair/scan/person/person-id',
    ]) {
      expect(() => interceptor.intercept(createContext('POST', path, { email: 'demo@test.com' }), callHandler)).toThrow(
        ForbiddenException,
      );
    }
    expect(callHandler.handle).not.toHaveBeenCalled();
  });

  // Anchoring guard: a prefix match would open every path BELOW cluster-faces too.
  it('should block a path that merely starts with the cluster-faces route', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: true, email: 'demo@test.com', password: '' } });
    const context = createContext('POST', '/api/admin/face-repair/scan/person/person-id/cluster-faces/delete', {
      email: 'demo@test.com',
    });
    expect(() => interceptor.intercept(context, callHandler)).toThrow(ForbiddenException);
  });

  it('should not open the cluster-faces route to other mutating methods', () => {
    configRepository.getEnv.mockReturnValue({ demo: { enabled: true, email: 'demo@test.com', password: '' } });
    for (const method of ['DELETE', 'PUT', 'PATCH']) {
      const context = createContext(method, '/api/admin/face-repair/scan/person/person-id/cluster-faces', {
        email: 'demo@test.com',
      });
      expect(() => interceptor.intercept(context, callHandler)).toThrow(ForbiddenException);
    }
  });
});
