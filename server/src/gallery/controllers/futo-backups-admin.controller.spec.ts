import request from 'supertest';
import { FutoBackupsAdminController } from 'src/gallery/controllers/futo-backups-admin.controller.js';
import { FutoBackupsRepository } from 'src/gallery/repositories/futo-backups.repository.js';
import { ControllerContext, automock, controllerSetup } from 'test/utils.js';

describe(FutoBackupsAdminController.name, () => {
  let ctx: ControllerContext;
  const repository = automock(FutoBackupsRepository, { strict: false });

  beforeAll(async () => {
    ctx = await controllerSetup(FutoBackupsAdminController, [{ provide: FutoBackupsRepository, useValue: repository }]);
    return () => ctx.close();
  });

  beforeEach(() => {
    repository.hasBackup.mockReset();
    ctx.reset();
  });

  it('is an admin route', async () => {
    await request(ctx.getHttpServer()).get('/admin/futo-backups/status');
    expect(ctx.authenticate).toHaveBeenCalledWith(
      expect.objectContaining({ metadata: expect.objectContaining({ adminRoute: true }) }),
    );
  });

  it.each([true, false])('returns whether it was used: %s', async (wasUsed) => {
    repository.hasBackup.mockResolvedValue(wasUsed);
    const { status, body } = await request(ctx.getHttpServer()).get('/admin/futo-backups/status');
    expect(status).toBe(200);
    expect(body).toEqual({ wasUsed });
  });
});
