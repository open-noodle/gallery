import { BadRequestException, ForbiddenException, Injectable } from '@nestjs/common';
import { randomUUID } from 'node:crypto';
import { join } from 'node:path';
import sanitize from 'sanitize-filename';
import { StorageCore } from 'src/cores/storage.core.js';
import { OnJob } from 'src/decorators.js';
import { AssetMediaStatus } from 'src/dtos/asset-media-response.dto.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import type { SystemConfig } from 'src/dtos/config.dto.js';
import {
  AssetFileType,
  AssetType,
  AssetVisibility,
  FilmStatus,
  JobName,
  JobStatus,
  Permission,
  QueueName,
  StorageFolder,
} from 'src/enum.js';
import {
  FilmFieldName,
  type FilmClipDto,
  type FilmCreateDto,
  type FilmResponseDto,
} from 'src/gallery/dtos/film.dto.js';
import type { FilmRepository } from 'src/gallery/repositories/film.repository.js';
import {
  FILM_SIZES,
  MAX_FILM_LENGTH,
  MIN_FILM_PHOTOS,
  filmArguments,
  filmLength,
  filmToneMap,
  isVideoFormat,
  type FilmPhoto,
} from 'src/gallery/utils/film.js';
import { AssetMediaService } from 'src/services/asset-media.service.js';
import { BaseService } from 'src/services/base.service.js';
import type { JobOf } from 'src/types.js';
import { isGranted, requireQuota } from 'src/utils/access.js';
import { isVideoRotated } from 'src/utils/media.js';

type Film = NonNullable<Awaited<ReturnType<FilmRepository['get']>>>;
type File = Pick<Express.Multer.File, 'buffer'>;
export type FilmFiles = { [FilmFieldName.Music]?: File[]; [FilmFieldName.Title]?: File[] };

/** Bytes of a song or a title picture at most. */
export const MAX_FILM_FILE = 40 * 1024 * 1024;
/** Films of one person being made at a time: each keeps the processor busy for a while. */
export const MAX_MAKING = 3;
/** Days the list of films shows one. */
const KEPT_DAYS = 7;
const keptSince = () => new Date(Date.now() - KEPT_DAYS * 86_400_000);
/** Nothing takes this long. The server was stopped, or its queue was cleared. */
const LOST_AFTER_HOURS = 6;
const RENDER_TIMEOUT = 60 * 60 * 1000;
const MAX_TITLE_SIDE = 4096;

const PNG_START = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);

const clipOf = (clips: FilmClipDto[], id: string) => clips.find(({ assetId }) => assetId === id);

/** A small PNG can hold a picture that fills the memory, so its size is read before anything opens it. */
export const isTitlePicture = (file: Buffer) => {
  if (file.length < 33 || !file.subarray(0, 8).equals(PNG_START) || file.toString('latin1', 12, 16) !== 'IHDR') {
    return false;
  }
  const [width, height] = [file.readUInt32BE(16), file.readUInt32BE(20)];
  return Math.min(width, height) > 0 && Math.max(width, height) <= MAX_TITLE_SIDE;
};

/** Photos with music as a video: see specs/2026-12-25-films-design.md. */
@Injectable()
export class FilmService extends BaseService {
  async getAll(auth: AuthDto): Promise<FilmResponseDto[]> {
    const films = await this.filmRepository.getAll(auth.user.id, keptSince());
    return films.map((film) => this.map(film));
  }

