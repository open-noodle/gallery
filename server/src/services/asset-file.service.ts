import { BadRequestException, Injectable } from '@nestjs/common';
import { AssetFileResponseDto, AssetFileSearchDto, mapAssetFile } from 'src/dtos/asset-file.dto.js';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { AssetFileType, CacheControl, JobName, Permission } from 'src/enum.js';
import { Resource } from 'src/resource-paths.js';
import { BaseService } from 'src/services/base.service.js';
import { getFileNameWithoutExtension, getFilenameExtension } from 'src/utils/file.js';
import { mimeTypes } from 'src/utils/mime-types.js';
import { findOrFail } from 'src/utils/misc.js';

@Injectable()
export class AssetFileService extends BaseService {
  async search(auth: AuthDto, dto: AssetFileSearchDto): Promise<AssetFileResponseDto[]> {
    await this.requireAccess({ auth, permission: Permission.AssetRead, ids: [dto.assetId] });

    // Gallery: AssetRead also admits shared-space members (as well as upstream's album participants and
    // partners), while every per-file endpoint below is owner-only. Returning `path` unconditionally
    // would hand every viewer of a shared asset the owner's storage paths / S3 keys for files they
    // cannot fetch, so the path is projected out for non-owners.
    const owned = await this.accessRepository.asset.checkOwnerAccess(
      auth.user.id,
      new Set([dto.assetId]),
      auth.session?.hasElevatedPermission,
    );
    const includePath = owned.has(dto.assetId);

    const files = await this.assetFileRepository.search(dto);
    return files.map((file) => mapAssetFile(file, { includePath }));
  }

  async get(auth: AuthDto, id: string): Promise<AssetFileResponseDto> {
    await this.requireAccess({ auth, permission: Permission.AssetFileRead, ids: [id] });
    const file = await findOrFail(() => this.assetFileRepository.get(id), 'Asset file');
    return mapAssetFile(file);
  }

  async download(auth: AuthDto, id: string) {
    await this.requireAccess({ auth, permission: Permission.AssetFileDownload, ids: [id] });
    const file = await findOrFail(() => this.assetFileRepository.get(id), 'Asset file');

    // Gallery: route through the storage backend, as every other file-serving surface does.
    // `sendFile` only accepts ABSOLUTE paths (utils/file.ts throws 400 when resolve(p) !== p), and
    // the fork stores S3 objects as RELATIVE keys — so building the file response directly
    // from asset_file.path 400s for every file on an S3 install. Disk installs are unaffected and
    // CI has no S3 backend, which is why upstream's shape looked fine here.
    return this.backendMedia.serveFromBackend(
      file.path,
      mimeTypes.lookup(file.path),
      CacheControl.PrivateWithCache,
      getFileNameWithoutExtension(file.path) + getFilenameExtension(file.path),
    );
  }

  async delete(auth: AuthDto, id: string) {
    await this.requireAccess({ auth, permission: Permission.AssetFileDelete, ids: [id] });

    const file = await findOrFail(() => this.assetFileRepository.get(id), 'Asset file');
    // TODO consider implications of allowing sidecar files to be deleted
    if (file.type === AssetFileType.Sidecar) {
      throw new BadRequestException('Sidecar files cannot be deleted');
    }

    await this.assetFileRepository.delete(id);
    this.resourceRepository.send({ userIds: [auth.user.id], deleted: [Resource.assetFile({ id })] });
    await this.jobRepository.queue({ name: JobName.FileDelete, data: { files: [file.path] } });
  }
}
