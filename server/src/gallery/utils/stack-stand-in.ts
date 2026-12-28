// Private mode and stacks (specs/2026-12-27-private-mode-design.md, "Counts and covers"). A stack's stored primary is
// never changed by private mode. A viewer who can't see it gets a stand-in: the stack's first member they can see with
// the stored primary's visibility (so the stack stays in the view it was in: a stack shows where its primary is), then
// any other, each by `fileCreatedAt` then id (the order Immich lists members in, with a tie-break). One SQL expression
// picks it, and every surface reads that pick ({@link shownStackPrimary}, `standInId`).
// Its count is only what they can see; with fewer than two left it is a plain photo, with none it is gone. The
// unlocked owner, and every stack with nothing private in it, is Immich's own.
import { AliasedExpression, Expression, ExpressionBuilder, SqlBool, sql } from 'kysely';
import { columns } from 'src/database.js';
import { AssetVisibility } from 'src/enum.js';
import { notPrivateFor, type PrivateViewer } from 'src/gallery/utils/asset-private.js';
import { DB } from 'src/schema/index.js';

type AnyEb = ExpressionBuilder<DB, keyof DB>;

/** The stack's live members (not trashed, Timeline or Archive), the pool a stand-in comes from. */
const liveMembers = (eb: AnyEb, stackIdRef: string) =>
  eb
    .selectFrom('asset as member')
    .where((w) => w(sql.ref('member.stackId'), '=', sql.ref(stackIdRef)))
    .where('member.deletedAt', 'is', null)
    .where('member.visibility', 'in', [sql.lit(AssetVisibility.Timeline), sql.lit(AssetVisibility.Archive)]);

const memberShown = (eb: AnyEb, viewer: PrivateViewer | undefined) =>
  notPrivateFor(eb, viewer, 'member.id', 'member.ownerId');

/** The primary `viewer` sees: the stored one if they can see it, else the stand-in; null when they see no member. */
export const shownStackPrimary = (
  eb: ExpressionBuilder<any, any>,
  viewer: PrivateViewer | undefined,
  stackRef = 'stack',
) => {
  const e = eb as AnyEb;
  const storedVisibility = e
    .selectFrom('asset as stored')
    .select('stored.visibility')
    .where((w) => w(sql.ref('stored.id'), '=', sql.ref(`${stackRef}.primaryAssetId`)));
  const standIn = liveMembers(e, `${stackRef}.id`)
    .select('member.id')
    .where((w) => memberShown(w as AnyEb, viewer))
    .orderBy(sql`case when "member"."visibility" = (${storedVisibility}) then 0 else 1 end`)
    .orderBy('member.fileCreatedAt', 'asc')
    .orderBy('member.id', 'asc')
    .limit(1);
  return sql<
    string | null
  >`case when ${notPrivateFor(e, viewer, `${stackRef}.primaryAssetId`, `${stackRef}.ownerId`)} then ${sql.ref(`${stackRef}.primaryAssetId`)} else (${standIn}) end`;
};

/**
True when `viewer` sees the stack as a plain photo or not at all: its stored primary or one of its live members is
hidden from them and fewer than two are left. A stack with nothing hidden stays Immich's, however many members it has.
*/
export const stackFolded = (
  eb: ExpressionBuilder<any, any>,
  viewer: PrivateViewer | undefined,
  stackIdRef = 'stack.id',
): Expression<SqlBool> => {
  const e = eb as AnyEb;
  const hidden = liveMembers(e, stackIdRef)
    .select(sql.lit(1).as('one'))
    .where((w) => w.not(memberShown(w as AnyEb, viewer)));
  const primaryHidden = e
    .selectFrom('stack as folded')
    .select(sql.lit(1).as('one'))
    .where((w) => w(sql.ref('folded.id'), '=', sql.ref(stackIdRef)))
    .where((w) => w.not(notPrivateFor(w as AnyEb, viewer, 'folded.primaryAssetId', 'folded.ownerId')));
  const shown = liveMembers(e, stackIdRef)
    .select((w) => w.fn.countAll<number>().as('count'))
    .where((w) => memberShown(w as AnyEb, viewer));
  return sql<boolean>`((exists (${hidden}) or exists (${primaryHidden})) and (${shown}) < 2)`;
};

