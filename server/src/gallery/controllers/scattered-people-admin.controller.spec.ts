import request from 'supertest';
import { ScatteredPeopleAdminController } from 'src/gallery/controllers/scattered-people-admin.controller.js';
import { GalleryPeopleService } from 'src/gallery/services/gallery-people.service.js';
import { ControllerContext, controllerSetup, mockBaseService } from 'test/utils.js';

describe(ScatteredPeopleAdminController.name, () => {
  let ctx: ControllerContext;
  const service = mockBaseService(GalleryPeopleService);

  beforeAll(async () => {
    ctx = await controllerSetup(ScatteredPeopleAdminController, [{ provide: GalleryPeopleService, useValue: service }]);
    return () => ctx.close();
  });

  beforeEach(() => {
    service.resetAllMocks();
    ctx.reset();
  });

  describe('GET /admin/scattered-people', () => {
    it('is an admin route', async () => {
      await request(ctx.getHttpServer()).get('/admin/scattered-people');
      expect(ctx.authenticate).toHaveBeenCalledWith(
        expect.objectContaining({ metadata: expect.objectContaining({ adminRoute: true }) }),
      );
    });

    it('returns the list', async () => {
      const response = { people: [], minFaces: 50, minAverageDistance: 0.5 };
      service.getScatteredPeople.mockResolvedValue(response);
      const { status, body } = await request(ctx.getHttpServer()).get('/admin/scattered-people');
      expect(status).toBe(200);
      expect(body).toEqual(response);
    });
  });
});
