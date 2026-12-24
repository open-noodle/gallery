import { INestApplication } from '@nestjs/common';
import { APP_FILTER, APP_GUARD, APP_PIPE } from '@nestjs/core';
import { Test } from '@nestjs/testing';
import { Kysely } from 'kysely';
import { ClsService } from 'nestjs-cls';
import { createHash, randomBytes } from 'node:crypto';
import { Writable } from 'node:stream';
import request from 'supertest';
import { DiskStorageBackend } from 'src/backends/disk-storage.backend.js';
import { AssetMediaController } from 'src/controllers/asset-media.controller.js';
import { StorageCore } from 'src/cores/storage.core.js';
import { Permission } from 'src/enum.js';
import { GalleryRawUploadController } from 'src/gallery/controllers/raw-upload.controller.js';
import { GalleryRawUploadService } from 'src/gallery/services/raw-upload.service.js';
import { storageBackends } from 'src/gallery/utils/storage-backends.js';
import { AuthGuard } from 'src/middleware/auth.guard.js';
import { GlobalExceptionFilter } from 'src/middleware/global-exception.filter.js';
import { GlobalValidationPipe } from 'src/middleware/global-validation.pipe.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { ApiKeyRepository } from 'src/repositories/api-key.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { SessionRepository } from 'src/repositories/session.repository.js';
import { SharedLinkRepository } from 'src/repositories/shared-link.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { AssetMediaService } from 'src/services/asset-media.service.js';
import { AuthService } from 'src/services/auth.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

// POST /assets/raw over HTTP with the real guard, API keys, upload service and database (spec 2026-12-01 native iOS 4.5,
// slice 9c): what the iOS upload extension's key may do, and what it may not.

let defaultDatabase: Kysely<DB>;

const sha1 = (data: Buffer) => createHash('sha1').update(data).digest();
const query = (filename: string) => ({
  filename,
  fileCreatedAt: '2026-12-01T10:00:00.000Z',
  fileModifiedAt: '2026-12-01T10:00:01.000Z',
});

const setup = async () => {
  const { sut: assetMedia, ctx } = newMediumService(AssetMediaService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AlbumRepository,
      ApiKeyRepository,
      AssetRepository,
      // A checksum the uploader has nothing for reads server.skipPartnerDuplicates.
      ConfigRepository,
      CryptoRepository,
      SessionRepository,
      SharedLinkRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [EventRepository, LoggingRepository, JobRepository, StorageRepository],
  });
  const storage = ctx.getMock(StorageRepository);
  const stored = new Map<string, Buffer>();
  storage.createWriteStream.mockImplementation((path: string) => {
    const parts: Buffer[] = [];
    return new Writable({
      write(chunk: Buffer, _encoding, done) {
        parts.push(chunk);
        done();
      },
      final(done) {
        stored.set(path, Buffer.concat(parts));
        done();
      },
    });
  });
  storage.utimes.mockResolvedValue();
  storage.mkdirSync.mockReturnValue(undefined);
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  const logger = ctx.getMock(LoggingRepository);

  const auth = ctx.getService(AuthService);
  const rawUpload = new GalleryRawUploadService(assetMedia, storage, ctx.getMock(JobRepository), logger);
  const moduleRef = await Test.createTestingModule({
    controllers: [GalleryRawUploadController, AssetMediaController],
    providers: [
      { provide: APP_FILTER, useClass: GlobalExceptionFilter },
      { provide: APP_PIPE, useClass: GlobalValidationPipe },
      { provide: APP_GUARD, useClass: AuthGuard },
      { provide: LoggingRepository, useValue: logger },
      { provide: ClsService, useValue: { getId: vi.fn() } },
      { provide: AuthService, useValue: auth },
      { provide: AssetMediaService, useValue: assetMedia },
      { provide: GalleryRawUploadService, useValue: rawUpload },
      { provide: StorageRepository, useValue: storage },
    ],
  }).compile();
  const app: INestApplication = moduleRef.createNestApplication({ routeConflictPolicy: { duplicate: 'error' } });
  await app.listen(0, '127.0.0.1');

  const keyFor = async (userId: string, permissions: Permission[]) => {
    const secret = randomBytes(24).toString('base64url');
    await ctx
      .get(ApiKeyRepository)
      .create({ userId, name: 'Gallery upload', key: ctx.get(CryptoRepository).hashSha256(secret), permissions });
    return secret;
  };
  const assetsOf = (ownerId: string) =>
    ctx.database
      .selectFrom('asset')
      .select(['id', 'checksum', 'originalFileName'])
      .where('ownerId', '=', ownerId)
      .execute();

  return { ctx, app, server: () => app.getHttpServer(), keyFor, assetsOf, stored, jobs: ctx.getMock(JobRepository) };
};

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
  (storageBackends as any).diskBackend = new DiskStorageBackend('/tmp/immich-test', {} as StorageRepository);
  // Folders are only named: the storage repository is a mock that keeps the bytes in memory.
  StorageCore.setMediaLocation('/tmp/immich-test');
  return () => StorageCore.reset();
});

