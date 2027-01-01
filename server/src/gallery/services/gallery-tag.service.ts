import { Injectable } from '@nestjs/common';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { Permission } from 'src/enum.js';
import { TagAlbumsResponseDto, TagBulkAlbumsDto, TagBulkAlbumsResponseDto } from 'src/gallery/dtos/tag.dto.js';
import { Resource } from 'src/resource-paths.js';
import { BaseService } from 'src/services/base.service.js';

/** Tags on albums (specs/2026-12-30-album-tags-design.md), beside TagService's on photos. */
@Injectable()
export class GalleryTagService extends BaseService {
  getAlbums(auth: AuthDto): Promise<TagAlbumsResponseDto[]> {
    return this.albumTagRepository.getAll(auth.user.id);
  }

  async tagAlbums(auth: AuthDto, dto: TagBulkAlbumsDto): Promise<TagBulkAlbumsResponseDto> {
    const [tagIds, albumIds] = await Promise.all([
      this.checkAccess({ auth, permission: Permission.TagAsset, ids: dto.tagIds }),
      this.checkAccess({ auth, permission: Permission.AlbumRead, ids: dto.albumIds }),
    ]);

    const results = await this.albumTagRepository.upsert(
      [...tagIds].flatMap((tagId) => [...albumIds].map((albumId) => ({ tagId, albumId }))),
    );
    return this.changed(auth, results);
  }

  /** The caller's own tags come off any album, also one they can no longer open. */
  async untagAlbums(auth: AuthDto, dto: TagBulkAlbumsDto): Promise<TagBulkAlbumsResponseDto> {
    const tagIds = await this.checkAccess({ auth, permission: Permission.TagAsset, ids: dto.tagIds });
    const results = await this.albumTagRepository.delete([...tagIds], dto.albumIds);
    return this.changed(auth, results);
  }

  private changed(auth: AuthDto, links: { albumId: string }[]): TagBulkAlbumsResponseDto {
    if (links.length > 0) {
      this.resourceRepository.send({ userIds: [auth.user.id], changed: [Resource.tags()] });
    }

    return { count: new Set(links.map(({ albumId }) => albumId)).size };
  }
}
