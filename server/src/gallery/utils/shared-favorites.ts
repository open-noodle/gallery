import { BadRequestException } from '@nestjs/common';
import { Expression, ExpressionBuilder, SqlBool, sql } from 'kysely';
import { DB } from 'src/schema/index.js';
import { asUuid } from 'src/utils/database.js';
import { favoriteExistsFor } from 'src/utils/favorite.js';
import { spaceAssetPathBranches, spaceVisibilityGate } from 'src/utils/shared-space-album-scope.js';

// Shared favorites (specs/2026-12-05-shared-favorites-design.md). Read only: a member who switched
// `shared_space_member.shareFavorites` on lets the other members of THAT Space see their hearts on THAT Space's
// photos. Nothing here writes a favorite, so #763's "no cross-user write" stays whole.

export interface SharedFavoriteScope {
  /** Only hearts shared in this Space (the Space tab). Unset: any Space the viewer belongs to (Photos, search). */
  spaceId?: string;
}

/** The `shared_space_member` rows of the other members who share their favorites in a Space the viewer belongs to. */
const sharingMembers = (eb: ExpressionBuilder<DB, keyof DB>, viewerId: string, { spaceId }: SharedFavoriteScope) =>
  eb
    .selectFrom('shared_space_member')
    .innerJoin('shared_space_member as viewer_member', (join) =>
      join
        .onRef('viewer_member.spaceId', '=', 'shared_space_member.spaceId')
        .on('viewer_member.userId', '=', asUuid(viewerId)),
    )
    .where('shared_space_member.shareFavorites', '=', true)
    .where('shared_space_member.userId', '!=', asUuid(viewerId))
    .$if(!!spaceId, (qb) => qb.where('shared_space_member.spaceId', '=', asUuid(spaceId!)));

/** Whether anyone shares their favorites with the viewer. No asset involved: a cheap guard before an asset scan. */
export const sharesFavoritesWith = (
  eb: ExpressionBuilder<DB, keyof DB>,
  viewerId: string,
  scope: SharedFavoriteScope = {},
) => eb.exists(sharingMembers(eb, viewerId, scope).select(eb.lit(1).as('exists')));

/**
True iff a member who shares their favorites with the viewer (see {@link sharingMembers}) favorited the asset, and the
asset belongs to that member's Space (direct, linked library or linked album, contributions included). Correlated on
`asset.id` / `asset.libraryId`, so the outer query must have `asset` in scope.

It only narrows: the outer query keeps its own scope and visibility gates, so a shared heart never makes an asset
visible that the viewer could not already see.
*/
export const sharedFavoriteExistsFor = (
  eb: ExpressionBuilder<DB, keyof DB>,
  viewerId: string,
  scope: SharedFavoriteScope = {},
): Expression<SqlBool> =>
  eb.exists(
    sharingMembers(eb, viewerId, scope)
      .innerJoin('asset_favorite as shared_favorite', 'shared_favorite.userId', 'shared_space_member.userId')
      .select(eb.lit(1).as('exists'))
      .whereRef('shared_favorite.assetId', '=', sql.ref('asset.id'))
      // A member's hearts on their other photos stay theirs. No album timeline gate: the outer surface already
      // decides which of the Space's albums it shows. The visibility gate repeats the outer one (defense in depth).
      .where((eb) =>
        eb.and([
          spaceVisibilityGate(eb),
          eb.or(
            spaceAssetPathBranches(eb, {
              correlateAssetId: 'asset.id',
              correlateLibraryId: 'asset.libraryId',
              scope: { spaceIdRef: 'shared_space_member.spaceId' },
              albumTimelineGate: 'none',
            }),
          ),
        ]),
      ),
  );

/**
The Favorites filter, for every surface that offers it (timeline, search, suggestions, facets). `isFavorite: false`:
not one of the viewer's favorites. `true`: one of them (#763), plus, with `withSharedFavorites`, the hearts shared
with the viewer through a Space (that Space only with `spaceId`).
*/
export const favoriteFilterFor = (
  eb: ExpressionBuilder<DB, keyof DB>,
  viewerId: string,
  options: { isFavorite?: boolean; withSharedFavorites?: boolean } & SharedFavoriteScope,
): Expression<SqlBool> => {
  const own = favoriteExistsFor(eb, viewerId);
  if (!options.isFavorite) {
    return eb.not(own);
  }
  return options.withSharedFavorites ? eb.or([own, sharedFavoriteExistsFor(eb, viewerId, options)]) : own;
};

/** Shared favorites widen the Favorites filter only: on any other request they would mean nothing. */
export const requireFavoriteFilterForSharedFavorites = (dto: {
  isFavorite?: boolean;
  withSharedFavorites?: boolean;
}) => {
  if (dto.withSharedFavorites && dto.isFavorite !== true) {
    throw new BadRequestException('withSharedFavorites requires isFavorite=true');
  }
};
