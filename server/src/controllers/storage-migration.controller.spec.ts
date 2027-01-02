import request from 'supertest';
import { StorageMigrationController } from 'src/controllers/storage-migration.controller.js';
import { Permission } from 'src/enum.js';
import { StorageMigrationService } from 'src/services/storage-migration.service.js';
import { ControllerContext, controllerSetup, mockBaseService } from 'test/utils.js';

const batchId = '3f8a6c1e-9b2d-4e7a-8c15-0d2f6b7a91e4';
const fileTypes = {
  originals: true,
  thumbnails: true,
  previews: true,
  fullsize: true,
  encodedVideos: true,
  sidecars: true,
  personThumbnails: true,
  profileImages: true,
};

describe(StorageMigrationController.name, () => {
  let ctx: ControllerContext;
  const service = mockBaseService(StorageMigrationService);

  beforeAll(async () => {
    ctx = await controllerSetup(StorageMigrationController, [{ provide: StorageMigrationService, useValue: service }]);
    return () => ctx.close();
  });

  beforeEach(() => {
    service.resetAllMocks();
    ctx.reset();
  });

  describe('GET /storage-migration/estimate', () => {
    it('is for admins who may read jobs', async () => {
      await request(ctx.getHttpServer()).get('/storage-migration/estimate?direction=toS3');
      expect(ctx.authenticate).toHaveBeenCalledWith(
        expect.objectContaining({
          metadata: expect.objectContaining({ adminRoute: true, permission: Permission.JobRead }),
        }),
      );
    });

    it('answers with the counts and the size as numbers', async () => {
      const estimate = {
        direction: 'toS3' as const,
        fileCounts: {
          originals: 3,
          thumbnails: 3,
          previews: 4,
          fullsize: 0,
          sidecars: 1,
          encodedVideos: 1,
          personThumbnails: 2,
          profileImages: 1,
          total: 15,
        },
        estimatedSizeBytes: 443_023_917_056,
      };
      service.getEstimate.mockResolvedValue(estimate);

      const { status, body } = await request(ctx.getHttpServer()).get(
        '/storage-migration/estimate?direction=toS3&includeExternalLibraries=true',
      );

      expect(status).toBe(200);
      expect(body).toEqual(estimate);
      expect(service.getEstimate).toHaveBeenCalledWith('toS3', true);
    });

    it('rejects an unknown direction', async () => {
      const { status } = await request(ctx.getHttpServer()).get('/storage-migration/estimate?direction=toTape');
      expect(status).toBe(400);
      expect(service.getEstimate).not.toHaveBeenCalled();
    });
  });

  describe('POST /storage-migration/start', () => {
    it('is for admins who may create jobs', async () => {
      await request(ctx.getHttpServer()).post('/storage-migration/start').send({ direction: 'toS3', fileTypes });
      expect(ctx.authenticate).toHaveBeenCalledWith(
        expect.objectContaining({
          metadata: expect.objectContaining({ adminRoute: true, permission: Permission.JobCreate }),
        }),
      );
    });

    it('answers with the batch ID, and keeps the files unless told otherwise', async () => {
      service.start.mockResolvedValue({ batchId });

      const { status, body } = await request(ctx.getHttpServer())
        .post('/storage-migration/start')
        .send({ direction: 'toS3', fileTypes });

      expect(status).toBe(201);
      expect(body).toEqual({ batchId });
      expect(service.start).toHaveBeenCalledWith({
        direction: 'toS3',
        fileTypes,
        deleteSource: false,
        concurrency: 5,
        includeExternalLibraries: false,
      });
    });

    it.each([0, 21, 2.5])('rejects %s files at the same time', async (concurrency) => {
      const { status } = await request(ctx.getHttpServer())
        .post('/storage-migration/start')
        .send({ direction: 'toS3', fileTypes, concurrency });
      expect(status).toBe(400);
      expect(service.start).not.toHaveBeenCalled();
    });
  });

  describe('GET /storage-migration/status', () => {
    it('answers with the numbers of the queue', async () => {
      const queue = { isActive: true, active: 5, completed: 0, failed: 2, delayed: 0, waiting: 83_272 };
      service.getStatus.mockResolvedValue(queue);

      const { status, body } = await request(ctx.getHttpServer()).get('/storage-migration/status');

      expect(status).toBe(200);
      expect(body).toEqual(queue);
    });
  });

  describe('POST /storage-migration/rollback/:batchId', () => {
    it('answers with how many files were switched back', async () => {
      service.rollback.mockResolvedValue({ rolledBack: 12, failed: 1, total: 13 });

      const { status, body } = await request(ctx.getHttpServer()).post(`/storage-migration/rollback/${batchId}`);

      expect(status).toBe(201);
      expect(body).toEqual({ rolledBack: 12, failed: 1, total: 13 });
      expect(service.rollback).toHaveBeenCalledWith(batchId);
    });

    it('rejects an ID that no migration can have', async () => {
      const { status } = await request(ctx.getHttpServer()).post('/storage-migration/rollback/yesterday');
      expect(status).toBe(400);
      expect(service.rollback).not.toHaveBeenCalled();
    });
  });
});
