import request from 'supertest';
import { GalleryViewController } from 'src/gallery/controllers/gallery-view.controller.js';
import { GalleryViewService } from 'src/gallery/services/gallery-view.service.js';
import { ControllerContext, controllerSetup, mockBaseService } from 'test/utils.js';

describe(GalleryViewController.name, () => {
  let ctx: ControllerContext;
  const service = mockBaseService(GalleryViewService);

  beforeAll(async () => {
    ctx = await controllerSetup(GalleryViewController, [{ provide: GalleryViewService, useValue: service }]);
    return () => ctx.close();
  });

  beforeEach(() => {
    service.resetAllMocks();
    ctx.reset();
  });

  describe('GET /view/folder/asset-ids', () => {
    it('should be an authenticated route', async () => {
      await request(ctx.getHttpServer()).get('/view/folder/asset-ids');
      expect(ctx.authenticate).toHaveBeenCalled();
    });

    it.each([{}, { path: '' }])('should require a path (%o)', async (query) => {
      const { status } = await request(ctx.getHttpServer()).get('/view/folder/asset-ids').query(query);
      expect(status).toBe(400);
      expect(service.getFolderAssetIds).not.toHaveBeenCalled();
    });

    it('should pass the path to the service', async () => {
      const { status } = await request(ctx.getHttpServer())
        .get('/view/folder/asset-ids')
        .query({ path: '/photos/a & b' });
      expect(status).toBe(200);
      expect(service.getFolderAssetIds).toHaveBeenCalledWith(undefined, { path: '/photos/a & b' });
    });
  });
});
