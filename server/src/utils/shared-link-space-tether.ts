// Fork-owned predicates for the #1018 shared-link space tether.
//
// A share link created from inside a shared space records that space in `shared_link_space`. That
// row is what lets the link serve photos its creator does not own — and it is deliberately NOT a
// grant. Nothing is frozen at creation time: every read re-derives the non-owned half from live
// space state, exactly as `album_space_asset` contributions are re-derived everywhere else in the
// fork ("visibility is re-derived from live space membership + the live album↔space link on every
// read", see `album-space-asset.table.ts`).
//
// Two conditions must hold for a non-owned asset to be served:
//
//   1. the link creator still holds the role that authorised publishing (Owner/Editor), and
//   2. the asset is still visible in that space through one of its paths (direct add, linked
//      library, linked album, or a cross-owner contribution).
//
// Deleting the space deletes the `shared_link_space` row (`ON DELETE CASCADE`), which makes both false
// and degrades the link to the creator's own assets rather than breaking it. Encoding this once here means the access
// gate and the link payload can never drift apart and start disagreeing about what a link shows.
//
// Every caller must LEFT JOIN `shared_link_space` on `shared_link.id`; a missing join fails the query.
import { Expression, ExpressionBuilder, SqlBool } from 'kysely';
import { AlbumUserRole, SharedSpaceRole } from 'src/enum.js';
import { notPrivateFor } from 'src/gallery/utils/asset-private.js';
import { DB } from 'src/schema/index.js';
import { spaceAssetPathBranches, spaceVisibilityGate } from 'src/utils/shared-space-album-scope.js';

/**
The space roles that may publish a link covering other members' photos. Single source of truth for
the create gate and every read gate, so they cannot drift apart.
*/
export const sharedLinkPublisherRoles = [SharedSpaceRole.Owner, SharedSpaceRole.Editor];

/**
Condition 1 — the link's creator still holds a write role in the space it was created from.

Deliberately the ROLE, not bare membership: Owner/Editor is what authorised publishing another
member's photo in the first place (`shared-link.service.requireSpaceEditor`), so a creator demoted
to Viewer must stop publishing, exactly as one removed from the space does. Checking only
membership would leave a demoted editor holding a public link over photos they may no longer act
on — and with no space-level view of published links, nobody could find it to revoke it.
*/
export const sharedLinkCreatorCanPublish = (eb: ExpressionBuilder<DB, keyof DB>): Expression<SqlBool> =>
  eb.exists(
    eb
      .selectFrom('shared_space_member')
      .select(eb.lit(1).as('exists'))
      .whereRef('shared_space_member.spaceId', '=', 'shared_link_space.spaceId')
      .whereRef('shared_space_member.userId', '=', 'shared_link.userId')
      .where('shared_space_member.role', 'in', sharedLinkPublisherRoles),
  );

/**
Conditions 1 + 2 for the outer `asset` row: the full tether. Correlates on `asset.id` /
`asset.libraryId`, so the caller must have `asset` in scope.
*/
export const sharedLinkSpaceTether = (eb: ExpressionBuilder<DB, keyof DB>): Expression<SqlBool> =>
  eb.and([
    eb('shared_link_space.spaceId', 'is not', null),
    sharedLinkCreatorCanPublish(eb),
    spaceVisibilityGate(eb, 'asset.visibility'),
    eb.or(
      spaceAssetPathBranches(eb, {
        correlateAssetId: 'asset.id',
        correlateLibraryId: 'asset.libraryId',
        scope: { spaceIdRef: 'shared_link_space.spaceId' },
        albumTimelineGate: 'none',
      }),
    ),
  ]);

/**
An asset is servable through a link when the creator owns it (always theirs to share) or the
tether currently holds. Correlates on the outer `asset` row.
*/
export const sharedLinkAssetIsServable = (eb: ExpressionBuilder<DB, keyof DB>): Expression<SqlBool> =>
  eb.and([
    eb.or([eb(eb.ref('asset.ownerId'), '=', eb.ref('shared_link.userId')), sharedLinkSpaceTether(eb)]),
    sharedLinkAssetNotPrivate(eb),
  ]);

/**
Private mode: a link visitor is never the owner, so a link serves no private photo, whoever made it and whatever
arm (individual, album, Space, contribution) reaches it. Correlates on the outer `asset` row. The album arm of
`AssetAccess.checkSharedLinkAccess` needs it on its own: an album keeps its private photos (a Locked photo leaves
its albums, a private one does not).
*/
export const sharedLinkAssetNotPrivate = (eb: ExpressionBuilder<DB, keyof DB>): Expression<SqlBool> =>
  notPrivateFor(eb, undefined);

/**
An ALBUM link made from a space authenticates only while it could still be made.

A space Owner/Editor may publish an album linked into the space without `AlbumShare` on it, so for that creator the
space is the whole grant: the link serves only while the creator still holds a publisher role there and the album is
still linked to it. A creator who holds `AlbumShare` (album owner or album Editor, as in utils/access.ts) could have
published the album without the space and keeps upstream's behaviour. Individual links and links made outside a space
are untouched; their non-owned assets are tethered per asset by `sharedLinkAssetIsServable`.

Applied at link authentication, so reads, downloads, the link payload and uploads through the link all stop together.
Needs `shared_link` and a LEFT JOIN of `shared_link_space` in scope.
*/
export const sharedLinkAlbumIsServable = (eb: ExpressionBuilder<DB, keyof DB>): Expression<SqlBool> =>
  eb.or([
    eb('shared_link.albumId', 'is', null),
    eb('shared_link_space.spaceId', 'is', null),
    eb.exists(
      eb
        .selectFrom('album_user')
        .select(eb.lit(1).as('exists'))
        .whereRef('album_user.albumId', '=', 'shared_link.albumId')
        .whereRef('album_user.userId', '=', 'shared_link.userId')
        .where('album_user.role', 'in', [AlbumUserRole.Owner, AlbumUserRole.Editor]),
    ),
    eb.and([
      sharedLinkCreatorCanPublish(eb),
      eb.exists(
        eb
          .selectFrom('shared_space_album')
          .select(eb.lit(1).as('exists'))
          .whereRef('shared_space_album.albumId', '=', 'shared_link.albumId')
          .whereRef('shared_space_album.spaceId', '=', 'shared_link_space.spaceId'),
      ),
    ]),
  ]);

/**
Kysely types every table inside a LEFT JOIN's `ON` context as `Nullable<...>`, which makes that
builder structurally incompatible with the helpers above even though they only reach base tables
through correlated EXISTS subqueries, where the outer nullability cannot matter. One named alias
documents the widening instead of scattering casts across the call sites.
*/
export const asBaseEb = (eb: unknown) => eb as ExpressionBuilder<DB, keyof DB>;
