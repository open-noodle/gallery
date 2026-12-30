import { Body, Controller, Delete, Get, Put } from '@nestjs/common';
import { ApiTags } from '@nestjs/swagger';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { ApiTag, Permission } from 'src/enum.js';
import { TagAlbumsResponseDto, TagBulkAlbumsDto, TagBulkAlbumsResponseDto } from 'src/gallery/dtos/tag.dto.js';
import { GalleryTagService } from 'src/gallery/services/gallery-tag.service.js';
import { Auth, Authenticated } from 'src/middleware/auth.guard.js';

// Mounted before TagController (see src/gallery/index.ts), so `/tags/albums` wins over its `/tags/:id`.
@ApiTags(ApiTag.Tags)
@Controller('tags')
export class GalleryTagController {
  constructor(private service: GalleryTagService) {}

  @Get('albums')
  @Authenticated({ permission: Permission.TagRead })
  @Endpoint({
    summary: 'Retrieve tagged albums',
    description: 'Retrieve the albums each of your tags is on. Tags that are on no album are left out.',
    history: HistoryBuilder.v4().stable('v4.0.0'),
  })
  getTagAlbums(@Auth() auth: AuthDto): Promise<TagAlbumsResponseDto[]> {
    return this.service.getAlbums(auth);
  }

  @Put('albums')
  @Authenticated({ permission: Permission.TagAsset })
  @Endpoint({
    summary: 'Tag albums',
    description:
      'Add multiple tags to multiple albums in a single request. The photos in the albums are not tagged, and nobody else the albums are shared with sees the tags.',
    history: HistoryBuilder.v4().stable('v4.0.0'),
  })
  bulkTagAlbums(@Auth() auth: AuthDto, @Body() dto: TagBulkAlbumsDto): Promise<TagBulkAlbumsResponseDto> {
    return this.service.tagAlbums(auth, dto);
  }

  @Delete('albums')
  @Authenticated({ permission: Permission.TagAsset })
  @Endpoint({
    summary: 'Untag albums',
    description: 'Remove multiple tags from multiple albums in a single request.',
    history: HistoryBuilder.v4().stable('v4.0.0'),
  })
  bulkUntagAlbums(@Auth() auth: AuthDto, @Body() dto: TagBulkAlbumsDto): Promise<TagBulkAlbumsResponseDto> {
    return this.service.untagAlbums(auth, dto);
  }
}
