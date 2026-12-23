import request from 'supertest';
import { GalleryNotificationController } from 'src/gallery/controllers/gallery-notification.controller.js';
import { NotificationSettingsService } from 'src/gallery/services/notification-settings.service.js';
import { ControllerContext, controllerSetup, mockBaseService } from 'test/utils.js';

// The HTTP shape of specs/2026-12-14-mobile-notifications-design.md, "API contract".
describe(GalleryNotificationController.name, () => {
  let ctx: ControllerContext;
  const service = mockBaseService(NotificationSettingsService);

  beforeAll(async () => {
    ctx = await controllerSetup(GalleryNotificationController, [
      { provide: NotificationSettingsService, useValue: service },
    ]);
    return () => ctx.close();
  });

  beforeEach(() => {
    service.resetAllMocks();
    ctx.reset();
  });

  describe('POST /gallery/notifications/devices/check-in', () => {
    it('should be an authenticated route', async () => {
      await request(ctx.getHttpServer()).post('/gallery/notifications/devices/check-in').send({});
      expect(ctx.authenticate).toHaveBeenCalled();
    });

    it('answers 200 with registeredAt', async () => {
      service.checkIn.mockResolvedValue({ registeredAt: '2026-12-01T10:00:00.000Z' });
      const { status, body } = await request(ctx.getHttpServer())
        .post('/gallery/notifications/devices/check-in')
        .send({ platform: 'ios', permission: 'allowed' });
      expect(status).toBe(200);
      expect(body).toEqual({ registeredAt: '2026-12-01T10:00:00.000Z' });
      expect(service.checkIn).toHaveBeenCalledWith(undefined, { platform: 'ios', permission: 'allowed' });
    });

    it.each([
      ['an unknown platform', { platform: 'web', permission: 'allowed' }],
      ['an unknown permission', { platform: 'android', permission: 'maybe' }],
      ['a missing permission', { platform: 'android' }],
    ])('rejects %s', async (_label, body) => {
      const { status } = await request(ctx.getHttpServer()).post('/gallery/notifications/devices/check-in').send(body);
      expect(status).toBe(400);
      expect(service.checkIn).not.toHaveBeenCalled();
    });
  });

  describe('GET /gallery/notifications/preferences', () => {
    it('should be an authenticated route', async () => {
      await request(ctx.getHttpServer()).get('/gallery/notifications/preferences');
      expect(ctx.authenticate).toHaveBeenCalled();
    });

    it('answers the kinds', async () => {
      const kinds = [{ kind: 'memory', value: 'weekly', allowedValues: ['daily', 'weekly', 'off'], default: 'weekly' }];
      service.getPreferences.mockResolvedValue({ kinds });
      const { status, body } = await request(ctx.getHttpServer()).get('/gallery/notifications/preferences');
      expect(status).toBe(200);
      expect(body).toEqual({ kinds });
    });
  });

  describe('PATCH /gallery/notifications/preferences', () => {
    it('should be an authenticated route', async () => {
      await request(ctx.getHttpServer()).patch('/gallery/notifications/preferences').send({ values: {} });
      expect(ctx.authenticate).toHaveBeenCalled();
    });

    it('passes the partial map to the service', async () => {
      service.updatePreferences.mockResolvedValue({ kinds: [] });
      const { status } = await request(ctx.getHttpServer())
        .patch('/gallery/notifications/preferences')
        .send({ values: { memory: 'daily' } });
      expect(status).toBe(200);
      expect(service.updatePreferences).toHaveBeenCalledWith(undefined, { values: { memory: 'daily' } });
    });

    it.each([
      ['no values', {}],
      ['a value that is not a string', { values: { memory: true } }],
    ])('rejects %s', async (_label, body) => {
      const { status } = await request(ctx.getHttpServer()).patch('/gallery/notifications/preferences').send(body);
      expect(status).toBe(400);
      expect(service.updatePreferences).not.toHaveBeenCalled();
    });
  });
});
