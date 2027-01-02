// Private mode (specs/2026-12-27-private-mode-design.md, "The check"). The one place that decides whether a photo is
// private for a viewer: src/gallery/utils/asset-private-gate.spec.ts lists the few other files that may name
// `asset_private` (the writes, the sync watermarks, the triggers) and fails on any more. A photo marked private is
// left out of everything served to anyone but its owner, and out of what the owner is served unless their session is
// unlocked.
//
// String references (`sql.ref`), as in src/utils/favorite.ts, so the helpers work on an aliased asset table and on
// CTE columns the static `DB` type does not know (getTimeBucket's `.with('asset', ...)` chain).
//
// The shape matters for speed: one NOT EXISTS with the viewer inside it lets Postgres plan an anti-join. The
// equivalent `NOT EXISTS (...) OR (owner AND unlocked)` returns the same rows but is planned as a subquery run per
// row, four times the baseline on the timeline's month list (the cost guard,
// test/medium/specs/gallery/private-mode-query-cost.medium.spec.ts, pins this form).
import { AliasableExpression, Expression, ExpressionBuilder, SqlBool, sql } from 'kysely';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { DB } from 'src/schema/index.js';
import { anyUuid, asUuid } from 'src/utils/database.js';

/**
Who is asking, for the private check (the spec's "Who may see or act on a private photo"):
1. a user on a session, who sees and acts on their own private photos while that session is unlocked;
2. processing of a photo, which treats it like any other: a background job (`PROCESSING`, below), and a workflow run,
   which may act on the one photo of its owner's that triggered it (`AuthDto.workflowAssetIds`,
   src/gallery/utils/workflow-private.ts) and gets the strict form for everything else;
3. anyone else (a shared link, an API key, a request without a session): no private photo, their own included.
   That is `undefined`, the strict form. The viewer gate (test/gallery/private-viewer-gate.ts) lists every call that
   leaves the viewer out, so that a forgotten one cannot pass for a strict one.
*/
export type PrivateViewer =
  { userId: string; sessionId: string } | { userId: string; workflowAssetIds: string[] } | { processing: true };

/**
A background job reading photos for their own sake (building memories, say), never for showing them to someone: private
mode does not apply. Never derived from a request (`privateViewer` cannot return it); only job code names it.
*/
export const PROCESSING: PrivateViewer = Object.freeze({ processing: true });

export const privateViewer = (auth?: AuthDto): PrivateViewer | undefined => {
  if (!auth || auth.sharedLink || auth.apiKey) {
    return undefined;
  }
  // Before the session: a workflow's write carries a placeholder session (workflow-execution.service.ts).
  if (auth.workflowAssetIds) {
    return { userId: auth.user.id, workflowAssetIds: auth.workflowAssetIds };
  }
  return auth.session ? { userId: auth.user.id, sessionId: auth.session.id } : undefined;
};

/** The login session that may unlock private mode: none for a shared link, an API key or a workflow run. */
export const privateSessionId = (auth?: AuthDto): string | undefined => {
  const viewer = privateViewer(auth);
  return viewer && 'sessionId' in viewer ? viewer.sessionId : undefined;
};

type AnyEb = ExpressionBuilder<DB, keyof DB>;

/**
True while the session is unlocked. Given an id it is uncorrelated, so Postgres evaluates it once per query; given a
reference (`session.id`), once per row.
*/
export const privateUnlocked = (eb: AnyEb, sessionId: string | Expression<string>): Expression<SqlBool> =>
  eb.exists(
    eb
      .selectFrom('session_private_unlock')
      .select(eb.lit(1).as('unlocked'))
      .where('session_private_unlock.sessionId', '=', typeof sessionId === 'string' ? asUuid(sessionId) : sessionId)
      .where((w) =>
        w.or([
          w('session_private_unlock.expiresAt', 'is', null),
          w('session_private_unlock.expiresAt', '>', sql<Date>`now()`),
        ]),
      ),
  );

const privateRows = (eb: AnyEb, assetIdRef: string) =>
  eb
    .selectFrom('asset_private')
    .select(eb.lit(1).as('private'))
    .whereRef('asset_private.assetId', '=', sql.ref(assetIdRef));

