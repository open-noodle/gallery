import { Reflector } from '@nestjs/core';
import { EventEmitter } from 'node:events';
import {
  AssetType,
  AssetVisibility,
  FilmShape,
  FilmStatus,
  JobName,
  JobStatus,
  MetadataKey,
  Permission,
} from 'src/enum.js';
import type { FilmCreateDto } from 'src/gallery/dtos/film.dto.js';
import { FilmService, isTitlePicture } from 'src/gallery/services/film.service.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { newUuid } from 'test/small.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

const png = (width: number, height: number) => {
  const file = Buffer.alloc(40);
  Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]).copy(file);
  file.write('IHDR', 12, 'latin1');
  file.writeUInt32BE(width, 16);
  file.writeUInt32BE(height, 20);
  return file;
};

describe('isTitlePicture', () => {
  it('takes a PNG of a sensible size only', () => {
    expect(isTitlePicture(png(1920, 1080))).toBe(true);
    expect(isTitlePicture(png(30_000, 30_000))).toBe(false);
    expect(isTitlePicture(png(0, 100))).toBe(false);
    expect(isTitlePicture(Buffer.from('#EXTM3U\nfile:///etc/passwd and some more text'))).toBe(false);
    expect(isTitlePicture(Buffer.alloc(0))).toBe(false);
  });
});

const ids = [newUuid(), newUuid(), newUuid()];
const dto = (values: Partial<FilmCreateDto> = {}) =>
  ({ assetIds: ids, shape: FilmShape.Landscape, hold: 3, ...values }) as FilmCreateDto;
const assets = (values: object = {}) =>
  ids.map((id) => ({ id, type: AssetType.Image, visibility: AssetVisibility.Timeline, ...values }));
const job = (id: string) => ({
  id,
  assetIds: ids,
  shape: FilmShape.Portrait,
  hold: 2,
  loopSamples: 100_000,
  hasMusic: true,
  hasTitle: true,
});
const probed = (values: object = {}) => ({
  format: { formatName: 'mov,mp4,m4a,3gp,3g2,mj2', duration: 10 },
  videoStreams: [{ index: 0, width: 1920, height: 1080, rotation: 90, colorTransfer: 1 }],
  audioStreams: [{ index: 1 }],
  ...values,
});
const ffmpeg = (mocks: ServiceMocks, code: number, message = '') => {
  mocks.process.spawn.mockImplementation((() => {
    const process = Object.assign(new EventEmitter(), { stderr: new EventEmitter() });
    setImmediate(() => {
      process.stderr.emit('data', Buffer.from(message));
      process.emit('close', code);
    });
    return process;
  }) as never);
};

