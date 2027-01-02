import { Injectable } from '@nestjs/common';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { FolderAssetIdResponseDto, FolderAssetIdsDto } from 'src/gallery/dtos/view.dto.js';
import { BaseService } from 'src/services/base.service.js';

@Injectable()
export class GalleryViewService extends BaseService {
  /** The photos the folder view shows this user in a folder and every folder below it. */
  async getFolderAssetIds(auth: AuthDto, { path }: FolderAssetIdsDto): Promise<FolderAssetIdResponseDto[]> {
    const { hiddenScope, visibleSpaceIds } = await this.resolveViewerScope(auth, 'folders');
    return this.viewRepository.getAssetIdsUnderPath(auth.user.id, path, hiddenScope, visibleSpaceIds);
  }
}
