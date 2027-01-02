import { NotFoundException } from '@nestjs/common';
import { Kysely } from 'kysely';
import { execFileSync } from 'node:child_process';
import { once } from 'node:events';
import { mkdtempDisposableSync, readFileSync } from 'node:fs';
import { rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { Readable } from 'node:stream';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import { S3StorageBackend } from 'src/backends/s3-storage.backend.js';
import { StorageCore } from 'src/cores/storage.core.js';
import { AssetType, HlsVideoResolution, JobStatus, VideoCodec } from 'src/enum.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { VideoTrimRepository } from 'src/gallery/repositories/video-trim.repository.js';
import { VideoTrimService } from 'src/gallery/services/video-trim.service.js';
import { AssetFileRepository } from 'src/repositories/asset-file.repository.js';
import { AssetJobRepository } from 'src/repositories/asset-job.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { MediaRepository } from 'src/repositories/media.repository.js';
import { ProcessRepository } from 'src/repositories/process.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { VideoStreamRepository } from 'src/repositories/video-stream.repository.js';
import { DB } from 'src/schema/index.js';
import { HlsService } from 'src/services/hls.service.js';
import { StorageService } from 'src/services/storage.service.js';
import { TranscodingService } from 'src/services/transcoding.service.js';
import type { Bitmap } from 'src/types.js';
import { ExifTestContext } from 'test/medium.factory.js';
import { factory, newUuid } from 'test/small.factory.js';
import { getKyselyDB, newTestService } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

afterEach(() => {
  StorageCore.reset();
  vi.restoreAllMocks();
});

function useBucket(directory: string, originalPath: string): string {
  const key = 'upload/original.mp4';
  const files = new Map<string, Buffer>([[key, readFileSync(originalPath)]]);
  const materialize = async (path: string): Promise<string> => {
    const tempPath = join(directory, `${newUuid()}.mp4`);
    const file = files.get(path);
    if (!file) {
      throw new Error(`Missing object: ${path}`);
    }
    await writeFile(tempPath, file);
    return tempPath;
  };
  const bucket = {
    getReadableUrl: materialize,
    put: async (path: string, data: Readable | Buffer): Promise<void> => {
      files.set(path, Buffer.isBuffer(data) ? data : Buffer.concat(await data.toArray()));
    },
    downloadToTemp: async (path: string) => {
      const tempPath = await materialize(path);
      return { tempPath, cleanup: () => rm(tempPath) };
    },
  } as S3StorageBackend;
  vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue(bucket);
  vi.spyOn(StorageService, 'backendFor').mockReturnValue(bucket);
  return key;
}

describe('Realtime HLS after trimming', () => {
  it.each([
    { backend: 'disk', legacy: false },
    { backend: 'S3', legacy: false },
    { backend: 'S3', legacy: true },
  ])(
    'seeks to the last second of the edited video on $backend (legacy=$legacy)',
    async ({ backend, legacy }) => {
      using directory = mkdtempDisposableSync(join(tmpdir(), 'gallery-trim-hls-'));
      const originalPath = join(directory.path, 'original.mp4');
      execFileSync('ffmpeg', [
        '-loglevel',
        'error',
        '-f',
        'lavfi',
        '-i',
        'color=black:s=640x480:r=10:d=9',
        '-vf',
        "drawbox=color=white:t=fill:enable='between(t,6,6.99)'",
        '-c:v',
        'libx264',
        '-g',
        '10',
        '-bf',
        '0',
        '-sc_threshold',
        '0',
        originalPath,
      ]);

      const ctx = new ExifTestContext(database);
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id, originalPath, type: AssetType.Video });
      await ctx.sut.handleMetadataExtraction({ id: asset.id });
      if (backend === 'S3') {
        const key = useBucket(directory.path, originalPath);
        await database.updateTable('asset').set({ originalPath: key }).where('id', '=', asset.id).execute();
      }

      const repositories = {
        asset: ctx.get(AssetRepository),
        assetFile: ctx.get(AssetFileRepository),
        assetJob: ctx.get(AssetJobRepository),
        galleryAsset: ctx.get(GalleryAssetRepository),
        media: ctx.get(MediaRepository),
        storage: ctx.get(StorageRepository),
        videoTrim: ctx.get(VideoTrimRepository),
        videoStream: new VideoStreamRepository(database),
      };
      const size = { width: 640, height: 480 };
      vi.spyOn(repositories.media, 'getImageMetadata').mockResolvedValue(size);
      vi.spyOn(repositories.media, 'decodeImage').mockResolvedValue({
        ...size,
        isTransparent: false,
        [Symbol.dispose]: () => {},
      } as Bitmap);
      vi.spyOn(repositories.media, 'generateThumbhash').mockResolvedValue(Buffer.from('thumbhash'));
      vi.spyOn(repositories.media, 'generateThumbnail').mockImplementation((_input, _options, output) =>
        writeFile(output, Buffer.from('thumbnail')),
      );
      const trim = newTestService(VideoTrimService, repositories);
      const realtime = { enabled: true, videoCodecs: [VideoCodec.H264], resolutions: [HlsVideoResolution.p480] };
      trim.mocks.systemMetadata.get.mockResolvedValue({ ffmpeg: { realtime } });
      trim.mocks.person.getFaces.mockResolvedValue([]);
      trim.mocks.ocr.getByAssetId.mockResolvedValue([]);
      await repositories.videoTrim.upsert(asset.id, 2, 7);

      const hls = newTestService(HlsService, repositories);
      const process = new ProcessRepository();
      const spawn = vi.spyOn(process, 'spawn');
      const worker = newTestService(TranscodingService, { ...repositories, process });
      StorageCore.setMediaLocation(directory.path);
      const auth = factory.auth({ user: { id: user.id } });
      const sessionId = newUuid();
      worker.mocks.systemMetadata.get.mockResolvedValue({ ffmpeg: { realtime } });
      hls.mocks.systemMetadata.get.mockResolvedValue({ ffmpeg: { realtime } });
      hls.mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));

      hls.mocks.crypto.randomUUID.mockReturnValue(sessionId);
      hls.mocks.websocket.serverSend.mockImplementation((...args) => {
        if (args[0] === 'HlsSessionRequest') {
          queueMicrotask(() => hls.sut.onSessionResult({ sessionId }));
        }
      });

      await expect(hls.sut.getMainPlaylist(auth, asset.id)).rejects.toBeInstanceOf(NotFoundException);
      expect(hls.mocks.websocket.serverSend).not.toHaveBeenCalled();
      await expect(trim.sut.handleVideoTrimGenerate({ id: asset.id })).resolves.toBe(JobStatus.Success);

      if (legacy) {
        await repositories.videoTrim.setDuration(asset.id, 5000, null);
      }

      try {
        await worker.sut.onSessionRequest({ sessionId, assetId: asset.id, ownerId: user.id });
        const main = await hls.sut.getMainPlaylist(auth, asset.id);
        expect(main).toContain('FRAME-RATE=10.000');
        const variant = /\/(\d+)\/playlist\.m3u8/.exec(main);
        expect(variant).not.toBeNull();
        const variantIndex = Number(variant![1]);
        const { asset: other } = await ctx.newAsset({ ownerId: user.id, type: AssetType.Video });
        const otherSessionId = newUuid();
        await worker.sut.onSessionRequest({ sessionId: otherSessionId, assetId: other.id, ownerId: user.id });
        expect(worker.mocks.websocket.serverSend).toHaveBeenCalledWith('HlsSessionResult', {
          sessionId: otherSessionId,
        });
        for (const invalidSessionId of [newUuid(), otherSessionId]) {
          await expect(
            hls.sut.getMediaPlaylist(auth, asset.id, invalidSessionId, variantIndex, 4.5),
          ).rejects.toBeInstanceOf(NotFoundException);
        }
        expect(hls.mocks.websocket.serverSend).not.toHaveBeenCalledWith('HlsSegmentRequest', expect.anything());

        const playlist = await hls.sut.getMediaPlaylist(auth, asset.id, sessionId, variantIndex, 4.5);
        const durations = playlist
          .matchAll(/#EXTINF:([\d.]+),/g)
          .map((match) => Number(match[1]))
          .toArray();
        expect(durations).toEqual([2, 2, 1]);
        expect(playlist.trimEnd()).toMatch(/seg_2\.m4s\n#EXT-X-ENDLIST$/);
        const seek = { sessionId, assetId: asset.id, variantIndex, segmentIndex: 2 };
        expect(hls.mocks.websocket.serverSend).toHaveBeenCalledWith('HlsSegmentRequest', seek);

        await worker.sut.onSegmentRequest(seek);
        expect(spawn).toHaveBeenCalledOnce();
        const child = spawn.mock.results[0].value;
        const [code] = await once(child, 'close');
        expect(code).toBe(0);
        const output = dirname(spawn.mock.calls[0][1].at(-1)!);
        const input = Buffer.concat([readFileSync(join(output, 'init.mp4')), readFileSync(join(output, 'seg_2.m4s'))]);
        const frames = execFileSync(
          'ffmpeg',
          [
            '-loglevel',
            'error',
            '-i',
            'pipe:0',
            '-vf',
            'scale=2:2,format=gray',
            '-fps_mode',
            'passthrough',
            '-f',
            'rawvideo',
            'pipe:1',
          ],
          { input },
        );
        expect(frames).toHaveLength(10 * 4);
        expect(frames.every((pixel) => pixel > 200)).toBe(true);
      } finally {
        await worker.sut.onShutdown();
      }
    },
    30_000,
  );
});
