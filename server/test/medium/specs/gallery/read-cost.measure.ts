import { createPostgres } from '@immich/sql-tools';
import { Kysely, KyselyPlugin, sql } from 'kysely';
import { PostgresJSDialect } from 'kysely-postgres-js';
import { groupBy, maxBy, sumBy } from 'lodash-es';
import { DB } from 'src/schema/index.js';
import { getKyselyConfig } from 'src/utils/database.js';

// Measures what a read costs the database, in 8 kB pages and rows instead of milliseconds, and explains a cost that
// follows the size of the server. The rules are in `judge`; specs/2026-12-21-read-cost-gate-design.md has the reasons.

export type PlanNode = {
  'Node Type': string;
  'Relation Name'?: string;
  'Index Name'?: string;
  'Actual Rows': number;
  'Actual Loops': number;
  'Rows Removed by Filter'?: number;
  'Rows Removed by Join Filter'?: number;
  'Rows Removed by Index Recheck'?: number;
  'Shared Hit Blocks': number;
  'Shared Read Blocks': number;
  Plans?: PlanNode[];
};

export type Statement = { sql: string; pages: number; rows: number; plan: PlanNode; origin?: Error };
/** `ms` is for the report: no rule looks at it. */
export type Cost = { pages: number; rows: number; ms: number; statements: Statement[]; error?: string };
/** Pages and rows a read took on the grown server when that was accepted. */
export type Accepted = [pages: number, rows: number];
/** By viewer, read and plan. */
export type KnownGrowth = Record<string, Record<string, Partial<Record<PlanName, Accepted>>>>;

/**
What the database image of a Gallery install sets (postgres/postgresql.ssd.conf in immich-app/base-images), and the test
container does not. With the defaults of Postgres the planner prefers to read whole tables, which a real server does not.
*/
export const INSTALLED_SETTINGS = {
  random_page_cost: '1.2',
  effective_io_concurrency: '200',
  work_mem: '16MB',
  jit: 'off',
};

/** Postgres picks `cached` once a long-running server has used a statement often: it does not see the parameters. */
export const PLANS = { fresh: 'force_custom_plan', cached: 'force_generic_plan' };
export type PlanName = keyof typeof PLANS;

const pagesOf = (node: PlanNode) => node['Shared Hit Blocks'] + node['Shared Read Blocks'];
const discardedBy = (node: PlanNode) =>
  (node['Rows Removed by Filter'] ?? 0) +
  (node['Rows Removed by Join Filter'] ?? 0) +
  (node['Rows Removed by Index Recheck'] ?? 0);
const ownRows = (node: PlanNode) => (node['Actual Rows'] + discardedBy(node)) * node['Actual Loops'];
const ownPages = (node: PlanNode) => pagesOf(node) - sumBy(node.Plans ?? [], pagesOf);
const nodesOf = (node: PlanNode): PlanNode[] => [node, ...(node.Plans ?? []).flatMap((child) => nodesOf(child))];

export const statementOf = (text: string, plan: PlanNode, origin?: Error): Statement => ({
  sql: text,
  pages: pagesOf(plan),
  rows: sumBy(nodesOf(plan), ownRows),
  plan,
  origin,
});

export const costOf = (statements: Statement[], error?: string, ms = 0): Cost => ({
  ms,
  pages: sumBy(statements, 'pages'),
  rows: sumBy(statements, 'rows'),
  statements,
  error,
});

// ---- rules

type Limit = { factor: number; pages: number; rows: number };
const growsBy = (before: Pick<Cost, 'pages' | 'rows'>, after: Cost, { factor, pages, rows }: Limit) =>
  (after.pages >= before.pages * factor && after.pages - before.pages >= pages) ||
  (after.rows >= before.rows * factor && after.rows - before.rows >= rows);

// A viewer sees at most about 1,000 photos, and Postgres finds one and what belongs to it through the indexes in up to 8
// pages. So 8,000 pages can still be the viewer's own photos: on a small server it scans the table instead, which is
// cheaper there. A read of more than a third of the 80,000 added photos cannot.
const FAILED: Limit = { factor: 2.5, pages: 8000, rows: 30_000 };
// Between the two a read may do either from run to run: it goes on the list, and does not fail when it is not there.
const LISTED: Limit = { factor: 1.5, pages: 2500, rows: 10_000 };
// A read on the list already grows, so only a much larger cost than the accepted one is news: a plan that flips between
// two runs of the same code moves a read by up to 80,000 rows. Its 200,000 rows are the whole server, twice.
const WORSE: Limit = { factor: 4, pages: 30_000, rows: 200_000 };

export type Verdict = 'ok' | 'grows' | 'worse' | 'error';

/** `accepted` is the read's entry in the list of known growth. */
export const judge = (before: Cost, after: Cost, accepted?: Accepted): Verdict => {
  if (before.error ?? after.error) {
    return 'error';
  }
  if (accepted === undefined) {
    return growsBy(before, after, FAILED) ? 'grows' : 'ok';
  }
  const [pages, rows] = accepted;
  return growsBy({ pages, rows }, after, WORSE) ? 'worse' : 'ok';
};

