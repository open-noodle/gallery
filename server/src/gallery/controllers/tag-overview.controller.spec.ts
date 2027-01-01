import request from 'supertest';
import { TagOverviewController } from 'src/gallery/controllers/tag-overview.controller.js';
import { TagOverviewService } from 'src/gallery/services/tag-overview.service.js';
import { ControllerContext, controllerSetup, mockBaseService } from 'test/utils.js';

describe(TagOverviewController.name, () => {
  let ctx: ControllerContext;
  const service = mockBaseService(TagOverviewService);

  beforeAll(async () => {
    ctx = await controllerSetup(TagOverviewController, [{ provide: TagOverviewService, useValue: service }]);
    return () => ctx.close();
  });

  it('GET /tags/overview should be an authenticated route', async () => {
    await request(ctx.getHttpServer()).get('/tags/overview');
    expect(ctx.authenticate).toHaveBeenCalled();
    expect(service.getOverview).toHaveBeenCalled();
  });
});
