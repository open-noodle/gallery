import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import type { Readable } from 'node:stream';
import { DiskStorageBackend, isDiskPath } from 'src/backends/disk-storage.backend.js';
import { S3StorageBackend } from 'src/backends/s3-storage.backend.js';
import { StorageCore } from 'src/cores/storage.core.js';
import { BackendMediaServer } from 'src/gallery/utils/backend-media-server.js';
import { BaseService } from 'src/services/base.service.js';
import { StorageService } from 'src/services/storage.service.js';
import { ServiceMocks, makeStream, newTestService } from 'test/utils.js';

describe(BackendMediaServer.name, () => {
  let sut: BackendMediaServer;
  let mocks: ServiceMocks;

  beforeEach(() => {
    let service: BaseService;
    ({ sut: service, mocks } = newTestService(BaseService));
    sut = (service as any).backendMedia;
  });

  afterEach(() => {
    // vitest.config.mjs sets no restoreMocks, so a StorageService spy would leak into later tests
    vi.restoreAllMocks();
  });

  const expectFailureLogged = (message: string) =>
    expect(mocks.logger.error).toHaveBeenCalledWith(expect.stringContaining(message), expect.anything());

  describe('persistFile', () => {
    it('uploads to the write backend and removes the local temp (S3 mode)', async () => {
      const put = vi.fn().mockResolvedValue(void 0);
      const stream = makeStream([Buffer.from('data')]);
      vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue({ put } as any);
      mocks.storage.createPlainReadStream.mockReturnValue(stream as any);

      const result = await sut.persistFile('/local/out.jpg', 'thumbs/aa/bb/x.jpg', 'image/jpeg');

      expect(mocks.storage.createPlainReadStream).toHaveBeenCalledWith('/local/out.jpg');
      expect(put).toHaveBeenCalledWith('thumbs/aa/bb/x.jpg', stream, { contentType: 'image/jpeg' });
      expect(mocks.storage.unlink).toHaveBeenCalledWith('/local/out.jpg');
      expect(result).toBe('thumbs/aa/bb/x.jpg');
    });

    it('returns the local path and deletes nothing (disk mode)', async () => {
      // storageBackends.diskBackend is undefined in this spec file, so getWriteBackend()
      // returns undefined and persistFile takes its disk branch.
      const result = await sut.persistFile('/local/out.jpg', 'thumbs/aa/bb/x.jpg', 'image/jpeg');

      expect(result).toBe('/local/out.jpg');
      expect(mocks.storage.createPlainReadStream).not.toHaveBeenCalled();
      expect(mocks.storage.unlink).not.toHaveBeenCalled();
    });
  });

  describe('writeFileIfMissing', () => {
    const data = Buffer.from('video');

    it('creates the folder and writes a missing disk file', async () => {
      mocks.storage.checkFileExists.mockResolvedValue(false);

      await expect(sut.writeFileIfMissing('/data/encoded-video/u/ab/cd/x-MP.mp4', data, 'video/mp4')).resolves.toBe(
        true,
      );

      expect(mocks.storage.mkdirSync).toHaveBeenCalledWith('/data/encoded-video/u/ab/cd');
      expect(mocks.storage.createFile).toHaveBeenCalledWith('/data/encoded-video/u/ab/cd/x-MP.mp4', data);
    });

    it('leaves an existing disk file alone', async () => {
      mocks.storage.checkFileExists.mockResolvedValue(true);

      await expect(sut.writeFileIfMissing('/data/x-MP.mp4', data, 'video/mp4')).resolves.toBe(false);

      expect(mocks.storage.createFile).not.toHaveBeenCalled();
    });

    it('uploads a missing S3 object', async () => {
      const s3 = { exists: vi.fn().mockResolvedValue(false), put: vi.fn().mockResolvedValue(void 0) };
      vi.spyOn(StorageService, 'backendFor').mockReturnValue(s3 as unknown as S3StorageBackend);

      await expect(sut.writeFileIfMissing('encoded-video/u/ab/cd/x-MP.mp4', data, 'video/mp4')).resolves.toBe(true);

      expect(s3.put).toHaveBeenCalledWith('encoded-video/u/ab/cd/x-MP.mp4', data, { contentType: 'video/mp4' });
      expect(mocks.storage.createFile).not.toHaveBeenCalled();
    });

    it('leaves an existing S3 object alone', async () => {
      const s3 = { exists: vi.fn().mockResolvedValue(true), put: vi.fn() };
      vi.spyOn(StorageService, 'backendFor').mockReturnValue(s3 as unknown as S3StorageBackend);

      await expect(sut.writeFileIfMissing('encoded-video/u/ab/cd/x-MP.mp4', data, 'video/mp4')).resolves.toBe(false);

      expect(s3.put).not.toHaveBeenCalled();
    });
  });
  describe('moveResumableUploadToBackend', () => {
    const asset = { id: 'asset-1', ownerId: 'user-1' };

    it('does nothing when the write backend is disk', async () => {
      const move = vi.spyOn(sut as any, 'sendUpload');

      await sut.moveResumableUploadToBackend(asset, '/upload/asset-1.jpg');

      expect(move).not.toHaveBeenCalled();
      expect(mocks.storage.checkFileExists).not.toHaveBeenCalled();
    });

    it('moves the file and its sidecar when the write backend is remote', async () => {
      const backend = { put: vi.fn() };
      vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue(backend as any);
      mocks.storage.checkFileExists.mockResolvedValue(true);
      const move = vi.spyOn(sut as any, 'sendUpload').mockResolvedValue(void 0);

      await sut.moveResumableUploadToBackend(asset, '/upload/asset-1.jpg');

      expect(mocks.storage.checkFileExists).toHaveBeenCalledWith('/upload/asset-1.jpg.xmp');
      expect(move).toHaveBeenCalledWith(
        backend,
        asset,
        { originalPath: '/upload/asset-1.jpg' },
        { originalPath: '/upload/asset-1.jpg.xmp' },
      );
    });

    it('moves the file alone when there is no sidecar', async () => {
      const backend = { put: vi.fn() };
      vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue(backend as any);
      mocks.storage.checkFileExists.mockResolvedValue(false);
      const move = vi.spyOn(sut as any, 'sendUpload').mockResolvedValue(void 0);

      await sut.moveResumableUploadToBackend(asset, '/upload/asset-1.jpg');

      expect(move).toHaveBeenCalledWith(backend, asset, { originalPath: '/upload/asset-1.jpg' }, undefined);
    });
  });

  // Runs the real moveUploadToBackend against an in-memory bucket and a fake of the two rows it saves, and checks the
  // end state: whatever the asset row and its sidecar row name must still exist afterwards (a key in the bucket, or a
  // local file nobody deleted or queued for deletion), whichever step of the move fails.
  describe('moveUploadToBackend end state', () => {
    const ownerId = 'user-1';
    const assetId = 'a1b2c3d4-0000-4000-8000-000000000001';
    const asset = { id: assetId, ownerId };
    const originalKey = `upload/${ownerId}/a1/b2/${assetId}.jpg`;
    const sidecarKey = `upload/${ownerId}/a1/b2/${assetId}.xmp`;

    type Fault =
      | 'originalPut'
      | 'originalPutStoresThenThrows'
      | 'sidecarPut'
      | 'notSaved'
      | 'saveThrows'
      | 'firstUnlink'
      | 'secondUnlink';
    type Reads = 'rows' | 'assetGone' | 'unreadable';
    type Options = {
      kind: 'resumable' | 'multipart';
      withSidecar: boolean;
      fault?: Fault;
      reads?: Reads;
      // what another writer saved before the move's transaction (with fault 'notSaved')
      otherWriter?: { originalPath?: string; sidecarPath?: string };
    };

    let mediaLocation: string;
    let localOriginal: string;
    let localSidecar: string;
    let bucket: Map<string, Buffer>;
    let row: { originalPath: string; sidecarPath?: string };
    let deleted: Set<string>;
    let backend: { put: any; delete: any; exists: any };

    const readAll = async (data: Readable | Buffer) => {
      if (Buffer.isBuffer(data)) {
        return data;
      }
      const chunks: Buffer[] = [];
      for await (const chunk of data) {
        chunks.push(Buffer.from(chunk));
      }
      return Buffer.concat(chunks);
    };

    const setUp = async ({ kind, withSidecar, fault, reads = 'rows', otherWriter }: Options) => {
      mediaLocation = await mkdtemp(join(tmpdir(), 'gallery-move-'));
      if (kind === 'resumable') {
        // AssetUploadService.onStart: <media>/upload/<owner>/<id[0:2]>/<id[2:4]>/<id><ext>, sidecar at `<path>.xmp`.
        // Its path less the media location is the move's key, as a storage migration to S3 computes it.
        StorageCore.setMediaLocation(mediaLocation);
        localOriginal = join(mediaLocation, 'upload', ownerId, 'a1', 'b2', `${assetId}.jpg`);
        localSidecar = `${localOriginal}.xmp`;
      } else {
        // AssetMediaService.getUploadFilename: named by the upload's uuid, so its key would be another one
        localOriginal = join(mediaLocation, 'upload', ownerId, 'ra', 'nd', 'random-uuid.jpg');
        localSidecar = join(mediaLocation, 'upload', ownerId, 'ra', 'nd', 'random-sidecar-uuid.xmp');
      }
      await mkdir(dirname(localOriginal), { recursive: true });
      await writeFile(localOriginal, 'original bytes');
      if (withSidecar) {
        await writeFile(localSidecar, '<xmp/>');
      }

      bucket = new Map();
      // the asset row and the sidecar row the caller (multipart) or `complete` (resumable) wrote
      row = { originalPath: localOriginal, sidecarPath: withSidecar ? localSidecar : undefined };
      deleted = new Set();

      backend = {
        put: vi.fn(async (key: string, data: Readable | Buffer) => {
          const bytes = await readAll(data);
          if ((fault === 'originalPut' && key === originalKey) || (fault === 'sidecarPut' && key === sidecarKey)) {
            throw new Error('S3 put failed');
          }
          bucket.set(key, bytes);
          if (fault === 'originalPutStoresThenThrows' && key === originalKey) {
            throw new Error('S3 put timed out after storing');
          }
        }),
        delete: vi.fn((key: string) => {
          bucket.delete(key);
          return Promise.resolve();
        }),
        exists: vi.fn((key: string) => Promise.resolve(bucket.has(key))),
      };
      vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue(backend as any);
      mocks.storage.checkFileExists.mockImplementation((path: string) =>
        Promise.resolve(withSidecar && path === localSidecar),
      );

      mocks.galleryAsset.saveUploadMove.mockImplementation((original, sidecar) => {
        if (fault === 'saveThrows') {
          return Promise.reject(new Error('connection lost during COMMIT'));
        }
        // another writer's save, committed before this transaction
        Object.assign(row, fault === 'notSaved' ? otherWriter : {});
        // the transaction: both conditions, or no change at all
        if (row.originalPath !== original.from) {
          return Promise.resolve(false);
        }
        if (sidecar && row.sidecarPath !== undefined && row.sidecarPath !== sidecar.from) {
          return Promise.resolve(false);
        }
        row.originalPath = original.to;
        if (sidecar) {
          row.sidecarPath = sidecar.to;
        }
        return Promise.resolve(true);
      });
      mocks.asset.getById.mockImplementation(() => {
        if (reads === 'unreadable') {
          return Promise.reject(new Error('database unavailable'));
        }
        if (reads === 'assetGone') {
          return Promise.resolve(undefined);
        }
        const files = row.sidecarPath ? [{ type: 'sidecar', isEdited: false, path: row.sidecarPath }] : [];
        return Promise.resolve({ originalPath: row.originalPath, files } as any);
      });

      let unlinks = 0;
      mocks.storage.unlink.mockImplementation((path: string) => {
        unlinks++;
        if ((fault === 'firstUnlink' && unlinks === 1) || (fault === 'secondUnlink' && unlinks === 2)) {
          return Promise.reject(new Error('EACCES'));
        }
        deleted.add(path);
        return Promise.resolve();
      });
      mocks.job.queue.mockImplementation((item: any) => {
        if (item.name === 'FileDelete') {
          for (const file of item.data.files) {
            deleted.add(file);
          }
        }
        return Promise.resolve();
      });
    };

    afterEach(async () => {
      // the storage mock's media location (test/repositories/storage.repository.mock.ts)
      StorageCore.setMediaLocation('/data');
      await rm(mediaLocation, { recursive: true, force: true });
    });

    const present = (path: string) => (isDiskPath(path) ? !deleted.has(path) : bucket.has(path));

    /** Every path a row names is still there; a resumable upload's sidecar without a row is its local `<path>.xmp`. */
    const expectRowsResolve = ({ withSidecar }: { withSidecar: boolean }) => {
      expect({ original: row.originalPath, present: present(row.originalPath) }).toEqual({
        original: row.originalPath,
        present: true,
      });
      if (!withSidecar) {
        return;
      }
      const sidecar = row.sidecarPath ?? localSidecar;
      expect({ sidecar, present: present(sidecar) }).toEqual({ sidecar, present: true });
    };

    const expectNothingDeleted = () => {
      expect(deleted.values().toArray()).toEqual([]);
      expect(backend.delete).not.toHaveBeenCalled();
    };

    const moveMultipart = () =>
      sut.moveUploadToBackend(
        asset,
        { originalPath: localOriginal, size: 'original bytes'.length },
        { originalPath: localSidecar },
      );

    describe('through the resumable caller', () => {
      it('saves both keys, unlinks both local files and queues no FileDelete', async () => {
        await setUp({ kind: 'resumable', withSidecar: true });
        // the key a storage migration to S3 computes for the local file is the move's key
        expect(localOriginal).toBe(join(mediaLocation, originalKey));

        await sut.moveResumableUploadToBackend(asset, localOriginal);

        expect(row).toEqual({ originalPath: originalKey, sidecarPath: sidecarKey });
        expect(bucket.keys().toArray().toSorted()).toEqual([originalKey, sidecarKey].toSorted());
        expect(deleted.values().toArray().toSorted()).toEqual([localOriginal, localSidecar].toSorted());
        expect(mocks.job.queue).not.toHaveBeenCalled();
        expect(mocks.galleryAsset.saveUploadMove).toHaveBeenCalledWith(
          { id: assetId, from: localOriginal, to: originalKey },
          { from: localSidecar, to: sidecarKey },
        );
        expectRowsResolve({ withSidecar: true });
      });

      it('moves a file with no sidecar', async () => {
        await setUp({ kind: 'resumable', withSidecar: false });

        await sut.moveResumableUploadToBackend(asset, localOriginal);

        expect(mocks.galleryAsset.saveUploadMove).toHaveBeenCalledWith(
          { id: assetId, from: localOriginal, to: originalKey },
          undefined,
        );
        expect(row.originalPath).toBe(originalKey);
        expect(deleted.values().toArray()).toEqual([localOriginal]);
        expectRowsResolve({ withSidecar: false });
      });

      it('sends a sidecar file that has no row yet to the save, which inserts the row', async () => {
        await setUp({ kind: 'resumable', withSidecar: true });
        row.sidecarPath = undefined;

        await sut.moveResumableUploadToBackend(asset, localOriginal);

        expect(row).toEqual({ originalPath: originalKey, sidecarPath: sidecarKey });
        expectRowsResolve({ withSidecar: true });
      });

      it.each<Fault>(['originalPut', 'originalPutStoresThenThrows', 'sidecarPut'])(
        'a failed upload (%s) changes no row, deletes nothing and keeps every object it sent',
        async (fault) => {
          await setUp({ kind: 'resumable', withSidecar: true, fault });
          const before = bucket.keys().toArray();

          await expect(sut.moveResumableUploadToBackend(asset, localOriginal)).resolves.toBeUndefined();

          expect(row).toEqual({ originalPath: localOriginal, sidecarPath: localSidecar });
          expect(mocks.galleryAsset.saveUploadMove).not.toHaveBeenCalled();
          expectNothingDeleted();
          expect(bucket.size).toBeGreaterThanOrEqual(before.length);
          expectRowsResolve({ withSidecar: true });
        },
      );

      // its client has finished, so there is no upload left to fail
      it('logs a file it cannot read', async () => {
        await setUp({ kind: 'resumable', withSidecar: false });
        await rm(localOriginal);

        await expect(sut.moveResumableUploadToBackend(asset, localOriginal)).resolves.toBeUndefined();

        expectFailureLogged('ENOENT');
        expect(row.originalPath).toBe(localOriginal);
      });

      it('keeps the objects and the local files when another writer moved the asset first', async () => {
        await setUp({
          kind: 'resumable',
          withSidecar: true,
          fault: 'notSaved',
          otherWriter: { originalPath: '/elsewhere/2024/IMG_1.jpg' },
        });

        await expect(sut.moveResumableUploadToBackend(asset, localOriginal)).resolves.toBeUndefined();

        expect(row).toEqual({ originalPath: '/elsewhere/2024/IMG_1.jpg', sidecarPath: localSidecar });
        expect(bucket.keys().toArray().toSorted()).toEqual([originalKey, sidecarKey].toSorted());
        expectNothingDeleted();
        expect(mocks.logger.error).toHaveBeenCalledWith(
          expect.stringContaining('was changed by another writer'),
          expect.anything(),
        );
      });

      it('deletes nothing when the save has an unknown outcome', async () => {
        await setUp({ kind: 'resumable', withSidecar: true, fault: 'saveThrows' });

        await expect(sut.moveResumableUploadToBackend(asset, localOriginal)).resolves.toBeUndefined();

        expect(bucket.keys().toArray().toSorted()).toEqual([originalKey, sidecarKey].toSorted());
        expectNothingDeleted();
        expect(mocks.logger.error).toHaveBeenCalledWith(expect.stringContaining('unknown outcome'));
        expectRowsResolve({ withSidecar: true });
      });

      it.each<Fault>(['firstUnlink', 'secondUnlink'])(
        'reports no failure after the commit when an unlink throws (%s), and still unlinks the other file',
        async (fault) => {
          await setUp({ kind: 'resumable', withSidecar: true, fault });

          await sut.moveResumableUploadToBackend(asset, localOriginal);

          expect(row).toEqual({ originalPath: originalKey, sidecarPath: sidecarKey });
          expect(mocks.storage.unlink).toHaveBeenCalledTimes(2);
          expect(deleted.size).toBe(1);
          expect(mocks.logger.error).not.toHaveBeenCalledWith(
            expect.stringContaining('Failed to move upload'),
            expect.anything(),
          );
          expectRowsResolve({ withSidecar: true });
        },
      );
    });

    // the caller (AssetMediaService.uploadAsset) keeps the asset and its files on `true`, whether or not the move worked
    describe('through the multipart caller (the asset service)', () => {
      it('does nothing and leaves the asset to the caller when the write backend is disk', async () => {
        await setUp({ kind: 'multipart', withSidecar: true });
        vi.mocked(StorageService.getWriteBackend).mockReturnValue(new DiskStorageBackend(mediaLocation, {} as any));

        await expect(moveMultipart()).resolves.toBe(false);

        expect(backend.put).not.toHaveBeenCalled();
        expect(row).toEqual({ originalPath: localOriginal, sidecarPath: localSidecar });
        expectNothingDeleted();
      });

      it('saves both keys and unlinks both local files', async () => {
        await setUp({ kind: 'multipart', withSidecar: true });

        await expect(moveMultipart()).resolves.toBe(true);

        expect(row).toEqual({ originalPath: originalKey, sidecarPath: sidecarKey });
        expect(deleted.values().toArray().toSorted()).toEqual([localOriginal, localSidecar].toSorted());
        expect(mocks.logger.error).not.toHaveBeenCalled();
        expectRowsResolve({ withSidecar: true });
      });

      it.each<Fault>(['originalPutStoresThenThrows', 'sidecarPut'])(
        'deletes each object no row names when an upload fails (%s), and keeps the local files',
        async (fault) => {
          await setUp({ kind: 'multipart', withSidecar: true, fault });

          await expect(moveMultipart()).resolves.toBe(true);

          expect(bucket.size).toBe(0);
          expect(deleted.size).toBe(0);
          expect(row).toEqual({ originalPath: localOriginal, sidecarPath: localSidecar });
          expectFailureLogged(`Failed to move upload ${assetId}`);
          expectRowsResolve({ withSidecar: true });
        },
      );

      it('counts a missing asset as no row naming the objects', async () => {
        await setUp({ kind: 'multipart', withSidecar: true, fault: 'sidecarPut', reads: 'assetGone' });

        await expect(moveMultipart()).resolves.toBe(true);

        expect(backend.delete).toHaveBeenCalledWith(originalKey);
        expect(bucket.size).toBe(0);
      });

      it('keeps every object when the rows cannot be read', async () => {
        await setUp({
          kind: 'multipart',
          withSidecar: true,
          fault: 'originalPutStoresThenThrows',
          reads: 'unreadable',
        });

        await expect(moveMultipart()).resolves.toBe(true);

        expectFailureLogged('S3 put timed out after storing');
        expect(backend.delete).not.toHaveBeenCalled();
        expect(bucket.keys().toArray()).toEqual([originalKey]);
      });

      it('keeps an object a row names after another writer saved first, and deletes the one no row names', async () => {
        await setUp({
          kind: 'multipart',
          withSidecar: true,
          fault: 'notSaved',
          otherWriter: { originalPath: originalKey },
        });

        await expect(moveMultipart()).resolves.toBe(true);

        expectFailureLogged('was changed by another writer');
        expect(row).toEqual({ originalPath: originalKey, sidecarPath: localSidecar });
        expect(bucket.keys().toArray()).toEqual([originalKey]);
        expect(deleted.size).toBe(0);
        expectRowsResolve({ withSidecar: true });
      });

      // The client still has a good copy then, and deletes it when the upload is answered "created".
      describe('when a local file cannot be read either', () => {
        const damages = {
          'the original is gone': () => rm(localOriginal),
          'the original is cut short': () => writeFile(localOriginal, 'original'),
          // what a bad disk does: the path answers a stat, and reading it fails
          'reading the original fails': async () => {
            await rm(localOriginal);
            await mkdir(localOriginal);
          },
          'the sidecar is gone': () => rm(localSidecar),
        };

        it.each(Object.entries(damages))('fails the upload: %s', async (_, damage) => {
          await setUp({ kind: 'multipart', withSidecar: true, fault: 'originalPut' });
          await damage();

          await expect(moveMultipart()).rejects.toThrow();

          expect(row).toEqual({ originalPath: localOriginal, sidecarPath: localSidecar });
          expect(bucket.size).toBe(0);
        });

        // the asset is visible while its file is on the way, and an edit of its metadata writes into this very file
        it('keeps the asset when an edit has rewritten the sidecar', async () => {
          await setUp({ kind: 'multipart', withSidecar: true, fault: 'originalPut' });
          await writeFile(localSidecar, '<xmp>rating: 5</xmp>');

          await expect(moveMultipart()).resolves.toBe(true);
        });

        it('keeps the asset when another writer has moved the file', async () => {
          await setUp({ kind: 'multipart', withSidecar: true });
          mocks.galleryAsset.saveUploadMove.mockImplementation(async () => {
            await rm(localOriginal);
            row.originalPath = '/elsewhere/2024/IMG_1.jpg';
            return false;
          });

          await expect(moveMultipart()).resolves.toBe(true);
        });

        it('leaves an asset that was deleted meanwhile deleted', async () => {
          await setUp({ kind: 'multipart', withSidecar: true, fault: 'originalPut', reads: 'assetGone' });
          await rm(localOriginal);

          await expect(moveMultipart()).resolves.toBe(true);
        });
      });

      it('deletes nothing when the save has an unknown outcome', async () => {
        await setUp({ kind: 'multipart', withSidecar: true, fault: 'saveThrows' });

        await expect(moveMultipart()).resolves.toBe(true);

        expectFailureLogged('connection lost during COMMIT');
        expect(bucket.size).toBe(2);
        expectNothingDeleted();
        expectRowsResolve({ withSidecar: true });
      });
    });
  });
});
