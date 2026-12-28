import request from 'supertest';
import { PrivateModeController } from 'src/gallery/controllers/private-mode.controller.js';
import { PrivateModeService } from 'src/gallery/services/private-mode.service.js';
import { factory } from 'test/small.factory.js';
import { ControllerContext, controllerSetup, mockBaseService } from 'test/utils.js';

describe(PrivateModeController.name, () => {
  let ctx: ControllerContext;
  const service = mockBaseService(PrivateModeService);

  beforeAll(async () => {
    ctx = await controllerSetup(PrivateModeController, [{ provide: PrivateModeService, useValue: service }]);
    return () => ctx.close();
  });

  beforeEach(() => {
    service.resetAllMocks();
    ctx.reset();
  });

  describe('GET /private-mode', () => {
    it('should be an authenticated route', async () => {
      await request(ctx.getHttpServer()).get('/private-mode');
      expect(ctx.authenticate).toHaveBeenCalled();
    });

    it('gets the state for the caller', async () => {
      const { status } = await request(ctx.getHttpServer()).get('/private-mode');
      expect(status).toBe(200);
      expect(service.getState).toHaveBeenCalledWith(undefined);
    });
  });

  describe('PUT /private-mode', () => {
    it('should be an authenticated route', async () => {
      await request(ctx.getHttpServer()).put('/private-mode');
      expect(ctx.authenticate).toHaveBeenCalled();
    });

    it.each([5, 15, 60, null])('accepts unlockMinutes %s', async (unlockMinutes) => {
      const { status } = await request(ctx.getHttpServer()).put('/private-mode').send({ unlockMinutes });
      expect(status).toBe(200);
      expect(service.update).toHaveBeenCalledWith(undefined, { unlockMinutes });
    });

    it('turns private mode on or off for the caller', async () => {
      const { status } = await request(ctx.getHttpServer()).put('/private-mode').send({ enabled: false });
      expect(status).toBe(200);
      expect(service.update).toHaveBeenCalledWith(undefined, { enabled: false });
    });

    it.each([
      ['an unlock length that is not a choice', { unlockMinutes: 30 }],
      ['a fractional unlock length', { unlockMinutes: 5.5 }],
      ['a non-boolean enabled', { enabled: 'yes' }],
    ])('rejects %s', async (_label, body) => {
      const { status } = await request(ctx.getHttpServer()).put('/private-mode').send(body);
      expect(status).toBe(400);
      expect(service.update).not.toHaveBeenCalled();
    });
  });

  describe('POST /private-mode/unlock', () => {
    it('should be an authenticated route', async () => {
      await request(ctx.getHttpServer()).post('/private-mode/unlock');
      expect(ctx.authenticate).toHaveBeenCalled();
    });

    it('unlocks with the PIN', async () => {
      const { status } = await request(ctx.getHttpServer()).post('/private-mode/unlock').send({ pinCode: '123456' });
      expect(status).toBe(201);
      expect(service.unlock).toHaveBeenCalledWith(undefined, { pinCode: '123456' });
    });

    it.each([
      ['a short PIN', { pinCode: '12345' }],
      ['a PIN with letters', { pinCode: '12345a' }],
      ['no PIN', {}],
    ])('rejects %s', async (_label, body) => {
      const { status } = await request(ctx.getHttpServer()).post('/private-mode/unlock').send(body);
      expect(status).toBe(400);
      expect(service.unlock).not.toHaveBeenCalled();
    });
  });

  describe('POST /private-mode/lock', () => {
    it('should be an authenticated route', async () => {
      await request(ctx.getHttpServer()).post('/private-mode/lock');
      expect(ctx.authenticate).toHaveBeenCalled();
    });

    it('locks for the caller', async () => {
      const { status } = await request(ctx.getHttpServer()).post('/private-mode/lock');
      expect(status).toBe(201);
      expect(service.lock).toHaveBeenCalledWith(undefined);
    });
  });

  describe('GET /private-mode/albums/:id', () => {
    it('should be an authenticated route', async () => {
      await request(ctx.getHttpServer()).get(`/private-mode/albums/${factory.uuid()}`);
      expect(ctx.authenticate).toHaveBeenCalled();
    });

    it('counts for the album', async () => {
      const id = factory.uuid();
      const { status } = await request(ctx.getHttpServer()).get(`/private-mode/albums/${id}`);
      expect(status).toBe(200);
      expect(service.getAlbumPrivateCount).toHaveBeenCalledWith(undefined, id);
    });

    it('rejects an id that is not a UUID', async () => {
      const { status } = await request(ctx.getHttpServer()).get('/private-mode/albums/not-a-uuid');
      expect(status).toBe(400);
      expect(service.getAlbumPrivateCount).not.toHaveBeenCalled();
    });
  });

  describe('POST /private-mode/release', () => {
    it('should be an authenticated route', async () => {
      await request(ctx.getHttpServer()).post('/private-mode/release');
      expect(ctx.authenticate).toHaveBeenCalled();
    });

    it.each(['ordinary', 'locked'])('releases to %s', async (to) => {
      const { status } = await request(ctx.getHttpServer()).post('/private-mode/release').send({ to });
      expect(status).toBe(201);
      expect(service.release).toHaveBeenCalledWith(undefined, { to });
    });

    it('rejects another target', async () => {
      const { status } = await request(ctx.getHttpServer()).post('/private-mode/release').send({ to: 'trash' });
      expect(status).toBe(400);
      expect(service.release).not.toHaveBeenCalled();
    });
  });
});