describe(FilmService.name, () => {
  let sut: FilmService;
  let mocks: ServiceMocks;
  const auth = AuthFactory.create();
  const film = (values: object = {}) => ({
    id: newUuid(),
    ownerId: auth.user.id,
    title: 'Oslo',
    status: FilmStatus.Making,
    assetId: null,
    createdAt: new Date(),
    ...values,
  });

  beforeEach(() => {
    ({ sut, mocks } = newTestService(FilmService));
    mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(ids));
    mocks.asset.getByIds.mockResolvedValue(assets() as never);
    mocks.film.getAll.mockResolvedValue([]);
    mocks.film.deleteBefore.mockResolvedValue([]);
    mocks.film.create.mockResolvedValue(film());
  });

  describe('create', () => {
    it('hands the recipe to a job', async () => {
      const music = Buffer.from('song');
      const result = await sut.create(auth, dto({ title: 'Oslo', loopSamples: 814_208 }), {
        music: [{ buffer: music }],
        titlePicture: [{ buffer: png(1920, 1080) }],
      });
      expect(result).toMatchObject({ status: FilmStatus.Making, assetId: null, title: 'Oslo' });
      expect(mocks.film.create).toHaveBeenCalledWith(auth.user.id, 'Oslo');
      expect(mocks.storage.createFile).toHaveBeenCalledWith(expect.stringMatching(/\/music$/), music);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.FilmGenerate,
        data: {
          id: result.id,
          assetIds: ids,
          shape: FilmShape.Landscape,
          hold: 3,
          loopSamples: 814_208,
          hasMusic: true,
          hasTitle: true,
        },
      });
    });

    it('needs access to every photo', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(ids.slice(1)));
      await expect(sut.create(auth, dto(), {})).rejects.toThrow('Not found or no asset.download access');
      expect(mocks.film.create).not.toHaveBeenCalled();
    });

    it('needs an API key that may download', async () => {
      const key = (permissions: Permission[]) => AuthFactory.from().apiKey({ permissions }).build();
      const upload = { ...auth, apiKey: key([Permission.AssetUpload]).apiKey };
      await expect(sut.create(upload, dto(), {})).rejects.toThrow('Missing required permission: asset.download');
      const both = { ...auth, apiKey: key([Permission.AssetUpload, Permission.AssetDownload]).apiKey };
      await expect(sut.create(both, dto(), {})).resolves.toBeDefined();
    });

    it.each([
      ['what is neither a photo nor a video', { type: AssetType.Audio }, 'photos and videos only'],
      ['a locked photo', { visibility: AssetVisibility.Locked }, 'locked folder'],
    ])('refuses %s', async (_, values, message) => {
      mocks.asset.getByIds.mockResolvedValue(assets(values) as never);
      await expect(sut.create(auth, dto(), {})).rejects.toThrow(message);
      expect(mocks.job.queue).not.toHaveBeenCalled();
    });

    describe('with a video', () => {
      const [id, photo] = ids;
      beforeEach(() => {
        const [first, ...others] = assets();
        mocks.asset.getByIds.mockResolvedValue([{ ...first, type: AssetType.Video }, ...others] as never);
      });

      it('hands on which part of it to show, and forgets that of a photo', async () => {
        const clip = { assetId: id, start: 2.5, holds: 3 };
        await sut.create(auth, dto({ clips: [clip, { assetId: photo, start: 1, holds: 2 }], clipSound: true }), {});
        expect(mocks.job.queue).toHaveBeenCalledWith(
          expect.objectContaining({ data: expect.objectContaining({ clips: [clip], hasClipSound: true }) }),
        );
      });

      it('makes no film that is too long', async () => {
        const videos = Array.from({ length: 5 }, () => newUuid());
        mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(videos));
        mocks.asset.getByIds.mockResolvedValue(videos.map((id) => ({ id, type: AssetType.Video })) as never);
        const clips = videos.map((assetId) => ({ assetId, start: 0, holds: 8 }));
        const film = dto({ assetIds: videos, hold: 6, clips });
        await expect(sut.create(auth, film, {})).resolves.toBeDefined();
        await expect(sut.create(auth, { ...film, hold: 6.1 }, {})).rejects.toThrow('240 seconds');
      });
    });

    it('refuses a title that is no picture', async () => {
      await expect(sut.create(auth, dto(), { titlePicture: [{ buffer: Buffer.from('#EXTM3U') }] })).rejects.toThrow(
        'PNG',
      );
    });

    it('refuses a film when the quota is used up', async () => {
      const full = { ...auth, user: { ...auth.user, quotaSizeInBytes: 10, quotaUsageInBytes: 10 } };
      await expect(sut.create(full, dto(), {})).rejects.toThrow('Quota');
    });

    it('makes three at a time, not counting ones that were lost', async () => {
      const old = film({ createdAt: new Date(Date.now() - 7 * 3_600_000) });
      mocks.film.getAll.mockResolvedValue([film(), film(), old]);
      await expect(sut.create(auth, dto(), {})).resolves.toBeDefined();
      mocks.film.getAll.mockResolvedValue([film(), film(), film()]);
      await expect(sut.create(auth, dto(), {})).rejects.toThrow('Only 3 films');
    });

    it('leaves nothing behind when the song cannot be kept', async () => {
      mocks.storage.createFile.mockRejectedValue(new Error('disk full'));
      await expect(sut.create(auth, dto(), { music: [{ buffer: Buffer.from('song') }] })).rejects.toThrow('disk full');
      expect(mocks.film.update).toHaveBeenCalledWith(expect.any(String), { status: FilmStatus.Failed });
      expect(mocks.storage.unlinkDir).toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalled();
    });
  });

  describe('getAll', () => {
    it('lists those of the last week', async () => {
      mocks.film.getAll.mockResolvedValue([]);
      await sut.getAll(auth);
      const [, since] = mocks.film.getAll.mock.calls[0];
      expect(Math.round((Date.now() - since.getTime()) / 86_400_000)).toBe(7);
    });

    it('calls a film failed that nobody is making anymore', async () => {
      mocks.film.getAll.mockResolvedValue([film(), film({ createdAt: new Date(Date.now() - 7 * 3_600_000) })]);
      const films = await sut.getAll(auth);
      expect(films.map(({ status }) => status)).toEqual([FilmStatus.Making, FilmStatus.Failed]);
    });
  });

  describe('handleFilmGenerate', () => {
    beforeEach(() => {
      mocks.user.get.mockResolvedValue(auth.user as never);
      mocks.asset.getForThumbnail.mockImplementation((id) => Promise.resolve({ path: `/data/${id}.jpg` }) as never);
      mocks.media.getImageMetadata.mockResolvedValue({ width: 1440, height: 1080 } as never);
      mocks.crypto.hashFile.mockResolvedValue(Buffer.from('checksum'));
      mocks.storage.stat.mockResolvedValue({ size: 1000 } as never);
      mocks.asset.create.mockResolvedValue({ id: 'film-asset', ownerId: auth.user.id } as never);
    });

    const make = async (values: object = {}) => {
      ffmpeg(mocks, 0);
      const row = film();
      mocks.film.get.mockResolvedValue(row);
      await expect(sut.handleFilmGenerate({ ...job(row.id), ...values })).resolves.toBe(JobStatus.Success);
      return (mocks.process.spawn.mock.calls[0][1] as unknown as string[]).join(' ');
    };

    it('runs where edits do, not behind an import', () => {
      expect(new Reflector().get(MetadataKey.JobConfig, sut.handleFilmGenerate)).toMatchObject({ queue: 'editor' });
    });

    it('adds the film to the library, and throws the song away', async () => {
      ffmpeg(mocks, 0);
      const row = film();
      mocks.film.get.mockResolvedValue(row);
      await expect(sut.handleFilmGenerate(job(row.id))).resolves.toBe(JobStatus.Success);

      const args = mocks.process.spawn.mock.calls[0][1] as unknown as string[];
      expect(args.filter((value) => value.endsWith('.jpg'))).toEqual(ids.map((id) => `/data/${id}.jpg`));
      expect(args.join(' ')).toContain('s=1080x1920');
      expect(mocks.asset.create).toHaveBeenCalledWith(
        expect.objectContaining({ ownerId: auth.user.id, type: AssetType.Video, originalFileName: 'Oslo.mp4' }),
      );
      expect(mocks.film.update).toHaveBeenCalledWith(row.id, { status: FilmStatus.Ready, assetId: 'film-asset' });
      expect(mocks.storage.unlinkDir).toHaveBeenCalledWith(expect.stringContaining(row.id), expect.anything());
    });

    describe('with a video', () => {
      beforeEach(() => {
        mocks.media.probe.mockResolvedValue(probed() as never);
        mocks.asset.getForVideo.mockImplementation((id) =>
          Promise.resolve(id === ids[0] ? { originalPath: '/data/a.mov', encodedVideoPath: '/data/a.mp4' } : undefined),
        );
      });

      it('shows the part that was chosen of what is also played, turned as it is there', async () => {
        const args = await make({ clips: [{ assetId: ids[0], start: 3, holds: 2 }], hasClipSound: true });
        expect(args).toContain('-ss 3 -t 4.2');
        expect(args).toContain('-i /data/a.mp4');
        expect(args).toContain('[0:1]aresample');
        // Upright, it fills the upright film.
        expect(args).not.toContain('[b0]');
      });

      it('is silent unless asked for its sound, and starts at its beginning', async () => {
        const args = await make();
        expect(args).toContain('-ss 0 -t 2.2');
        expect(args).not.toContain('[0:1]');
      });

      it('starts at the beginning of a video that was made shorter since', async () => {
        expect(await make({ clips: [{ assetId: ids[0], start: 60, holds: 1 }] })).toContain('-ss 0 ');
      });

      it.each([
        ['a playlist', probed({ format: { formatName: 'hls', duration: 10 } })],
        ['only sound', probed({ videoStreams: [] })],
      ])('shows a still picture for as long when the file is %s', async (_, probe) => {
        mocks.media.probe.mockResolvedValue(probe as never);
        const args = await make({ clips: [{ assetId: ids[0], start: 3, holds: 2 }] });
        expect(args).toContain(`/data/${ids[0]}.jpg`);
        expect(args).not.toContain('/data/a.mp4');
        expect(args).toContain('offset=3.8[x1]');
      });
    });

    it('says so when it cannot be made, and leaves no file', async () => {
      ffmpeg(mocks, 1, 'Invalid data');
      const row = film();
      mocks.film.get.mockResolvedValue(row);
      await expect(sut.handleFilmGenerate(job(row.id))).resolves.toBe(JobStatus.Failed);
      expect(mocks.asset.create).not.toHaveBeenCalled();
      expect(mocks.film.update).toHaveBeenCalledWith(row.id, { status: FilmStatus.Failed });
      expect(mocks.storage.unlink).toHaveBeenCalledWith(expect.stringMatching(/\.mp4$/));
      expect(mocks.storage.unlinkDir).toHaveBeenCalled();
    });

    it('leaves out a photo deleted since, and gives up when too few are left', async () => {
      ffmpeg(mocks, 0);
      const row = film();
      mocks.film.get.mockResolvedValue(row);
      mocks.asset.getForThumbnail.mockImplementationOnce(() => Promise.reject(new Error('no result')));
      await expect(sut.handleFilmGenerate(job(row.id))).resolves.toBe(JobStatus.Failed);
      expect(mocks.process.spawn).not.toHaveBeenCalled();

      mocks.asset.getForThumbnail.mockImplementationOnce(() => Promise.reject(new Error('no result')));
      const more = { ...job(row.id), assetIds: [...ids, newUuid()] };
      await expect(sut.handleFilmGenerate(more)).resolves.toBe(JobStatus.Success);
    });

    it.each([undefined, film({ status: FilmStatus.Ready, assetId: 'film-asset' })])(
      'does not make one twice',
      async (row) => {
        mocks.film.get.mockResolvedValue(row);
        await expect(sut.handleFilmGenerate(job(newUuid()))).resolves.toBe(JobStatus.Skipped);
        expect(mocks.process.spawn).not.toHaveBeenCalled();
      },
    );
  });
});
