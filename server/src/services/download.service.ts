import { BadRequestException, Injectable } from '@nestjs/common';
import { Readable } from 'node:stream';
import sanitize from 'sanitize-filename';
import { isDiskPath } from 'src/backends/disk-storage.backend.js';
import { StorageCore } from 'src/cores/storage.core.js';
import { isEditedOnly, type AuthDto } from 'src/dtos/auth.dto.js';
import {
  DownloadArchiveDto,
  DownloadArchiveInfo,
  DownloadInfoDto,
  DownloadResponseDto,
} from 'src/dtos/download.dto.js';
import { Permission } from 'src/enum.js';
import { StorageBackend } from 'src/interfaces/storage-backend.interface.js';
import type { ImmichReadStream } from 'src/repositories/storage.repository.js';
import { BaseService } from 'src/services/base.service.js';
import { getAlbumSpaceIds } from 'src/utils/album-space-ids.js';
import { HumanReadableSize } from 'src/utils/bytes.js';
import { getContentDispositionHeader, getFileNameWithoutExtension, getFilenameExtension } from 'src/utils/file.js';
import { getPreferences } from 'src/utils/preferences.js';

class LazyS3Readable extends Readable {
  private source?: Readable;
  private started = false;

  constructor(
    private readonly backend: StorageBackend,
    private readonly key: string,
  ) {
    super();
  }

  override _read(): void {
    if (this.source) {
      // Node.js calls _read() again when consumer drains the buffer after backpressure.
      // Resume the source so data starts flowing again.
      if (this.source.isPaused()) {
        this.source.resume();
      }
      return;
    }
    if (this.started) {
      return; // fetch already in flight — another _read() will not re-trigger it
    }
    this.started = true;

    this.backend
      .get(this.key)
      .then(({ stream }) => {
        this.source = stream;
        stream.on('data', (chunk: Buffer) => {
          if (!this.push(chunk)) {
            stream.pause(); // apply backpressure to S3 source
          }
        });
        stream.on('end', () => this.push(null));
        // emit('error') is synchronous; destroy(err) defers the error event when called
        // from within another stream's event handler (Node.js re-entrancy guard), which
        // would cause consumers to miss the error if they don't await.
        stream.on('error', (err: Error) => {
          this.destroy();
          this.emit('error', err);
        });
      })
      .catch((error: Error) => this.destroy(error)); // prevent unhandled rejection
  }

  override _destroy(err: Error | null, callback: (err?: Error | null) => void): void {
    // Calling destroy() without an error arg emits 'close' on source, not 'error',
    // which avoids triggering archiver's error listener on the piped stream.
    this.source?.destroy();
    callback(err);
  }
}