  async create(auth: AuthDto, dto: FilmCreateDto, files: FilmFiles): Promise<FilmResponseDto> {
    // The guard asked an API key for asset.upload only, and a film is also a copy of its photos.
    if (auth.apiKey && !isGranted({ requested: [Permission.AssetDownload], current: auth.apiKey.permissions })) {
      throw new ForbiddenException(`Missing required permission: ${Permission.AssetDownload}`);
    }
    await this.requireAccess({ auth, permission: Permission.AssetDownload, ids: dto.assetIds });
    requireQuota(auth, 1);

    const assets = await this.assetRepository.getByIds([...new Set(dto.assetIds)]);
    if (assets.some(({ type }) => type !== AssetType.Image && type !== AssetType.Video)) {
      throw new BadRequestException('A film is made of photos and videos only');
    }
    // A photo has no parts to choose from.
    const videos = new Set(assets.filter(({ type }) => type === AssetType.Video).map(({ id }) => id));
    const clips = (dto.clips ?? []).filter(({ assetId }) => videos.has(assetId));
    const length = filmLength({ photos: dto.assetIds.map((id) => clipOf(clips, id) ?? {}), hold: dto.hold });
    if (length > MAX_FILM_LENGTH) {
      throw new BadRequestException(`A film can be ${MAX_FILM_LENGTH} seconds long at most`);
    }
    // The film goes to the timeline, and would show there what was locked away.
    if (assets.some(({ visibility }) => visibility === AssetVisibility.Locked)) {
      throw new BadRequestException('A film cannot show photos of the locked folder');
    }

    const music = files[FilmFieldName.Music]?.[0]?.buffer;
    const title = files[FilmFieldName.Title]?.[0]?.buffer;
    if (title && !isTitlePicture(title)) {
      throw new BadRequestException('The title has to be a PNG picture');
    }

    await this.forgetOld(auth.user.id);
    const films = await this.getAll(auth);
    const making = films.filter(({ status }) => status === FilmStatus.Making);
    if (making.length >= MAX_MAKING) {
      throw new BadRequestException(`Only ${MAX_MAKING} films can be made at a time`);
    }

    const film = await this.filmRepository.create(auth.user.id, dto.title ?? '');
    const folder = this.folderOf(film);
    try {
      this.storageRepository.mkdirSync(folder);
      if (music) {
        await this.storageRepository.createFile(join(folder, 'music'), music);
      }
      if (title) {
        await this.storageRepository.createFile(join(folder, 'title.png'), title);
      }
      await this.jobRepository.queue({
        name: JobName.FilmGenerate,
        data: {
          id: film.id,
          assetIds: dto.assetIds,
          shape: dto.shape,
          hold: dto.hold,
          ...(clips.length > 0 && { clips }),
          ...(dto.clipSound && { hasClipSound: true }),
          loopSamples: dto.loopSamples,
          hasMusic: !!music,
          hasTitle: !!title,
        },
      });
    } catch (error) {
      await this.filmRepository.update(film.id, { status: FilmStatus.Failed });
      await this.removeFolder(folder);
      throw error;
    }
    return this.map(film);
  }

  @OnJob({ name: JobName.FilmGenerate, queue: QueueName.Editor })
  async handleFilmGenerate(job: JobOf<JobName.FilmGenerate>): Promise<JobStatus> {
    const film = await this.filmRepository.get(job.id);
    // A job that was interrupted runs again. By then the film may be there, or nobody may want it anymore.
    if (!film || film.status !== FilmStatus.Making) {
      return JobStatus.Skipped;
    }

    const folder = this.folderOf(film);
    try {
      const assetId = await this.make(film, job, folder);
      await this.filmRepository.update(film.id, { status: FilmStatus.Ready, assetId });
      return JobStatus.Success;
    } catch (error) {
      this.logger.error(`Unable to make film ${film.id}: ${error}`);
      await this.filmRepository.update(film.id, { status: FilmStatus.Failed });
      return JobStatus.Failed;
    } finally {
      await this.removeFolder(folder);
    }
  }

