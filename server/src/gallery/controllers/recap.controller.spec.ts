import request from 'supertest';
import { RecapController } from 'src/gallery/controllers/recap.controller.js';
import { RecapService } from 'src/gallery/services/recap.service.js';
import { ControllerContext, controllerSetup, mockBaseService } from 'test/utils.js';

describe(RecapController.name, () => {
  let ctx: ControllerContext;
  const service = mockBaseService(RecapService);

  beforeAll(async () => {
    ctx = await controllerSetup(RecapController, [{ provide: RecapService, useValue: service }]);
    return () => ctx.close();
  });

  beforeEach(() => {
    service.resetAllMocks();
    ctx.reset();
  });

  it('GET /recaps/:year should be an authenticated route', async () => {
    await request(ctx.getHttpServer()).get('/recaps/2025');
    expect(ctx.authenticate).toHaveBeenCalled();
  });

  it('asks for the year as a number', async () => {
    const { status } = await request(ctx.getHttpServer()).get('/recaps/2025');
    expect(status).toBe(200);
    expect(service.getYear).toHaveBeenCalledWith(undefined, 2025);
  });

  it.each(['last', 'all-time', '20.5', '12', '99999'])('refuses %s as a year', async (year) => {
    const { status } = await request(ctx.getHttpServer()).get(`/recaps/${year}`);
    expect(status).toBe(400);
    expect(service.getYear).not.toHaveBeenCalled();
  });
});