/** The flags {@link shownStack} reads, selected beside a stack row. */
export const stackPrivateFlags = (
  eb: ExpressionBuilder<any, any>,
  viewer: PrivateViewer | undefined,
  stackRef = 'stack',
): [
  AliasedExpression<SqlBool, 'primaryShown'>,
  AliasedExpression<SqlBool, 'folded'>,
  AliasedExpression<string | null, 'standInId'>,
] => [
  sql<boolean>`${notPrivateFor(eb as AnyEb, viewer, `${stackRef}.primaryAssetId`, `${stackRef}.ownerId`)}`.as(
    'primaryShown',
  ),
  sql<boolean>`${stackFolded(eb, viewer, `${stackRef}.id`)}`.as('folded'),
  shownStackPrimary(eb, viewer, stackRef).as('standInId'),
];

type Flags = { primaryShown?: SqlBool; folded?: SqlBool; standInId?: string | null };
type Member = { id: string };

const strip = <S extends Flags>({ primaryShown: _primaryShown, folded: _folded, standInId: _standInId, ...stack }: S) =>
  stack;

/**
A stack read with {@link stackPrivateFlags}, whose `assets` are already the members the viewer can see, as the viewer
sees it: the stand-in as primary, or undefined when it is a plain photo or gone.
*/
export const shownStack = <S extends Flags & { primaryAssetId: string; assets: Member[] }>(
  stack: S | undefined,
): Omit<S, keyof Flags> | undefined => {
  if (!stack) {
    return undefined;
  }
  if (stack.folded) {
    return undefined;
  }
  if (stack.primaryShown !== false) {
    return strip(stack);
  }
  return stack.standInId ? strip({ ...stack, primaryAssetId: stack.standInId }) : undefined;
};

/** `shownStack` over a list, keeping only those whose shown primary is `primaryAssetId` when one is asked for. */
export const shownStacks = <S extends Flags & { primaryAssetId: string; assets: Member[] }>(
  stacks: S[],
  primaryAssetId?: string,
) =>
  stacks
    .map((stack) => shownStack(stack))
    .filter((stack) => !!stack && (!primaryAssetId || stack.primaryAssetId === primaryAssetId)) as Array<
    Omit<S, keyof Flags>
  >;

/**
The asset detail's stack (`AssetRepository.getById` with `stack.assets`): its `assets` are the members the viewer can
see other than the stored primary. With the primary hidden, the stand-in moves out of `assets` into `primaryAssetId`,
so the count (`assets.length + 1`) stays what the viewer sees.
*/
export const withShownAssetStack = <R extends { stack?: unknown } | undefined>(row: R): R => {
  const stack = row?.stack as (Flags & { primaryAssetId: string; assets: Member[] }) | null | undefined;
  if (!row || !stack || (stack.primaryShown === undefined && stack.folded === undefined)) {
    return row;
  }
  if (stack.folded) {
    return { ...row, stack: null };
  }
  if (stack.primaryShown !== false) {
    return { ...row, stack: strip(stack) };
  }
  // `assets` lists Timeline members only (Immich's detail); the stand-in may be an archived one, and counts as one.
  const rest = stack.assets.filter(({ id }) => id !== stack.standInId);
  if (!stack.standInId || rest.length === 0) {
    return { ...row, stack: null };
  }
  return { ...row, stack: strip({ ...stack, primaryAssetId: stack.standInId, assets: rest }) };
};

// The phone streams use the strict form: a phone is never unlocked (until PR 4), the owner's included.

