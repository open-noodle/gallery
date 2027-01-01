import { BadRequestException } from '@nestjs/common';
import { sql, type SqlBool } from 'kysely';
import type { AssetResponseDto } from 'src/dtos/asset-response.dto.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import type { AiStarRepository } from 'src/gallery/repositories/ai-star.repository.js';

/** Whether the asset in scope (`asset`) has an AI star. */
export const isAiStarredCondition = () =>
  sql<SqlBool>`exists (select from "asset_ai_star" where "asset_ai_star"."assetId" = "asset"."id")`;

/** The sync column: the phone apps show the star from their own copy of the asset. Coerced in mapSyncAssetV2. */
export const syncAiStar = () => isAiStarredCondition().as('isAiStarred');

/** The time bucket column. A shared link's visitor is not told what a model picked. */
export const aiStarColumn = (auth: AuthDto) =>
  (auth.sharedLink ? sql<SqlBool>`false` : isAiStarredCondition()).as('isAiStarred');

export const rejectSharedLinkAiStars = (auth: AuthDto, request: { isAiStarred?: boolean }) => {
  if (auth.sharedLink && request.isAiStarred !== undefined) {
    throw new BadRequestException('Shared link sessions cannot filter by AI star');
  }
};

/** Fills `isAiStarred` on mapped assets. */
export const withAiStars = async <T extends Pick<AssetResponseDto, 'id' | 'isAiStarred'>>(
  repository: Pick<AiStarRepository, 'getStarred'>,
  assets: T[],
): Promise<T[]> => {
  if (assets.length === 0) {
    return assets;
  }
  const starred = await repository.getStarred(assets.map(({ id }) => id));
  return assets.map((asset) => ({ ...asset, isAiStarred: starred.has(asset.id) }));
};
