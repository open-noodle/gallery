import { Controller, Get, Query } from '@nestjs/common';
import { ApiOkResponse, ApiTags } from '@nestjs/swagger';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { ApiTag, Permission } from 'src/enum.js';
import { FolderAssetIdResponseDto, FolderAssetIdsDto } from 'src/gallery/dtos/view.dto.js';
import { GalleryViewService } from 'src/gallery/services/gallery-view.service.js';
import { Auth, Authenticated } from 'src/middleware/auth.guard.js';

@ApiTags(ApiTag.Views)
@Controller('view')
export class GalleryViewController {
  constructor(private service: GalleryViewService) {}

  @Get('folder/asset-ids')
  @Authenticated({ permission: Permission.FolderRead })
  @ApiOkResponse({ type: [FolderAssetIdResponseDto] })
  @Endpoint({
    summary: 'Retrieve the asset ids of a folder and its subfolders',
    description:
      'Retrieve the id and owner of every asset the folder view shows the caller in a folder and all folders below it.',
    history: new HistoryBuilder().added('v2'),
  })
  getFolderAssetIds(@Auth() auth: AuthDto, @Query() dto: FolderAssetIdsDto): Promise<FolderAssetIdResponseDto[]> {
    return this.service.getFolderAssetIds(auth, dto);
  }
}
