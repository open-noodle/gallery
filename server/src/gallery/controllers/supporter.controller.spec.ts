import request from 'supertest';
import { SupporterController } from 'src/gallery/controllers/supporter.controller.js';
import { SupporterService } from 'src/gallery/services/supporter.service.js';
import { ControllerContext, controllerSetup, mockBaseService } from 'test/utils.js';

// specs/2026-12-21-supporter-program-design.md, "API": every route needs a signed-in member.
describe(SupporterController.name, () => {
  let ctx: ControllerContext;
  const service = mockBaseService(SupporterService);

  beforeAll(async () => {
    ctx = await controllerSetup(SupporterController, [{ provide: SupporterService, useValue: service }]);
    return () => ctx.close();
  });

  beforeEach(() => {
    service.resetAllMocks();
    ctx.reset();
  });

  it.each([
    ['get', '/gallery/supporter'],
    ['post', '/gallery/supporter/keys'],
    ['post', '/gallery/supporter/not-now'],
    ['post', '/gallery/supporter/opened'],
  ] as const)('%s %s is authenticated', async (method, path) => {
    await request(ctx.getHttpServer())[method](path);
    expect(ctx.authenticate).toHaveBeenCalled();
  });

  it('rejects a redeem without a key', async () => {
    const { status } = await request(ctx.getHttpServer()).post('/gallery/supporter/keys').send({});
    expect(status).toBe(400);
    expect(service.redeem).not.toHaveBeenCalled();
  });

  it('passes the key to the service', async () => {
    service.redeem.mockResolvedValue({} as never);
    await request(ctx.getHttpServer()).post('/gallery/supporter/keys').send({ key: 'GS1-X' });
    expect(service.redeem).toHaveBeenCalledWith(undefined, { key: 'GS1-X' });
  });

  it('not-now and opened answer 204', async () => {
    const notNow = await request(ctx.getHttpServer()).post('/gallery/supporter/not-now');
    const opened = await request(ctx.getHttpServer()).post('/gallery/supporter/opened');
    expect([notNow.status, opened.status]).toEqual([204, 204]);
  });
});
