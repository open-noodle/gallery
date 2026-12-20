/**
`BackendMediaServer.writeMotionVideo` stores the video a metadata extraction cut out of a motion photo. The extraction
creates the video's asset row, counts its usage and links the still photo before the file is written, so a write that
fails would leave a row naming a file that was never stored. These tests fail the write in several ways, on an S3 key
and on a disk path, and check what is removed again and what is kept.
*/
import { existsSync, mkdirSync } from 'node:fs';
import { mkdtemp, readFile, rm, stat, unlink, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { Mock } from 'vitest';
import { BackendMediaServer } from 'src/gallery/utils/backend-media-server.js';
import { BaseService } from 'src/services/base.service.js';
import { StorageService } from 'src/services/storage.service.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

describe(`${BackendMediaServer.name} writeMotionVideo`, () => {
  let sut: BackendMediaServer;
  let mocks: ServiceMocks;

  const video = Buffer.from('motion video');
  const still = { ownerId: 'user-1', isExternal: false };

  beforeEach(() => {
    let service: BaseService;
    ({ sut: service, mocks } = newTestService(BaseService));
    sut = (service as any).backendMedia;
    mocks.galleryAsset.removeUnwrittenMotionVideo.mockResolvedValue(true);
  });

  afterEach(() => {
    // vitest.config.mjs sets no restoreMocks, so a StorageService spy would leak into later tests
    vi.restoreAllMocks();
  });

  describe('on an S3 key', () => {
    const motion = { id: 'motion-1', originalPath: 'encoded-video/user-1/mo/ti/motion-1-MP.mp4' };
    /** what the bucket holds */
    let objects: Map<string, Buffer>;
    let s3: {
      exists: Mock<(key: string) => Promise<boolean>>;
      put: Mock<(key: string, data: Buffer) => Promise<void>>;
      stat: Mock<(key: string) => Promise<{ size: number }>>;
      delete: Mock<(key: string) => Promise<void>>;
    };

    const putFails = () => s3.put.mockRejectedValue(new Error('S3 put failed'));

    beforeEach(() => {
      objects = new Map();
      s3 = {
        exists: vi.fn((key: string) => Promise.resolve(objects.has(key))),
        put: vi.fn((key: string, data: Buffer) => {
          objects.set(key, data);
          return Promise.resolve();
        }),
        stat: vi.fn((key: string) => {
          const object = objects.get(key);
          return object
            ? Promise.resolve({ size: object.byteLength })
            : Promise.reject(Object.assign(new Error('NotFound'), { $metadata: { httpStatusCode: 404 } }));
        }),
        delete: vi.fn((key: string) => {
          objects.delete(key);
          return Promise.resolve();
        }),
      };
      vi.spyOn(StorageService, 'backendFor').mockReturnValue(s3 as never);
    });

    it('writes the video and removes nothing', async () => {
      await expect(sut.writeMotionVideo(still, motion, video, true)).resolves.toBe(true);

      expect(objects.get(motion.originalPath)).toEqual(video);
      expect(s3.put).toHaveBeenCalledWith(motion.originalPath, video, { contentType: 'video/mp4' });
      expect(mocks.galleryAsset.removeUnwrittenMotionVideo).not.toHaveBeenCalled();
      expect(s3.delete).not.toHaveBeenCalled();
    });

    it('leaves a video that is already there and removes nothing', async () => {
      objects.set(motion.originalPath, video);

      await expect(sut.writeMotionVideo(still, motion, video, false)).resolves.toBe(false);

      expect(s3.put).not.toHaveBeenCalled();
      expect(mocks.galleryAsset.removeUnwrittenMotionVideo).not.toHaveBeenCalled();
    });

    it('removes the row this extraction created, with its usage, when the put fails, and throws the put error', async () => {
      putFails();

      await expect(sut.writeMotionVideo(still, motion, video, true)).rejects.toThrow('S3 put failed');

      expect(mocks.galleryAsset.removeUnwrittenMotionVideo).toHaveBeenCalledExactlyOnceWith({
        id: motion.id,
        path: motion.originalPath,
        ownerId: still.ownerId,
        usage: video.byteLength,
      });
      expect(s3.delete).toHaveBeenCalledWith(motion.originalPath);
      expect(mocks.logger.warn).toHaveBeenCalledWith(expect.stringContaining(motion.id));
    });

    it('removes the row when the existence check fails before any put', async () => {
      s3.exists.mockRejectedValue(new Error('S3 is unreachable'));

      await expect(sut.writeMotionVideo(still, motion, video, true)).rejects.toThrow('S3 is unreachable');

      expect(s3.put).not.toHaveBeenCalled();
      expect(mocks.galleryAsset.removeUnwrittenMotionVideo).toHaveBeenCalledTimes(1);
    });

    it('takes back no usage for a photo of an external library, which counted none', async () => {
      putFails();

      await expect(sut.writeMotionVideo({ ...still, isExternal: true }, motion, video, true)).rejects.toThrow(
        'S3 put failed',
      );

      expect(mocks.galleryAsset.removeUnwrittenMotionVideo).toHaveBeenCalledWith(
        expect.objectContaining({ id: motion.id, usage: 0 }),
      );
    });

    it('leaves a row that was there before this extraction', async () => {
      putFails();

      await expect(sut.writeMotionVideo(still, motion, video, false)).rejects.toThrow('S3 put failed');

      expect(mocks.galleryAsset.removeUnwrittenMotionVideo).not.toHaveBeenCalled();
      expect(s3.stat).not.toHaveBeenCalled();
      expect(s3.delete).not.toHaveBeenCalled();
    });

    it('keeps the row when the whole video is in the bucket although the put reported a failure', async () => {
      // another extraction of the same video shares the row and wrote the object, or the store kept the put
      s3.put.mockImplementation((key: string, data: Buffer) => {
        objects.set(key, data);
        return Promise.reject(new Error('S3 put failed'));
      });

      await expect(sut.writeMotionVideo(still, motion, video, true)).rejects.toThrow('S3 put failed');

      expect(mocks.galleryAsset.removeUnwrittenMotionVideo).not.toHaveBeenCalled();
      expect(s3.delete).not.toHaveBeenCalled();
      expect(objects.get(motion.originalPath)).toEqual(video);
    });

    it('removes the row and the object when only a part of the video is in the bucket', async () => {
      s3.put.mockImplementation((key: string, data: Buffer) => {
        objects.set(key, data.subarray(0, 3));
        return Promise.reject(new Error('S3 put failed'));
      });

      await expect(sut.writeMotionVideo(still, motion, video, true)).rejects.toThrow('S3 put failed');

      expect(mocks.galleryAsset.removeUnwrittenMotionVideo).toHaveBeenCalledTimes(1);
      expect(objects.has(motion.originalPath)).toBe(false);
    });

    it('removes the row when the bucket cannot be asked what it holds', async () => {
      putFails();
      s3.stat.mockRejectedValue(
        Object.assign(new Error('Service Unavailable'), { $metadata: { httpStatusCode: 503 } }),
      );
      s3.delete.mockRejectedValue(new Error('Service Unavailable'));

      await expect(sut.writeMotionVideo(still, motion, video, true)).rejects.toThrow('S3 put failed');

      expect(mocks.galleryAsset.removeUnwrittenMotionVideo).toHaveBeenCalledTimes(1);
    });

    it('deletes no object when no row was removed', async () => {
      putFails();
      mocks.galleryAsset.removeUnwrittenMotionVideo.mockResolvedValue(false);

      await expect(sut.writeMotionVideo(still, motion, video, true)).rejects.toThrow('S3 put failed');

      expect(s3.delete).not.toHaveBeenCalled();
      expect(mocks.logger.warn).not.toHaveBeenCalled();
    });

    it('logs and still throws the put error when the row cannot be removed', async () => {
      putFails();
      mocks.galleryAsset.removeUnwrittenMotionVideo.mockRejectedValue(new Error('database is down'));

      await expect(sut.writeMotionVideo(still, motion, video, true)).rejects.toThrow('S3 put failed');

      expect(mocks.logger.error).toHaveBeenCalledWith(expect.stringContaining('database is down'));
      expect(s3.delete).not.toHaveBeenCalled();
    });
  });

  describe('on a disk path', () => {
    let folder: string;
    let motion: { id: string; originalPath: string };

    beforeEach(async () => {
      folder = await mkdtemp(join(tmpdir(), 'gallery-motion-video-'));
      motion = { id: 'motion-1', originalPath: join(folder, 'encoded-video', 'user-1', 'motion-1-MP.mp4') };

      // the mocked StorageRepository works on real files under `folder`
      mocks.storage.checkFileExists.mockImplementation((path: string) => Promise.resolve(existsSync(path)));
      mocks.storage.mkdirSync.mockImplementation((path: string) => void mkdirSync(path, { recursive: true }));
      mocks.storage.createFile.mockImplementation((path: string, data: Buffer) =>
        writeFile(path, data, { flag: 'wx' }),
      );
      mocks.storage.stat.mockImplementation((path: string) => stat(path));
      mocks.storage.unlink.mockImplementation((path: string) => unlink(path));
    });

    afterEach(async () => {
      await rm(folder, { recursive: true, force: true });
    });

    it('writes the video and removes nothing', async () => {
      await expect(sut.writeMotionVideo(still, motion, video, true)).resolves.toBe(true);

      await expect(readFile(motion.originalPath)).resolves.toEqual(video);
      expect(mocks.galleryAsset.removeUnwrittenMotionVideo).not.toHaveBeenCalled();
    });

    it('removes the row and the partial file when the disk write stops half way', async () => {
      mocks.storage.createFile.mockImplementation(async (path: string, data: Buffer) => {
        await writeFile(path, data.subarray(0, 3), { flag: 'wx' });
        throw Object.assign(new Error('ENOSPC: no space left on device'), { code: 'ENOSPC' });
      });

      await expect(sut.writeMotionVideo(still, motion, video, true)).rejects.toThrow('ENOSPC');

      expect(mocks.galleryAsset.removeUnwrittenMotionVideo).toHaveBeenCalledExactlyOnceWith({
        id: motion.id,
        path: motion.originalPath,
        ownerId: still.ownerId,
        usage: video.byteLength,
      });
      expect(existsSync(motion.originalPath)).toBe(false);
    });

    it('removes the row when the folder cannot be created', async () => {
      mocks.storage.mkdirSync.mockImplementation(() => {
        throw Object.assign(new Error('EACCES: permission denied'), { code: 'EACCES' });
      });

      await expect(sut.writeMotionVideo(still, motion, video, true)).rejects.toThrow('EACCES');

      expect(mocks.galleryAsset.removeUnwrittenMotionVideo).toHaveBeenCalledTimes(1);
    });

    it('keeps the row and the file when another extraction of the same video wrote it first', async () => {
      // both extractions saw no file; the other one created it, so this exclusive create fails with EEXIST
      mocks.storage.createFile.mockImplementation(async (path: string, data: Buffer) => {
        await writeFile(path, data, { flag: 'wx' });
        await writeFile(path, data, { flag: 'wx' });
      });

      await expect(sut.writeMotionVideo(still, motion, video, true)).rejects.toThrow('EEXIST');

      expect(mocks.galleryAsset.removeUnwrittenMotionVideo).not.toHaveBeenCalled();
      await expect(readFile(motion.originalPath)).resolves.toEqual(video);
    });

    it('keeps the row and the file while another extraction of the same video is still writing it', async () => {
      // the other extraction has created the file and written only a part of it so far
      mocks.storage.createFile.mockImplementation(async (path: string, data: Buffer) => {
        await writeFile(path, data.subarray(0, 3), { flag: 'wx' });
        await writeFile(path, data, { flag: 'wx' });
      });

      await expect(sut.writeMotionVideo(still, motion, video, true)).rejects.toThrow('EEXIST');

      expect(mocks.galleryAsset.removeUnwrittenMotionVideo).not.toHaveBeenCalled();
      expect(mocks.storage.unlink).not.toHaveBeenCalled();
      await expect(readFile(motion.originalPath)).resolves.toEqual(video.subarray(0, 3));
    });
  });
});