describe('POST /assets/raw', () => {
  let it_: Awaited<ReturnType<typeof setup>>;

  beforeAll(async () => {
    it_ = await setup();
    return () => it_.app.close();
  });

  const send = (
    key: string | undefined,
    data: Buffer,
    filename = 'IMG_0001.jpg',
    headers: Record<string, string> = {},
  ) => {
    const call = request(it_.server())
      .post('/assets/raw')
      .query(query(filename))
      .set('Content-Type', 'application/octet-stream');
    for (const [name, value] of Object.entries({ ...headers, ...(key && { 'x-api-key': key }) })) {
      call.set(name, value);
    }
    return call.send(data);
  };

  it('needs credentials', async () => {
    const { user } = await it_.ctx.newUser();
    const { status } = await send(undefined, randomBytes(64));
    expect(status).toBe(401);
    await expect(it_.assetsOf(user.id)).resolves.toEqual([]);
  });

  it('refuses a key without asset.upload', async () => {
    const { user } = await it_.ctx.newUser();
    const key = await it_.keyFor(user.id, [Permission.AssetRead]);
    const { status } = await send(key, randomBytes(64));
    expect(status).toBe(403);
    await expect(it_.assetsOf(user.id)).resolves.toEqual([]);
  });

  it('creates the asset with a key that may only upload, and answers in headers', async () => {
    const { user } = await it_.ctx.newUser();
    const key = await it_.keyFor(user.id, [Permission.AssetUpload]);
    const data = randomBytes(4096);
    const { status, body, headers } = await send(key, data, 'IMG_0002.jpg', {
      'x-immich-checksum': sha1(data).toString('hex'),
    });

    expect(status).toBe(201);
    expect(body).toEqual({ id: expect.any(String), status: 'created' });
    expect(headers['x-gallery-asset-id']).toBe(body.id);
    expect(headers['x-gallery-asset-status']).toBe('created');
    expect(headers['x-gallery-checksum']).toBe(sha1(data).toString('hex'));
    const [asset] = await it_.assetsOf(user.id);
    expect(asset).toEqual({ id: body.id, checksum: sha1(data), originalFileName: 'IMG_0002.jpg' });
    expect(it_.stored.values().some((stored) => stored.equals(data))).toBe(true);
  });

  it('computes the checksum itself when none is sent (a file iOS fetched from iCloud)', async () => {
    const { user } = await it_.ctx.newUser();
    const key = await it_.keyFor(user.id, [Permission.AssetUpload]);
    const data = randomBytes(2048);
    const { status, headers } = await send(key, data);
    expect(status).toBe(201);
    expect(headers['x-gallery-checksum']).toBe(sha1(data).toString('hex'));
  });

  it('refuses bytes that are not the checksum sent, and creates nothing', async () => {
    const { user } = await it_.ctx.newUser();
    const key = await it_.keyFor(user.id, [Permission.AssetUpload]);
    const { status, headers } = await send(key, randomBytes(512), 'IMG_0003.jpg', {
      'x-immich-checksum': sha1(randomBytes(512)).toString('hex'),
    });
    expect(status).toBe(400);
    expect(headers['x-gallery-upload-error']).toBe('Checksum mismatch');
    await expect(it_.assetsOf(user.id)).resolves.toEqual([]);
  });

  it('answers a duplicate with 200 and the first id, by the checksum sent or by its own', async () => {
    const { user } = await it_.ctx.newUser();
    const key = await it_.keyFor(user.id, [Permission.AssetUpload]);
    const data = randomBytes(1024);
    const first = await send(key, data);
    expect(first.status).toBe(201);

    const byHeader = await send(key, data, 'IMG_0001.jpg', { 'x-immich-checksum': sha1(data).toString('base64') });
    expect(byHeader.status).toBe(200);
    expect(byHeader.headers['x-gallery-asset-status']).toBe('duplicate');
    expect(byHeader.headers['x-gallery-asset-id']).toBe(first.body.id);
    expect(byHeader.headers['x-gallery-checksum']).toBe(sha1(data).toString('hex'));

    const byDigest = await send(key, data);
    expect(byDigest.status).toBe(200);
    expect(byDigest.body).toEqual({ id: first.body.id, status: 'duplicate' });
    await expect(it_.assetsOf(user.id)).resolves.toHaveLength(1);
  });

  it('keeps to the quota, refusing a declared size before storing it', async () => {
    const { user } = await it_.ctx.newUser({ quotaSizeInBytes: 1000, quotaUsageInBytes: 900 });
    const key = await it_.keyFor(user.id, [Permission.AssetUpload]);
    const before = it_.stored.size;
    const { status, headers } = await send(key, randomBytes(101));
    expect(status).toBe(400);
    expect(headers['x-gallery-upload-error']).toBe('Quota has been exceeded!');
    expect(it_.stored.size).toBe(before);
    await expect(it_.assetsOf(user.id)).resolves.toEqual([]);

    const fits = await send(key, randomBytes(100));
    expect(fits.status).toBe(201);
  });

  it('refuses a file type the server does not take', async () => {
    const { user } = await it_.ctx.newUser();
    const key = await it_.keyFor(user.id, [Permission.AssetUpload]);
    const { status } = await send(key, randomBytes(64), 'notes.txt');
    expect(status).toBe(400);
    await expect(it_.assetsOf(user.id)).resolves.toEqual([]);
  });

  it('leaves the form upload as it was for clients that do not know the feature', async () => {
    const { user } = await it_.ctx.newUser();
    const key = await it_.keyFor(user.id, [Permission.AssetUpload]);
    const data = randomBytes(1024);
    const form = await request(it_.server())
      .post('/assets')
      .set('x-api-key', key)
      .field('fileCreatedAt', '2026-12-01T10:00:00.000Z')
      .field('fileModifiedAt', '2026-12-01T10:00:01.000Z')
      .attach('assetData', data, 'IMG_0004.jpg');
    expect(form.status).toBe(201);
    expect(form.headers['x-gallery-asset-id']).toBeUndefined();

    // The two routes are one upload: the form's asset is the raw route's duplicate.
    const raw = await send(key, data);
    expect(raw.status).toBe(200);
    expect(raw.headers['x-gallery-asset-id']).toBe(form.body.id);
  });
});
