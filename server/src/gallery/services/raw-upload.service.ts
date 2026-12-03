import { BadRequestException, Injectable } from '@nestjs/common';
import { createHash, randomUUID } from 'node:crypto';
import type { IncomingHttpHeaders } from 'node:http';
import { join } from 'node:path';
import type { Readable } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { AssetMediaStatus } from 'src/dtos/asset-media-response.dto.js';
import { UploadFieldName } from 'src/dtos/asset-media.dto.js';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { ImmichHeader, JobName } from 'src/enum.js';
import { AssetRawUploadDto } from 'src/gallery/dtos/raw-upload.dto.js';
import { getUploadError, watchUploadHead } from 'src/gallery/utils/upload-guard.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { AssetMediaService } from 'src/services/asset-media.service.js';
import type { UploadFile, UploadRequest } from 'src/types.js';
import { requireUploadAccess } from 'src/utils/access.js';
import { fromChecksum, fromMaybeArray } from 'src/utils/request.js';

/** The request as far as this needs it: its headers and the body still to be read. */
export type RawUploadRequest = Readable & { headers: IncomingHttpHeaders };

export type RawUploadResult = { id: string; status: AssetMediaStatus; checksum?: string };

// Body types the API's own parsers read before a route sees the request: such a body is gone.
const PARSED_TYPES = new Set(['application/json', 'application/x-www-form-urlencoded', 'multipart/form-data']);

/**
POST /assets/raw: upstream's upload with the bare file as the body instead of a form (specs/2026-12-01-native-ios-app-design.md
4.5, slice 9c). Every decision is upstream's: the duplicate answer for a known `x-immich-checksum` (AssetUploadInterceptor),
the file type, folder and name (AssetMediaService), the Exiv2 and checksum guards (FileUploadInterceptor through
upload-guard), quota and asset creation (AssetMediaService.uploadAsset). This only reads the body and hands it on.
Without the checksum header the server's own digest decides about duplicates, as with a form.
*/
@Injectable()
export class GalleryRawUploadService {
  constructor(
    private assetMedia: AssetMediaService,
    private storageRepository: StorageRepository,
    private jobRepository: JobRepository,
    private logger: LoggingRepository,
  ) {
    this.logger.setContext(GalleryRawUploadService.name);
  }

  async upload(auth: AuthDto, dto: AssetRawUploadDto, request: RawUploadRequest): Promise<RawUploadResult> {
    const checksum = fromMaybeArray(request.headers[ImmichHeader.Checksum]);
    const known = await this.assetMedia.getUploadAssetIdByChecksum(auth, checksum);
    if (known) {
      return { ...known, checksum: checksum && fromChecksum(checksum).toString('hex') };
    }

    const type = (fromMaybeArray(request.headers['content-type']) ?? '').split(';', 1)[0].trim().toLowerCase();
    if (PARSED_TYPES.has(type) || request.readableEnded) {
      throw new BadRequestException('The body must be the file itself');
    }

    // Before a byte is stored, where the size is declared; uploadAsset checks the size it was given again.
    const declared = Number(fromMaybeArray(request.headers['content-length']));
    const user = requireUploadAccess(auth).user;
    if (
      Number.isFinite(declared) &&
      user.quotaSizeInBytes !== null &&
      user.quotaSizeInBytes < user.quotaUsageInBytes + declared
    ) {
      throw new BadRequestException('Quota has been exceeded!');
    }

    const uploadRequest: UploadRequest = {
      auth,
      fieldName: UploadFieldName.ASSET_DATA,
      body: { ...dto },
      file: { uuid: randomUUID(), checksum: Buffer.alloc(0), originalPath: '', originalName: dto.filename, size: 0 },
    };
    this.assetMedia.canUploadFile(uploadRequest);
    const path = join(this.assetMedia.getUploadFolder(uploadRequest), this.assetMedia.getUploadFilename(uploadRequest));

    const file = await this.receive(request, path, dto.filename, uploadRequest.file.uuid);
    const answer = await this.assetMedia.uploadAsset(auth, dto, file);
    return { ...answer, checksum: file.checksum.toString('hex') };
  }

  private async receive(
    request: RawUploadRequest,
    path: string,
    originalName: string,
    uuid: string,
  ): Promise<UploadFile> {
    const hash = createHash('sha1');
    const head = watchUploadHead(request);
    let size = 0;
    request.on('data', (chunk: Buffer) => {
      hash.update(chunk);
      size += chunk.length;
    });
    try {
      await pipeline(request, this.storageRepository.createWriteStream(path));
    } catch (error) {
      // The sender went away or the disk refused: nothing of it stays.
      await this.forget(path);
      throw error;
    }
    if (size === 0) {
      await this.forget(path);
      throw new BadRequestException('File is empty');
    }
    const checksum = hash.digest();
    const uploadError = getUploadError(head(), checksum, request.headers);
    if (uploadError) {
      await this.forget(path);
      throw new BadRequestException(uploadError);
    }
    return { uuid, checksum, originalPath: path, originalName, size };
  }

  private async forget(path: string) {
    await this.jobRepository.queue({ name: JobName.FileDelete, data: { files: [path] } }).catch((error) => {
      this.logger.error(`Could not queue the removal of ${path}: ${error}`);
    });
  }
}