@Injectable()
export class DownloadService extends BaseService {
  async getDownloadInfo(auth: AuthDto, dto: DownloadInfoDto): Promise<DownloadResponseDto> {
    let assets;

    if (dto.assetIds) {
      const assetIds = dto.assetIds;
      await this.requireAccess({ auth, permission: Permission.AssetDownload, ids: assetIds });
      assets = this.downloadRepository.downloadAssetIds(assetIds);
    } else if (dto.albumId) {
      const albumId = dto.albumId;
      await this.requireAccess({ auth, permission: Permission.AlbumDownload, ids: [albumId] });
      // #1048: a space-linked album shows cross-owner contributions (#764) — in the grid, and
      // through a link created from the space (#1018). Scope the archive by the SAME space ids the
      // album browse resolves, or "download all" silently ships only the album owner's own photos.
      const albumSpaceIds = await getAlbumSpaceIds({ auth, albumId, repository: this.sharedSpaceRepository });
      assets = this.downloadRepository.downloadAlbumId(albumId, albumSpaceIds);
    } else if (dto.userId) {
      const userId = dto.userId;
      await this.requireAccess({ auth, permission: Permission.TimelineDownload, ids: [userId] });
      assets = this.downloadRepository.downloadUserId(userId);
    } else if (dto.spaceId) {
      const spaceId = dto.spaceId;
      await this.requireAccess({ auth, permission: Permission.SharedSpaceRead, ids: [spaceId] });
      assets = this.downloadRepository.downloadSpaceId(spaceId);
    } else {
      throw new BadRequestException('assetIds, albumId, userId, or spaceId is required');
    }

    const targetSize = dto.archiveSize || HumanReadableSize.GiB * 4;
    const metadata = await this.userRepository.getMetadata(auth.user.id);
    const preferences = getPreferences(metadata);
    const motionIds = new Set<string>();
    const archives: DownloadArchiveInfo[] = [];
    let archive: DownloadArchiveInfo = { size: 0, assetIds: [] };

    const addToArchive = ({ id, size }: { id: string; size: number | null }) => {
      archive.assetIds.push(id);
      archive.size += Number(size || 0);

      if (archive.size <= targetSize) {
        return;
      }

      archives.push(archive);
      archive = { size: 0, assetIds: [] };
    };

    for await (const asset of assets) {
      // motion part of live photos
      if (asset.livePhotoVideoId) {
        motionIds.add(asset.livePhotoVideoId);
      }

      addToArchive(asset);
    }

    if (motionIds.size > 0) {
      const motionAssets = this.downloadRepository.downloadMotionAssetIds([...motionIds]);
      for await (const motionAsset of motionAssets) {
        if (StorageCore.isAndroidMotionPath(motionAsset.originalPath) && !preferences.download.includeEmbeddedVideos) {
          continue;
        }

        addToArchive(motionAsset);
      }
    }

    if (archive.assetIds.length > 0) {
      archives.push(archive);
    }

    let totalSize = 0;
    for (const archive of archives) {
      totalSize += archive.size;
    }

    return { totalSize, archives };
  }

  async downloadArchive(auth: AuthDto, dto: DownloadArchiveDto): Promise<ImmichReadStream & { abort: () => void }> {
    await this.requireAccess({ auth, permission: Permission.AssetDownload, ids: dto.assetIds });

    const edited = isEditedOnly(auth, dto.edited);
    const zip = this.storageRepository.createZipStream();
    const assets = await this.assetRepository.getForOriginals(dto.assetIds, edited);
    const assetMap = new Map(assets.map((asset) => [asset.id, asset]));
    const paths: Record<string, number> = {};
    const lazies: LazyS3Readable[] = [];

    for (const assetId of dto.assetIds) {
      const asset = assetMap.get(assetId);
      if (!asset) {
        continue;
      }

      const { originalPath, editedPath, originalFileName } = asset;

      const name = getFileNameWithoutExtension(sanitize(originalFileName) || 'unnamed');
      const extension = getFilenameExtension(editedPath || originalPath);
      let filename = name + extension;

      const count = paths[filename] || 0;
      paths[filename] = count + 1;
      if (count !== 0) {
        filename = `${name}+${count}${extension}`;
      }

      let filePath = editedPath || originalPath;

      if (isDiskPath(filePath)) {
        // Disk asset — resolve symlinks and add by path
        try {
          filePath = await this.storageRepository.realpath(filePath);
        } catch {
          this.logger.warn('Unable to resolve realpath', { filePath });
        }
        zip.addFile(filePath, filename);
      } else {
        // S3 asset — open socket lazily when archiver starts consuming this entry.
        // All N sockets would open concurrently if we awaited backend.get() here;
        // archiver is sequential (concurrency 1) so only 1 socket is ever needed at once.
        const backend = await this.backendMedia.backendFor(filePath);
        const lazy = new LazyS3Readable(backend, filePath);
        lazies.push(lazy);
        zip.addFile(lazy, filename);
      }
    }

    void zip.finalize();

    const abort = (): void => {
      zip.stream.destroy();
      for (const lazy of lazies) {
        lazy.destroy();
      }
    };

    return {
      stream: zip.stream,
      disposition: dto.archiveName && getContentDispositionHeader('attachment', `${dto.archiveName}.zip`),
      abort,
    };
  }
}
