// Private mode: `notPrivateFor` (src/gallery/utils/asset-private.ts) as a `where` callback that fits any query builder,
// including those whose scope Kysely widens with an aliased table (`asset as stacked`) or a CTE, which its
// `ExpressionBuilder<DB, keyof DB>` parameter does not accept. The refs are strings, so the SQL is the same.
import { Expression, ExpressionBuilder, SqlBool } from 'kysely';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { notPrivateFor, privateViewer, type PrivateViewer } from 'src/gallery/utils/asset-private.js';
import type { PrivateViewerOption } from 'src/gallery/utils/person-private.js';
import { DB } from 'src/schema/index.js';

// Re-exported so an upstream file takes the hook in one import line (CLAUDE.md rule 5).
export type { PrivateViewer } from 'src/gallery/utils/asset-private.js';
export type { PrivateViewerOption } from 'src/gallery/utils/person-private.js';
export { privateViewer } from 'src/gallery/utils/asset-private.js';

/** True when `viewer` may see the photo at `assetIdRef`; no viewer means no private photo at all. */
export const notPrivateWhere =
  (viewer: PrivateViewer | undefined, assetIdRef = 'asset.id', ownerIdRef = 'asset.ownerId') =>
  (eb: ExpressionBuilder<any, any>): Expression<SqlBool> =>
    notPrivateFor(eb as ExpressionBuilder<DB, keyof DB>, viewer, assetIdRef, ownerIdRef);

/**
The viewer as trailing arguments: `[viewer]`, or none when the request has no viewer, so a repository call without
one keeps its old argument list (`...privateViewerArgs(auth)`).
*/
export const privateViewerArgs = (auth: AuthDto): [] | [PrivateViewer] => viewerArgs(privateViewer(auth));

/** `privateViewerArgs` for a viewer already resolved (`resolveViewerScope`). */
export const viewerArgs = (viewer: PrivateViewer | undefined): [] | [PrivateViewer] => (viewer ? [viewer] : []);

/** `privateViewerArgs` for a method that takes the viewer in an options object: `[{ privateViewer }]`, or none. */
export const privateViewerOptionArgs = (auth: AuthDto): [] | [PrivateViewerOption] => {
  const viewer = privateViewer(auth);
  return viewer ? [{ privateViewer: viewer }] : [];
};
