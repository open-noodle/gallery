import { Injectable } from '@nestjs/common';
import { AssetResponseDto, mapAsset } from 'src/dtos/asset-response.dto.js';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { viewerArgs } from 'src/gallery/utils/private-where.js';
import { BaseService } from 'src/services/base.service.js';

@Injectable()
export class ViewService extends BaseService {
  async getUniqueOriginalPaths(auth: AuthDto): Promise<string[]> {
    const { hiddenScope, visibleSpaceIds, privateViewer } = await this.resolveViewerScope(auth, 'folders');
    return this.viewRepository.getUniqueOriginalPaths(
      auth.user.id,
      hiddenScope,
      visibleSpaceIds,
      ...viewerArgs(privateViewer),
    );
  }

  async getAssetsByOriginalPath(auth: AuthDto, path: string): Promise<AssetResponseDto[]> {
    const { hiddenScope, visibleSpaceIds, privateViewer } = await this.resolveViewerScope(auth, 'folders');
    const assets = await this.viewRepository.getAssetsByOriginalPath(
      auth.user.id,
      path,
      hiddenScope,
      visibleSpaceIds,
      ...viewerArgs(privateViewer),
    );
    return assets.map((asset) => mapAsset(asset, { auth }));
  }
}
