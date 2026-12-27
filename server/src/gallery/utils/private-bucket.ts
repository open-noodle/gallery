import { ExpressionBuilder, sql } from 'kysely';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { isPrivate, privateViewer } from 'src/gallery/utils/asset-private.js';
import { DB } from 'src/schema/index.js';

// Private mode's badge in the time buckets (`TimeBucketAssetResponseDto.isPrivate`, specs/2026-12-27-private-mode-design.md,
// "Time buckets"): one boolean per asset, like `isFavorite`. Only a viewer on a session gets the column; it can be true
// only in the unlocked owner's buckets, since nobody else is served a private row. Two spreads in
// AssetRepository.getTimeBucket: the per-asset select and the aggregate.

type AnyEb = ExpressionBuilder<DB, keyof DB>;

export const privateBucketColumn = <D, T extends keyof D>(eb: ExpressionBuilder<D, T>, auth: AuthDto) =>
  privateViewer(auth) ? [isPrivate(eb as unknown as AnyEb, 'asset.id').as('isPrivate')] : [];

export const privateBucketAggregate = <D, T extends keyof D>(eb: ExpressionBuilder<D, T>, auth: AuthDto) =>
  privateViewer(auth) ? [sql<boolean[]>`coalesce(array_agg("isPrivate"), '{}')`.as('isPrivate')] : [];