export const isGrowing = (before: Cost, after: Cost) => growsBy(before, after, LISTED);

// ---- explanation

const count = (value: number) => Math.round(value).toLocaleString('en-US');

/** The repository method that built the statement, from the stack at the time. */
export const sourceOf = (origin?: Error) => {
  const frames = (origin?.stack ?? '')
    .split('\n')
    .filter((line) => !line.includes('node_modules'))
    .map((line) => /at (?:async )?(?:(.+?) \()?[^(]*?\/(src\/[^:)]+):(\d+)/.exec(line))
    .filter((match) => match !== null)
    .map(([, name, file, line]) => ({ name: name?.replace(/^(Object|_)\./, ''), file, line: Number(line) }));
  return frames.find(({ file }) => file.includes('/repositories/')) ?? frames[0];
};

type Measure = 'pages' | 'rows';

/** The step of the plan that costs the most by itself. */
const heaviest = (plan: PlanNode, measure: Measure) => {
  // A CTE scan is charged for the pages of the steps behind it, which are in the plan as well.
  const nodes = nodesOf(plan).filter((node) => node['Node Type'] !== 'CTE Scan');
  const tables = nodes.filter((node) => node['Relation Name']);
  return (measure === 'pages' ? maxBy(nodes, ownPages) : maxBy(tables, ownRows)) ?? plan;
};

const describeStep = (node: PlanNode) => {
  const loops = node['Actual Loops'];
  const target = node['Relation Name'] ? ` on "${node['Relation Name']}"` : '';
  const index = node['Index Name'] ? ` using ${node['Index Name']}` : '';
  const times = loops > 1 ? `, run ${count(loops)} times` : '';
  const kept = node['Actual Rows'] * loops;
  const discarded = discardedBy(node) * loops;
  const rows =
    discarded > 0 ? `${count(kept + discarded)} rows, ${count(discarded)} of them for nothing` : `${count(kept)} rows`;
  return `${node['Node Type']}${target}${index}${times}: ${count(ownPages(node))} pages, ${rows}`;
};

const adviceFor = (node: PlanNode, plan: PlanName, otherPlan: Verdict) => {
  const advice: string[] = [];
  if (node['Actual Loops'] >= 1000) {
    advice.push(
      'This step runs once per row of a set that follows the server. Collect the ids the viewer can reach once and start from them, as `spaceAssetIdIn` does (src/utils/shared-space-album-scope.ts).',
    );
  } else if (node['Node Type'] === 'Seq Scan') {
    advice.push(
      `This step reads all of "${node['Relation Name']}". Start from the rows the viewer can reach, or give the condition an index.`,
    );
  } else {
    advice.push(
      'This step reads rows of every user and filters later. Put the owner, album or Space condition on this table, or in its index.',
    );
  }
  if (plan === 'cached' && otherPlan === 'ok') {
    advice.push(
      'Only the cached plan does this: Postgres makes it without seeing the parameters. Write a value the plan depends on as a literal, as `visibility` in filter-suggestion.repository.ts.',
    );
  }
  return advice;
};

export type Finding = {
  viewer: string;
  read: string;
  plan: PlanName;
  verdict: Exclude<Verdict, 'ok'>;
  before: Cost;
  after: Cost;
  accepted?: Accepted;
  otherPlan: Verdict;
};

export type Explanation = {
  title: string;
  lines: string[];
  source?: ReturnType<typeof sourceOf>;
  /** SQL and full plan of the statement to look at. */
  detail: string;
};

export const explain = (finding: Finding, server: { assets: number; unrelated: number }): Explanation => {
  const { viewer, read, plan, verdict, before, after, accepted, otherPlan } = finding;
  const title = `${viewer} | ${read} (${plan} plan)`;
  if (verdict === 'error') {
    return { title, lines: [`The read failed: ${before.error ?? after.error}`], detail: '' };
  }

  // What broke the rule: a scan of a small index can touch every photo and read few pages.
  const from = accepted ? { pages: accepted[0], rows: accepted[1] } : before;
  const limit = accepted ? WORSE : FAILED;
  const measure = growsBy(from, after, { ...limit, rows: Infinity }) ? 'pages' : 'rows';
  // The statement that grew the most. One that runs several times is added up on both sides.
  const spent = new Map<string, number>();
  for (const statement of before.statements) {
    spent.set(statement.sql, (spent.get(statement.sql) ?? 0) + statement[measure]);
  }
  const grown = maxBy(after.statements, (statement) => statement[measure] - (spent.get(statement.sql) ?? 0))!;
  const step = heaviest(grown.plan, measure);
  const source = sourceOf(grown.origin);

  const change =
    verdict === 'grows'
      ? `With ${count(server.assets)} photos on the server it read ${count(before.pages)} pages and ${count(before.rows)} rows. After adding ${count(server.unrelated)} photos this viewer cannot see: ${count(after.pages)} pages and ${count(after.rows)} rows.`
      : `It is known to grow with the server, and was accepted at ${count(accepted![0])} pages and ${count(accepted![1])} rows. Now it reads ${count(after.pages)} pages and ${count(after.rows)} rows.`;
  return {
    title,
    source,
    lines: [
      change,
      `Costliest step: ${describeStep(step)}`,
      ...adviceFor(step, plan, otherPlan).map((line) => `Try: ${line}`),
    ],
    detail: [
      title,
      '',
      change,
      '',
      `-- ${source ? `server/${source.file}:${source.line}` : 'unknown source'}`,
      grown.sql,
      '',
      JSON.stringify(grown.plan, null, 2),
      '',
    ].join('\n'),
  };
};

/** Findings that come from the same line of code. One bad condition often shows up in many reads. */
export type Cause = { title: string; worst: Explanation; others: string[] };

/** The worst first, in the order of `explanations`. */
export const causesOf = (explanations: Explanation[]): Cause[] =>
  Object.values(groupBy(explanations, ({ title, source }) => (source ? `${source.file}:${source.line}` : title))).map(
    ([worst, ...others]) => ({
      title: worst.source
        ? `${worst.source.name ?? 'Query'}, server/${worst.source.file}:${worst.source.line}`
        : 'Unknown query',
      worst,
      others: others.map(({ title }) => title),
    }),
  );

// ---- measuring

/** Remembers where each statement was built. The stack is only formatted when a finding needs it. */
class OriginRecorder implements KyselyPlugin {
  private origins = new Map<string, Error>();
  constructor(private db: () => Kysely<DB>) {}

  of(text: string) {
    return this.origins.get(text);
  }

  transformQuery({ node, queryId }: Parameters<KyselyPlugin['transformQuery']>[0]) {
    try {
      this.origins.set(this.db().getExecutor().compileQuery(node, queryId).sql, new Error('origin'));
    } catch {
      // Part of a statement, which does not compile by itself.
    }
    return node;
  }

  transformResult({ result }: Parameters<KyselyPlugin['transformResult']>[0]) {
    return Promise.resolve(result);
  }
}

export type Meter = {
  database: Kysely<DB>;
  measure: (read: () => Promise<unknown>) => Promise<Cost>;
  close: () => Promise<void>;
};

/**
A connection on which Postgres reports the plan of every statement it runs (auto_explain), with the plan it would use
`fresh` or `cached`. Reads are measured one at a time.
*/
export const newMeter = async (admin: Kysely<DB>, url: string, plan: PlanName): Promise<Meter> => {
  const { rows } = await sql<{ name: string }>`SELECT current_database() AS name`.execute(admin);
  const settings = {
    ...INSTALLED_SETTINGS,
    // Whether a plan is parallel depends on the machine's other work.
    max_parallel_workers_per_gather: '0',
    statement_timeout: '120000',
    plan_cache_mode: PLANS[plan],
    session_preload_libraries: 'auto_explain',
    client_min_messages: 'log',
    'auto_explain.log_min_duration': '0',
    'auto_explain.log_analyze': 'on',
    'auto_explain.log_buffers': 'on',
    'auto_explain.log_timing': 'off',
    'auto_explain.log_format': 'json',
  };
  // Defaults of this throwaway database, for the connections opened until `close`.
  for (const [key, value] of Object.entries(settings)) {
    await sql`ALTER DATABASE ${sql.id(rows[0].name)} SET ${sql.raw(key)} = ${sql.lit(value)}`.execute(admin);
  }

  let statements: Statement[] = [];
  // The plan arrives before the result of its statement, so it belongs to the read that is running.
  const onNotice = ({ message }: { message?: string }) => {
    const start = message?.includes('plan:') ? message.indexOf('{') : -1;
    if (start === -1) {
      return;
    }
    const report = JSON.parse(message!.slice(start)) as { 'Query Text': string; Plan: PlanNode };
    statements.push(statementOf(report['Query Text'], report.Plan, origins.of(report['Query Text'])));
  };
  const connection = { connectionType: 'url' as const, url };
  const dialect = new PostgresJSDialect({ postgres: createPostgres({ connection, onNotice: onNotice as never }) });
  const database: Kysely<DB> = new Kysely<DB>({ ...getKyselyConfig(connection), dialect });
  const origins = new OriginRecorder(() => database);

  return {
    database: database.withPlugin(origins),
    measure: async (read) => {
      statements = [];
      const start = performance.now();
      try {
        await read();
      } catch (error) {
        return costOf(statements, (error as Error).message, performance.now() - start);
      }
      return costOf(statements, undefined, performance.now() - start);
    },
    close: async () => {
      await database.destroy();
      await sql`ALTER DATABASE ${sql.id(rows[0].name)} RESET ALL`.execute(admin);
    },
  };
};
