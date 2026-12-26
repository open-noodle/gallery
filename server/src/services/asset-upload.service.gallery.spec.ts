import { PassThrough, Writable } from 'node:stream';
import { DiskStorageBackend } from 'src/backends/disk-storage.backend.js';
import { AssetMediaStatus } from 'src/dtos/asset-media-response.dto.js';
import { storageBackends } from 'src/gallery/utils/storage-backends.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { AssetUploadService } from 'src/services/asset-upload.service.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { factory } from 'test/small.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

// Gallery: a finished resumable upload goes to the storage backend (S3) like a multipart one.
describe(`${AssetUploadService.name} (gallery)`, () => {
  let sut: AssetUploadService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(AssetUploadService));
  });

  it('moves a completed upload to the storage backend before announcing the asset', async () => {
    const assetId = factory.uuid();
    const checksum = Buffer.from('checksum');
    const auth = AuthFactory.create();
    const path = `/upload/${assetId}.jpg`;
    mocks.assetUpload.complete.mockResolvedValue({ duplicateId: null, motionId: null, albumUserIds: undefined });
    const move = vi.spyOn((sut as any).backendMedia, 'moveResumableUploadToBackend').mockResolvedValue(void 0);
    mocks.event.emit.mockImplementation(() => {
      expect(move).toHaveResolved();
      return Promise.resolve();
    });

    await expect(sut.onComplete(auth, assetId, path, checksum, checksum, new Date())).resolves.toEqual({
      id: assetId,
      status: AssetMediaStatus.CREATED,
    });

    expect(move).toHaveBeenCalledWith({ id: assetId, ownerId: auth.user.id }, path);
  });

  it('does not move a duplicate', async () => {
    const assetId = factory.uuid();
    const checksum = Buffer.from('checksum');
    mocks.assetUpload.complete.mockResolvedValue({
      duplicateId: factory.uuid(),
      motionId: null,
      albumUserIds: undefined,
    });
    vi.spyOn(sut, 'onCancel').mockResolvedValue();
    const move = vi.spyOn((sut as any).backendMedia, 'moveResumableUploadToBackend');

    await sut.onComplete(AuthFactory.create(), assetId, `/upload/${assetId}.jpg`, checksum, checksum, new Date());

    expect(move).not.toHaveBeenCalled();
  });
});

const fakeResponse = () => {
  const headers: Record<string, string> = {};
  const res: any = { statusCode: undefined as number | undefined, headers };
  res.setHeader = (name: string, value: string) => {
    headers[name] = value;
    return res;
  };
  res.status = (code: number) => {
    res.statusCode = code;
    return res;
  };
  res.send = () => res;
  return res;
};

const completed = (path: string) => ({
  path,
  size: null,
  checksum: Buffer.from('checksum'),
  fileModifiedAt: new Date(),
  createdAt: new Date(),
});