  private async make(film: Film, job: JobOf<JobName.FilmGenerate>, folder: string): Promise<string> {
    const user = await this.userRepository.get(film.ownerId, {});
    if (!user) {
      throw new Error('its owner is gone');
    }
    const { ffmpeg } = await this.getConfig({ withCache: true });

    await using opened = new AsyncDisposableStack();
    const open = async (path: string) => {
      const { localPath } = opened.use(await this.backendMedia.ensureLocalFile(path));
      return localPath;
    };
    const photos: FilmPhoto[] = [];
    for (const id of job.assetIds) {
      const clip = clipOf(job.clips ?? [], id);
      const video = await this.assetRepository.getForVideo(id);
      if (video) {
        try {
          photos.push(await this.openClip(await open(video.encodedVideoPath ?? video.originalPath), job, ffmpeg, clip));
          continue;
        } catch (error) {
          this.logger.warn(`Film ${film.id} shows a still picture of video ${id}: ${error}`);
        }
      }
      // A photo deleted since is left out.
      const file = await this.assetRepository.getForThumbnail(id, AssetFileType.Preview, true).catch(() => null);
      if (!file?.path) {
        continue;
      }
      const path = await open(file.path);
      const { width, height } = await this.mediaRepository.getImageMetadata(path);
      photos.push({ path, width, height, holds: clip?.holds });
    }
    if (photos.length < MIN_FILM_PHOTOS) {
      throw new Error(`only ${photos.length} of its photos have a preview`);
    }

    const uuid = randomUUID();
    const target = StorageCore.getNestedFolder(StorageFolder.Upload, film.ownerId, uuid);
    this.storageRepository.mkdirSync(target);
    const path = join(target, `${uuid}.mp4`);
    try {
      await this.render(
        filmArguments(
          {
            id: film.id,
            photos,
            hold: job.hold,
            size: FILM_SIZES[job.shape],
            music: job.hasMusic ? { path: join(folder, 'music'), loopSamples: job.loopSamples } : undefined,
            titlePath: job.hasTitle ? join(folder, 'title.png') : undefined,
          },
          path,
          { threads: ffmpeg.threads },
        ),
      );
      const [checksum, { size }] = await Promise.all([
        this.cryptoRepository.hashFile(path),
        this.storageRepository.stat(path),
      ]);
      const now = new Date();
      const { id, status } = await BaseService.create(AssetMediaService, this).uploadAsset(
        { user },
        { fileCreatedAt: now, fileModifiedAt: now },
        { uuid, checksum, originalPath: path, originalName: `${sanitize(film.title) || 'Film'}.mp4`, size },
      );
      if (status === AssetMediaStatus.DUPLICATE) {
        this.logger.debug(`Film ${film.id} is the same as asset ${id}`);
      }
      return id;
    } catch (error) {
      await this.storageRepository.unlink(path).catch(() => {});
      throw error;
    }
  }

  private async openClip(
    path: string,
    { hasClipSound }: JobOf<JobName.FilmGenerate>,
    config: SystemConfig['ffmpeg'],
    clip?: FilmClipDto,
  ): Promise<FilmPhoto> {
    const { format, videoStreams, audioStreams } = await this.mediaRepository.probe(path);
    const [stream] = videoStreams;
    if (!stream || !isVideoFormat(format.formatName)) {
      throw new Error(`cannot show the format ${format.formatName}`);
    }
    // Trimmed after the film was asked for, it may end before the part that was chosen.
    const start = clip && clip.start < format.duration ? clip.start : 0;
    const [width, height] = isVideoRotated(stream) ? [stream.height, stream.width] : [stream.width, stream.height];
    return {
      path,
      width,
      height,
      holds: clip?.holds,
      clip: {
        start,
        videoStream: stream.index,
        audioStream: hasClipSound ? audioStreams[0]?.index : undefined,
        toneMap: filmToneMap(config, stream),
      },
    };
  }

  private render(args: string[]): Promise<void> {
    return new Promise((resolve, reject) => {
      const process = this.processRepository.spawn('nice', ['-n', '10', 'ffmpeg', '-v', 'error', ...args], {
        stdio: ['ignore', 'ignore', 'pipe'],
        timeout: RENDER_TIMEOUT,
      });
      let message = '';
      process.stderr!.on('data', (chunk: Buffer) => (message = (message + chunk.toString()).slice(-2000)));
      process.on('error', reject);
      process.on('close', (code) =>
        code === 0 ? resolve() : reject(new Error(`ffmpeg stopped with ${code}: ${message.trim()}`)),
      );
    });
  }

  private async forgetOld(ownerId: string) {
    const old = await this.filmRepository.deleteBefore(ownerId, keptSince());
    for (const { id } of old) {
      // Empty by now, unless the server was stopped in the middle of one.
      await this.removeFolder(this.folderOf({ id, ownerId }));
    }
  }

  /** Below the media location: the job may run in another container than the request. */
  private folderOf({ id, ownerId }: { id: string; ownerId: string }) {
    return join(StorageCore.getNestedFolder(StorageFolder.Upload, ownerId, id), id);
  }

  private async removeFolder(folder: string) {
    await this.storageRepository.unlinkDir(folder, { recursive: true, force: true }).catch(() => {});
  }

  private map({ id, title, status, assetId, createdAt }: Film): FilmResponseDto {
    const isLost = status === FilmStatus.Making && createdAt.getTime() < Date.now() - LOST_AFTER_HOURS * 3_600_000;
    return {
      id,
      title,
      status: isLost ? FilmStatus.Failed : status,
      assetId,
      createdAt: createdAt.toISOString(),
    };
  }
}
