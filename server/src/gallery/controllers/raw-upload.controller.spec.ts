import { BadRequestException } from '@nestjs/common';
import request from 'supertest';
import { AssetMediaStatus } from 'src/dtos/asset-media-response.dto.js';
import { Permission } from 'src/enum.js';
import { GalleryRawUploadController } from 'src/gallery/controllers/raw-upload.controller.js';
import { GalleryRawUploadService } from 'src/gallery/services/raw-upload.service.js';
import { factory } from 'test/small.factory.js';
import { ControllerContext, automock, controllerSetup } from 'test/utils.js';

describe(GalleryRawUploadController.name, () => {
  let ctx: ControllerContext;
  const service = automock(GalleryRawUploadService, {
    args: [undefined as never, undefined as never, undefined as never, { setContext: () => {} } as never],
    strict: false,
  });
  const query = {
    filename: 'IMG_0001.HEIC',
    fileCreatedAt: '2026-12-01T10:00:00.000Z',
    fileModifiedAt: '2026-12-01T10:00:01.000Z',
  };
  const send = (q: Record<string, string> = query) =>
    request(ctx.getHttpServer())
      .post('/assets/raw')
      .query(q)
      .set('Content-Type', 'application/octet-stream')
      .send(Buffer.from('bytes'));

  beforeAll(async () => {
    ctx = await controllerSetup(GalleryRawUploadController, [{ provide: GalleryRawUploadService, useValue: service }]);
    return () => ctx.close();
  });

  beforeEach(() => {
    service.resetAllMocks();
    ctx.reset();
  });

  it('is an authenticated route that needs asset.upload, as the form upload', async () => {
    service.upload.mockResolvedValue({ id: factory.uuid(), status: AssetMediaStatus.CREATED });
    await send();
    expect(ctx.authenticate).toHaveBeenCalledWith(
      expect.objectContaining({
        metadata: expect.objectContaining({ permission: Permission.AssetUpload, sharedLinkRoute: true }),
      }),
    );
  });

  it('answers a new asset with 201 and the answer in headers', async () => {
    const id = factory.uuid();
    service.upload.mockResolvedValue({ id, status: AssetMediaStatus.CREATED, checksum: 'ab'.repeat(20) });
    const { status, body, headers } = await send();
    expect(status).toBe(201);
    expect(body).toEqual({ id, status: 'created' });
    expect(headers['x-gallery-asset-id']).toBe(id);
    expect(headers['x-gallery-asset-status']).toBe('created');
    expect(headers['x-gallery-checksum']).toBe('ab'.repeat(20));
    expect(service.upload).toHaveBeenCalledWith(
      undefined,
      expect.objectContaining({ filename: 'IMG_0001.HEIC', fileCreatedAt: new Date(query.fileCreatedAt) }),
      expect.anything(),
    );
  });

  it('answers a duplicate with 200', async () => {
    const id = factory.uuid();
    service.upload.mockResolvedValue({ id, status: AssetMediaStatus.DUPLICATE });
    const { status, headers } = await send();
    expect(status).toBe(200);
    expect(headers['x-gallery-asset-status']).toBe('duplicate');
    expect(headers['x-gallery-checksum']).toBeUndefined();
  });

  it('says why it refused in a header', async () => {
    service.upload.mockRejectedValue(new BadRequestException('Checksum mismatch'));
    const { status, headers } = await send();
    expect(status).toBe(400);
    expect(headers['x-gallery-upload-error']).toBe('Checksum mismatch');
  });

  it('needs a filename and both dates', async () => {
    for (const key of ['filename', 'fileCreatedAt', 'fileModifiedAt']) {
      const { status } = await send(Object.fromEntries(Object.entries(query).filter(([k]) => k !== key)));
      expect(status).toBe(400);
    }
    expect(service.upload).not.toHaveBeenCalled();
  });

  it('reads metadata as a JSON array', async () => {
    service.upload.mockResolvedValue({ id: factory.uuid(), status: AssetMediaStatus.CREATED });
    const metadata = [{ key: 'mobile-app', value: { iCloudId: 'abc' } }];
    const { status } = await send({ ...query, metadata: JSON.stringify(metadata), isFavorite: 'true' });
    expect(status).toBe(201);
    expect(service.upload).toHaveBeenCalledWith(
      undefined,
      expect.objectContaining({ metadata, isFavorite: true }),
      expect.anything(),
    );
    const bad = await send({ ...query, metadata: '{' });
    expect(bad.status).toBe(400);
  });
});
