import { Injectable } from '@nestjs/common';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import type { TagOverviewResponseDto } from 'src/gallery/dtos/tag.dto.js';
import { galleryTimeBucketOptions } from 'src/gallery/utils/timeline-scope.js';
import { BaseService } from 'src/services/base.service.js';

@Injectable()
export class TagOverviewService extends BaseService {
  /**
  The tag explorer's tags (`GET /tags`) with the counts of their pages: the scope is the one the web's tag page asks
  `/timeline/buckets` for, the caller's own photos, archived ones too, and what the spaces on their timeline share.
  */
  async getOverview(auth: AuthDto): Promise<TagOverviewResponseDto[]> {
    const userId = auth.user.id;
    const scope = { userId, withSharedSpaces: true };
    const options = await galleryTimeBucketOptions(this, this.sharedSpaceRepository, auth, scope);
    const [tags, stats] = await Promise.all([
      this.tagRepository.getAll(userId),
      this.galleryAssetRepository.getTagStatistics({ ...options, withSharedSpaces: true, userIds: [userId] }),
    ]);

    const byValue = new Map<string, TagOverviewResponseDto>();
    for (const { value, tagIds, assetCount, coverAssetId } of stats) {
      byValue.set(value, { value, tagIds, assetCount, coverAssetId });
    }
    // Own tags first, so that they lead the ids; also those without a photo, which the statistics leave out.
    for (const { id, value, userId: ownerId } of tags.toSorted(
      (a, b) => Number(a.userId === userId) - Number(b.userId === userId),
    )) {
      const entry = byValue.get(value) ?? { value, tagIds: [], assetCount: 0 };
      const others = entry.tagIds.filter((tagId) => tagId !== id);
      entry.tagIds = ownerId === userId ? [id, ...others] : [...others, id];
      byValue.set(value, entry);
    }
    return byValue
      .values()
      .toArray()
      .toSorted((a, b) => a.value.localeCompare(b.value));
  }
}