/** `columns.syncStack` with the primary a phone shows: the stand-in when the stored one is private. */
export const syncStackColumns = <D, T extends keyof D>(eb: ExpressionBuilder<D, T>) =>
  columns.syncStack.map((column) =>
    column === 'stack.primaryAssetId' ? shownStackPrimary(eb, undefined).as('primaryAssetId') : column,
  ) as unknown as typeof columns.syncStack;

/** A stack stream filter: the stack is still a stack on a phone (not folded to one photo, or gone). */
export const syncStackShown = <D, T extends keyof D>(eb: ExpressionBuilder<D, T>): Expression<SqlBool> =>
  (eb as unknown as AnyEb).not(stackFolded(eb, undefined));

/** A synced asset row's `stackId`: none when its stack is folded on a phone, so the photo shows as a plain one. */
const syncAssetStackId = <D, T extends keyof D>(eb: ExpressionBuilder<D, T>) =>
  sql<string | null>`case when ${stackFolded(eb, undefined, 'asset.stackId')} then null else "asset"."stackId" end`;

/** Any synced asset column list, with {@link syncAssetStackId} for `asset.stackId`. */
export const syncFoldedStackIdColumns =
  <C extends readonly unknown[]>(list: C) =>
  <D, T extends keyof D>(eb: ExpressionBuilder<D, T>) =>
    list.map((column) => (column === 'asset.stackId' ? syncAssetStackId(eb).as('stackId') : column)) as unknown as C;

/** `columns.syncPartnerAsset` for the partner streams, with {@link syncAssetStackId}. */
export const syncPartnerAssetColumns = syncFoldedStackIdColumns(columns.syncPartnerAsset);

/**
`columns.syncStack` for a stream that has already joined `asset` on the shown primary ({@link isShownStackPrimary}): the
primary column is that row's id.
*/
export const syncStackColumnsOn = (assetIdRef: 'asset.id') =>
  columns.syncStack.map((column) =>
    column === 'stack.primaryAssetId' ? `${assetIdRef} as primaryAssetId` : column,
  ) as unknown as typeof columns.syncStack;

/**
A stack stream's row filter, for a query joining `stack` on `stack.id = asset.stackId`: `asset` is the stack's shown
primary on a phone and the stack is still a stack there. Joining through `asset.stackId` keeps the indexed lookup.
*/
export const isShownStackPrimary = <D, T extends keyof D>(eb: ExpressionBuilder<D, T>): Expression<SqlBool> => {
  const e = eb as unknown as AnyEb;
  return e.and([e(e.ref('asset.id'), '=', shownStackPrimary(e, undefined)), e.not(stackFolded(e, undefined))]);
};

/**
`GET /stacks?primaryAssetId=`: the stack holding that photo. {@link shownStacks} then keeps it only when the photo is the
primary the viewer is shown, so a private id finds nothing and a stand-in's id finds its stack.
*/
export const stackHoldingAsset = (eb: ExpressionBuilder<DB, 'stack'>, assetId: string) =>
  eb('stack.id', '=', eb.selectFrom('asset').select('asset.stackId').where('asset.id', '=', assetId));

/**
`StackRepository.create`'s match: the stacks whose primary, as `viewer` is shown it, is among `assetIds`. Immich merges
a stack when its primary is picked; a viewer shown a stand-in picks the stand-in, and the whole stack merges as it would
have. For the unlocked owner, and every stack with nothing private in it, this is Immich's `primaryAssetId IN`. Only
the stacks holding one of `assetIds` are tested (a primary, stored or shown, is a member), found through the photos'
`stackId`, so the stand-in is not worked out for each of the owner's stacks.
*/
export const stackShownBy = (
  eb: ExpressionBuilder<DB, 'stack'>,
  assetIds: string[],
  viewer: PrivateViewer | undefined,
) =>
  eb.and([
    eb('stack.id', 'in', eb.selectFrom('asset').select('asset.stackId').where('asset.id', 'in', assetIds)),
    eb.or([eb('stack.primaryAssetId', 'in', assetIds), eb(shownStackPrimary(eb, viewer), 'in', assetIds)]),
  ]);
