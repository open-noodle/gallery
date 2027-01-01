import request from 'supertest';
import { GalleryTagController } from 'src/gallery/controllers/gallery-tag.controller.js';
import { GalleryTagService } from 'src/gallery/services/gallery-tag.service.js';
import { factory } from 'test/small.factory.js';
import { ControllerContext, controllerSetup, mockBaseService } from 'test/utils.js';

describe(GalleryTagController.name, () => {
  let ctx: ControllerContext;
  const service = mockBaseService(GalleryTagService);

  beforeAll(async () => {
    ctx = await controllerSetup(GalleryTagController, [{ provide: GalleryTagService, useValue: service }]);
    return () => ctx.close();
  });

  beforeEach(() => {
    service.resetAllMocks();
    ctx.reset();
  });

  it.each(['get', 'put', 'delete'] as const)('%s /tags/albums should be an authenticated route', async (method) => {
    await request(ctx.getHttpServer())[method]('/tags/albums');
    expect(ctx.authenticate).toHaveBeenCalled();
  });

  it.each([
    ['put', 'tagAlbums'],
    ['delete', 'untagAlbums'],
  ] as const)('%s /tags/albums passes the ids on, and refuses what is not an id', async (method, called) => {
    const dto = { tagIds: [factory.uuid()], albumIds: [factory.uuid()] };
    await request(ctx.getHttpServer())[method]('/tags/albums').send(dto).expect(200);
    expect(service[called]).toHaveBeenCalledWith(undefined, dto);

    service[called].mockClear();
    await request(ctx.getHttpServer())
      [method]('/tags/albums')
      .send({ ...dto, albumIds: ['nope'] })
      .expect(400);
    expect(service[called]).not.toHaveBeenCalled();
  });
});
