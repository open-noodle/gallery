import { Expression, ExpressionBuilder, SqlBool, sql } from 'kysely';
import { DB } from 'src/schema/index.js';
import { inSharedAlbum } from 'src/utils/database.js';
import { spaceAlbumAssetExists, viewerAlbumAssetIds } from 'src/utils/shared-space-album-scope.js';

/**
#1162: whether the outer `asset` row sits in an album the viewer can see. That is an album the viewer owns or that is
shared with them (`album_user`, any role), or an album linked to a space the viewer is a member of, where both the
album's own photos and the contributions made through that space count (`spaceAlbumAssetExists`). Soft-deleted albums
count for no one.

"Has no album" and "In an album" are this predicate and its negation, so an asset is in exactly one of the two sets
for a given viewer. Upstream asks whether the asset is in any album at all, which also counts albums the viewer cannot
see: a member's own photo added to another member's space-linked album stayed out of "Has no album" after the album
left the space, though it was then in no album the member could open.

Without a viewer it is upstream's predicate, unchanged.

`wholeScope`: the query tests most of its scope, so collect the albums' assets once instead of looking each asset up.
The unnest is on purpose, see `spaceAssetIdIn`.
*/
export function inViewerAlbum(
  eb: ExpressionBuilder<DB, 'asset'>,
  viewerId?: string,
  wholeScope?: boolean,
): Expression<SqlBool> {
  if (!viewerId) {
    return eb.exists(eb.selectFrom('album_asset').whereRef('album_asset.assetId', '=', 'asset.id'));
  }
  if (wholeScope) {
    const ids = viewerAlbumAssetIds(eb as ExpressionBuilder<DB, keyof DB>, viewerId);
    // IS TRUE keeps this a lookup in a hash of the ids. As a join next to a space's own ids, both misjudged as a handful,
    // a cached plan compared every pair of the two.
    return sql<SqlBool>`(${sql.ref('asset.id')} in (select unnest(array(${ids})))) is true`;
  }
  return eb.or([
    inSharedAlbum(viewerId, 'asset.id'),
    spaceAlbumAssetExists(eb as ExpressionBuilder<DB, keyof DB>, {
      correlateAssetId: 'asset.id',
      scope: { memberUserId: viewerId },
      albumTimelineGate: 'none',
    }),
  ]);
}