/**
Whether the photo is marked private, whoever asks. For the owner's `isPrivate` field and private mode's own counts
and writes (private-mode.repository.ts), never for filtering what a viewer sees.
*/
export const isPrivate = (eb: AnyEb, assetIdRef = 'asset.id'): AliasableExpression<SqlBool> =>
  eb.exists(privateRows(eb, assetIdRef));

/**
The filter: true when the viewer may see the photo. No viewer means "never private", the form for anyone who is
not the owner (link visitors, partners and members on paths that serve only others' photos).
*/
export const notPrivateFor = (
  eb: AnyEb,
  viewer: PrivateViewer | undefined,
  assetIdRef = 'asset.id',
  ownerIdRef = 'asset.ownerId',
): Expression<SqlBool> => {
  if (!viewer) {
    return eb.not(eb.exists(privateRows(eb, assetIdRef)));
  }
  if ('processing' in viewer) {
    return sql<boolean>`true`;
  }
  const notOwn = (w: AnyEb) => w(sql.ref(ownerIdRef), '<>', asUuid(viewer.userId));
  if ('workflowAssetIds' in viewer) {
    // Hidden unless it is the owner's photo the run is processing.
    return eb.not(
      eb.exists(
        privateRows(eb, assetIdRef).where((w) =>
          w.or([notOwn(w as AnyEb), w.not(w(sql.ref('asset_private.assetId'), '=', anyUuid(viewer.workflowAssetIds)))]),
        ),
      ),
    );
  }
  return eb.not(
    eb.exists(
      privateRows(eb, assetIdRef).where((w) =>
        w.or([notOwn(w as AnyEb), w.not(privateUnlocked(w as AnyEb, viewer.sessionId))]),
      ),
    ),
  );
};

/**
For a phone stream whose rows may be the receiver's own: their own private photos pass (the phone holds them, as hidden
rows), nobody else's do. One NOT EXISTS with the owner inside it, as above.
*/
export const notPrivateUnlessOwn = (
  eb: AnyEb,
  userId: string,
  assetIdRef: string,
  ownerIdRef: string,
): Expression<SqlBool> =>
  eb.not(eb.exists(privateRows(eb, assetIdRef).where((w) => w(sql.ref(ownerIdRef), '<>', asUuid(userId)))));

/**
The private photos `viewer` may not see, as rows of the private table joined to their `asset`: `notPrivateFor` turned
round, for a query that starts from the private photos (what a viewer loses from a count) instead of testing each row
of a bigger one. Its unlock look-up is uncorrelated, so Postgres runs it once.
*/
export const privatePhotosHiddenFrom = (eb: ExpressionBuilder<DB, any>, viewer: PrivateViewer | undefined) => {
  const rows = eb.selectFrom('asset_private').innerJoin('asset', 'asset.id', 'asset_private.assetId');
  if (!viewer) {
    return rows;
  }
  if ('processing' in viewer) {
    return rows.where(sql<boolean>`false`);
  }
  const notOwn = (w: AnyEb) => w(sql.ref('asset.ownerId'), '<>', asUuid(viewer.userId));
  if ('workflowAssetIds' in viewer) {
    return rows.where((w) =>
      w.or([notOwn(w as AnyEb), w.not(w(sql.ref('asset_private.assetId'), '=', anyUuid(viewer.workflowAssetIds)))]),
    );
  }
  return rows.where((w) => w.or([notOwn(w as AnyEb), w.not(privateUnlocked(w as AnyEb, viewer.sessionId))]));
};

/**
"Only my private photos" (the settings page's Show, `TimeBucketDto.isPrivate`): the viewer's own private photos while
their session is unlocked, and nothing for anyone else (no viewer, a job, a workflow run, a key or a link). Strict on
its own, so it cannot widen a query; used beside `notPrivateFor`, never in its place.
*/
export const onlyOwnPrivateFor = (
  eb: AnyEb,
  viewer: PrivateViewer | undefined,
  assetIdRef = 'asset.id',
  ownerIdRef = 'asset.ownerId',
): Expression<SqlBool> => {
  if (!viewer || !('sessionId' in viewer)) {
    return sql<boolean>`false`;
  }
  return eb.and([
    eb(sql.ref(ownerIdRef), '=', asUuid(viewer.userId)),
    isPrivate(eb, assetIdRef),
    privateUnlocked(eb, viewer.sessionId),
  ]);
};