// Gallery: HEAD/GET on a completed resumable upload whose file went to S3 must report the object's size, not 0.
describe(`${AssetUploadService.name}.getUploadStatus on a completed upload (gallery)`, () => {
  let sut: AssetUploadService;
  let mocks: ServiceMocks;
  let previousS3Backend: unknown;
  let previousWriteBackendType: unknown;

  const SIZE = 1234;
  const s3Key = 'upload/user-id/ab/cd/asset-id.jpg';

  beforeAll(() => {
    (storageBackends as any).diskBackend = new DiskStorageBackend('/data', {} as StorageRepository);
  });

  beforeEach(() => {
    ({ sut, mocks } = newTestService(AssetUploadService));
    previousS3Backend = (storageBackends as any).s3Backend;
    previousWriteBackendType = (storageBackends as any).writeBackendType;
  });

  afterEach(() => {
    (storageBackends as any).s3Backend = previousS3Backend;
    (storageBackends as any).writeBackendType = previousWriteBackendType;
  });

  it('answers the object size for a completed upload stored in S3', async () => {
    (storageBackends as any).s3Backend = { stat: vi.fn().mockResolvedValue({ size: SIZE }) };
    (storageBackends as any).writeBackendType = 's3';
    mocks.assetUpload.get.mockResolvedValue(completed(s3Key));
    mocks.storage.stat.mockRejectedValue(Object.assign(new Error('ENOENT'), { code: 'ENOENT' }));
    const res = fakeResponse();

    await sut.getUploadStatus(AuthFactory.create(), res, factory.uuid());

    expect(res.headers['Upload-Complete']).toBe('?1');
    expect(res.headers['Upload-Offset']).toBe(String(SIZE));
    expect(res.headers['Upload-Length']).toBe(String(SIZE));
  });

  it('answers 0 when the S3 object is gone, as for a local file that is gone', async () => {
    const notFound = Object.assign(new Error('NotFound'), { $metadata: { httpStatusCode: 404 } });
    (storageBackends as any).s3Backend = { stat: vi.fn().mockRejectedValue(notFound) };
    (storageBackends as any).writeBackendType = 's3';
    mocks.assetUpload.get.mockResolvedValue(completed(s3Key));
    const res = fakeResponse();

    await sut.getUploadStatus(AuthFactory.create(), res, factory.uuid());

    expect(res.headers['Upload-Offset']).toBe('0');
  });

  it('lets any other S3 failure through instead of answering 0', async () => {
    (storageBackends as any).s3Backend = { stat: vi.fn().mockRejectedValue(new Error('AccessDenied')) };
    (storageBackends as any).writeBackendType = 's3';
    mocks.assetUpload.get.mockResolvedValue(completed(s3Key));

    await expect(sut.getUploadStatus(AuthFactory.create(), fakeResponse(), factory.uuid())).rejects.toThrow(
      'AccessDenied',
    );
  });

  it('answers the file size for a completed upload on disk (control)', async () => {
    mocks.assetUpload.get.mockResolvedValue(completed('/data/upload/user-id/ab/cd/asset-id.jpg'));
    mocks.storage.stat.mockResolvedValue({ size: SIZE } as any);
    const res = fakeResponse();

    await sut.getUploadStatus(AuthFactory.create(), res, factory.uuid());

    expect(res.headers['Upload-Complete']).toBe('?1');
    expect(res.headers['Upload-Offset']).toBe(String(SIZE));
    expect(res.headers['Upload-Length']).toBe(String(SIZE));
  });
});

// Gallery: the storage migration takes the same asset lock for an original, so the move to S3 has to run under it.
describe(`${AssetUploadService.name}.resumeUpload moves the upload under its lock (gallery)`, () => {
  it('takes the asset lock, runs the move, then releases the lock', async () => {
    const { sut, mocks } = newTestService(AssetUploadService);
    const assetId = factory.uuid();
    const checksum = Buffer.from('checksum');
    const size = 5;
    const order: string[] = [];
    const dispose = vi.fn(() => {
      order.push('dispose');
      return Promise.resolve();
    });
    mocks.lock.lock.mockImplementation(() => {
      order.push('lock');
      return Promise.resolve({ [Symbol.asyncDispose]: dispose });
    });
    mocks.assetUpload.get.mockResolvedValue({
      path: `/data/upload/user/${assetId}.jpg`,
      size,
      checksum,
      fileModifiedAt: new Date(),
      createdAt: new Date(),
    } as any);
    vi.spyOn(sut['backendMedia'], 'stat').mockResolvedValue({ size: 0 });
    mocks.storage.createWriteStream.mockImplementation(
      () => new Writable({ write: (_chunk, _encoding, callback) => callback() }) as any,
    );
    mocks.crypto.hashFile.mockResolvedValue(checksum);
    mocks.assetUpload.complete.mockResolvedValue({ duplicateId: null, motionId: null, albumUserIds: undefined });
    vi.spyOn(sut['backendMedia'], 'moveResumableUploadToBackend').mockImplementation(() => {
      order.push('move');
      return Promise.resolve();
    });
    const req = new PassThrough();
    (req as any).setTimeout = vi.fn();
    req.end(Buffer.alloc(size));

    await sut.resumeUpload(AuthFactory.create(), req as any, fakeResponse(), assetId, {
      uploadOffset: 0,
      uploadComplete: true,
      contentLength: size,
    } as any);

    expect(mocks.lock.lock).toHaveBeenCalledWith(assetId);
    expect(order).toEqual(['lock', 'move', 'dispose']);
  });
});
