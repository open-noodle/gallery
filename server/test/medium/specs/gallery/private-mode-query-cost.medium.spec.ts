/**
The cost of the private check (specs/2026-12-27-private-mode-design.md, "The check" and "Cost"). The check is one
NOT EXISTS against `asset_private`, which Postgres turns into an anti-join: one pass over the (small) table of private
photos, whatever the grid size. The forms measured during the design that read worse (an OR across both conditions
around the subquery, NOT IN) plan as a SubPlan run once per row instead. This pins the plan shape for each form of the
check on a timeline-shaped query, so a rewrite of the helper that loses the anti-join fails here.

The session lookup inside the viewer form is uncorrelated, so it plans as an InitPlan, run once per query; an InitPlan
is fine, a SubPlan is not.

A control plans the rejected `OR` form on the same query and must find the per-row SubPlan, so the test can tell the
two shapes apart: it is what a rewrite of the helper into that form would show.
*/
import { Kysely, sql } from 'kysely';
import { AssetVisibility } from 'src/enum.js';
import { notPrivateFor, type PrivateViewer } from 'src/gallery/utils/asset-private.js';
import { DB } from 'src/schema/index.js';
import { unlockSessions } from 'test/gallery/private-mode.js';
import { mediumFactory } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let db: Kysely<DB>;

type PlanNode = { 'Node Type': string; 'Join Type'?: string; 'Subplan Name'?: string; Plans?: PlanNode[] };

const nodes = (plan: PlanNode): PlanNode[] => [plan, ...(plan.Plans ?? []).flatMap((child) => nodes(child))];

let ownerId: string;
let sessionId: string;

beforeAll(async () => {
  db = await getKyselyDB();
  const cluster = await db.insertInto('cluster_group').defaultValues().returning('id').executeTakeFirstOrThrow();
  const owner = await db
    .insertInto('user')
    .values(mediumFactory.userInsert({ clusterGroupId: cluster.id }))
    .returning('id')
    .executeTakeFirstOrThrow();
  ownerId = owner.id;
  const session = await db
    .insertInto('session')
    .values(mediumFactory.sessionInsert({ userId: ownerId }))
    .returning('id')
    .executeTakeFirstOrThrow();
  sessionId = session.id;
  await unlockSessions(db, sessionId);

  const assets = Array.from({ length: 3000 }, () => mediumFactory.assetInsert({ ownerId }));
  for (let start = 0; start < assets.length; start += 500) {
    await db
      .insertInto('asset')
      .values(assets.slice(start, start + 500))
      .execute();
  }
  await db
    .insertInto('asset_private')
    .values(assets.slice(0, 300).map(({ id }) => ({ assetId: id })))
    .execute();
  await sql`ANALYZE "asset", "asset_private", "session_private_unlock"`.execute(db);
});

/** The rejected form: not private, OR the owner on an unlocked session. Same rows, a per-row subplan. */
const orForm = (viewer: { userId: string; sessionId: string }) =>
  sql<boolean>`(NOT EXISTS (SELECT 1 FROM "asset_private" p WHERE p."assetId" = "asset"."id") OR ("asset"."ownerId" = ${viewer.userId} AND EXISTS (SELECT 1 FROM "session_private_unlock" u WHERE u."sessionId" = ${viewer.sessionId})))`;

const planFor = async (viewer: PrivateViewer | undefined, form: 'check' | 'or' = 'check') => {
  const query = db
    .selectFrom('asset')
    .select(['asset.id', 'asset.fileCreatedAt'])
    .where('asset.ownerId', '=', ownerId)
    .where('asset.visibility', '=', AssetVisibility.Timeline)
    .where('asset.deletedAt', 'is', null)
    .where((eb) => (form === 'or' && viewer && 'sessionId' in viewer ? orForm(viewer) : notPrivateFor(eb, viewer)))
    .orderBy('asset.fileCreatedAt', 'desc')
    .compile();
  const { rows } = await sql<{ 'QUERY PLAN': [{ Plan: PlanNode }] }>`EXPLAIN (FORMAT JSON) ${sql.raw(
    query.sql.replaceAll(/\$(\d+)/g, (_, index) => `'${String(query.parameters[Number(index) - 1])}'`),
  )}`.execute(db);
  return nodes(rows[0]['QUERY PLAN'][0].Plan);
};

describe('private check plan shape', () => {
  const viewers = {
    none: () => undefined as PrivateViewer | undefined,
    owner: () => ({ userId: ownerId, sessionId }),
    other: () => ({ userId: '00000000-0000-4000-8000-000000000000', sessionId }),
  };
  it.each([
    ['no viewer (others, links)', 'none'],
    ['the owner on a session', 'owner'],
    ['someone else on a session', 'other'],
  ] as const)('%s: an anti-join, no per-row subplan', async (_label, viewer) => {
    const plan = await planFor(viewers[viewer]());
    expect(plan.some((node) => node['Join Type'] === 'Anti')).toBe(true);
    expect(plan.filter((node) => node['Subplan Name']?.startsWith('SubPlan'))).toEqual([]);
  });

  it('the rejected OR form, as a control: a per-row subplan, no anti-join', async () => {
    const plan = await planFor(viewers.owner(), 'or');
    expect(plan.some((node) => node['Join Type'] === 'Anti')).toBe(false);
    expect(plan.some((node) => node['Subplan Name']?.startsWith('SubPlan'))).toBe(true);
  });
});
