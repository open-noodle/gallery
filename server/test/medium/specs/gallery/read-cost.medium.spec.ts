/**
Read cost gate (specs/2026-12-21-read-cost-gate-design.md): a read must cost what its viewer can see, not what the server
holds. It measures the work each read does in the database, adds photos the viewer cannot see, and measures again. It
fails when the work of a read grows and read-cost.known-growth.json does not list it, and says which SQL to look at.

  READ_COST=space,library pnpm exec vitest --config test/vitest.config.medium.mjs run \
    test/medium/specs/gallery/read-cost.medium.spec.ts

READ_COST names the servers to measure: `space` (a member of a 98-photo Space, with the reads of the Space read sweep) or
`library` (viewers without a Space). READ_COST_ONLY='^personal own: map$' keeps the reads whose viewer and name match.
READ_COST_REPORT is the folder of the report, with the full SQL and plan of each finding. READ_COST_UPDATE=1 accepts what
grows now and rewrites the list; the diff is what to explain in the pull request.
*/
import { Kysely, sql } from 'kysely';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { DB } from 'src/schema/index.js';
import { SyncTestContext } from 'test/medium.factory.js';
import { addOthers, seedLibraries } from 'test/medium/specs/gallery/read-cost.fixtures.js';
import {
  Cost,
  Explanation,
  Finding,
  KnownGrowth,
  PLANS,
  PlanName,
  Verdict,
  causesOf,
  explain,
  isGrowing,
  judge,
  newMeter,
} from 'test/medium/specs/gallery/read-cost.measure.js';
import { libraryReads } from 'test/medium/specs/gallery/read-cost.reads.js';
import { SweepContext, newSweepContext, seedSweep } from 'test/medium/specs/gallery/space-read-sweep.fixtures.js';
import { Reads, sweepReads } from 'test/medium/specs/gallery/space-read-sweep.reads.js';
import { getKyselyDB } from 'test/utils.js';

const SERVERS = (process.env.READ_COST ?? '').split(',').filter(Boolean);
const ONLY = process.env.READ_COST_ONLY || undefined;
const REPORT = resolve(process.env.READ_COST_REPORT || join(tmpdir(), 'read-cost-report'));
const UPDATE = process.env.READ_COST_UPDATE === '1';
const ASSETS = 20_000;
const UNRELATED = 80_000;
const CONFIRMATIONS = 2;
const KNOWN_FILE = resolve('test/medium/specs/gallery/read-cost.known-growth.json');
const plans = Object.keys(PLANS) as PlanName[];

type Measurement = { key: string; viewer: string; read: string; plan: PlanName; cost: Cost };
type Bind = (ctx: SweepContext, sync: SyncTestContext) => Record<string, Reads>;
/** Seeds a server, and returns its reads per viewer. */
const seeds: Record<string, (db: Kysely<DB>) => Promise<Bind>> = {
  space: async (db) => {
    const { small } = await seedSweep(db, { worldNames: ['small'], assets: ASSETS });
    return (ctx, sync) => ({ space: sweepReads(ctx, sync, small) });
  },
  library: async (db) => {
    const world = await seedLibraries(db, ASSETS);
    return (ctx, sync) => libraryReads(ctx, sync, world);
  },
};

const readKnown = () => JSON.parse(readFileSync(KNOWN_FILE, 'utf8')) as KnownGrowth;
const sorted = <T>(entries: Record<string, T>) =>
  Object.fromEntries(Object.entries(entries).toSorted(([a], [b]) => (a < b ? -1 : 1)));

/** One line per read, as Prettier leaves it. */
const format = (known: KnownGrowth) =>
  JSON.stringify(known, null, 2)
    .replaceAll(/\[\s+(\d+),\s+(\d+)\s+\]/g, '[$1, $2]')
    .replaceAll(/\{\s+("(?:fresh|cached)": \[.*?\])(?:,\s+("cached": \[.*?\]))?\s+\}/g, (_, first, second) =>
      second ? `{ ${first}, ${second} }` : `{ ${first} }`,
    ) + '\n';

const HOW_TO = [
  'A read should cost what its viewer can see. These depend on the size of the whole server, so they get slower for everyone as it fills up (#1466).',
  `Fix the query. Its full SQL and plan are in ${process.env.GITHUB_ACTIONS ? 'the read-cost artifact of this run' : REPORT}.`,
  'If the growth is right, accept it with READ_COST_UPDATE=1 and say why in the pull request.',
];

const unknown = SERVERS.filter((server) => !(server in seeds));
if (unknown.length > 0) {
  throw new Error(`READ_COST names no server of the read cost gate: ${unknown.join(', ')}`);
}

describe.each(Object.keys(seeds))('read cost on the %s server', (server) => {
  it.skipIf(!SERVERS.includes(server))(
    'does not grow with photos the viewer cannot see',
    async () => {
      const db = await getKyselyDB();
      const { rows } = await sql<{ name: string }>`SELECT current_database() AS name`.execute(db);
      const url = new URL(process.env.IMMICH_TEST_POSTGRES_URL!);
      url.pathname = `/${rows[0].name}`;
      const bind = await seeds[server](db);
      const known = readKnown();

      // By viewer, read and plan. Only totals: the plans of the first pass are not needed once a read is judged.
      const before = new Map<string, Cost>();
      const costs = [
        ['viewer', 'read', 'plan', 'pages before', 'pages after', 'rows before', 'rows after', 'ms after'],
      ];
      const findings = new Map<string, Finding>();
      const unconfirmed: string[] = [];
      const verdicts = new Map<string, Verdict>();
      const accepted: KnownGrowth = {};
      const measured = new Set<string>();
      const settled: string[] = [];

      /** Measures every read, or the ones in `keys`, on fresh statistics. */
      const pass = async (visit: (measurement: Measurement) => void, keys?: Set<string>) => {
        await sql`VACUUM ANALYZE`.execute(db);
        for (const plan of plans) {
          const meter = await newMeter(db, url.href, plan);
          const reads = bind(newSweepContext(meter.database), new SyncTestContext(meter.database));
          for (const [viewer, all] of Object.entries(reads)) {
            for (const [read, run] of Object.entries(all)) {
              const key = `${viewer}|${read}|${plan}`;
              if (keys ? keys.has(key) : ONLY === undefined || new RegExp(ONLY).test(`${viewer} ${read}`)) {
                visit({ key, viewer, read, plan, cost: await meter.measure(run) });
              }
            }
          }
          await meter.close();
        }
      };

      await pass(({ key, cost }) => before.set(key, cost));
      await addOthers(db, 'unrelated', UNRELATED);
      await pass(({ key, viewer, read, plan, cost: after }) => {
        const first = before.get(key)!;
        const numbers = [first.pages, after.pages, first.rows, after.rows, after.ms];
        costs.push([viewer, read, plan, ...numbers.map((value) => String(Math.round(value)))]);
        const entry = known[viewer]?.[read]?.[plan];
        const verdict = judge(first, after, UPDATE ? undefined : entry);
        verdicts.set(key, verdict);
        if (isGrowing(first, after)) {
          ((accepted[viewer] ??= {})[read] ??= {})[plan] = [after.pages, after.rows];
        } else if (entry) {
          settled.push(`${viewer}: ${read} (${plan})`);
        }
        measured.add(`${viewer}|${read}`);
        if (verdict === 'error' || (verdict !== 'ok' && !UPDATE)) {
          findings.set(key, { viewer, read, plan, verdict, before: first, after, accepted: entry, otherPlan: 'ok' });
        }
      });
      // Postgres plans from a random sample of each table, and some samples tip a plan that is close to another one. A cost
      // that comes from the query is there with every sample.
      for (let round = 0; round < CONFIRMATIONS && findings.size > 0; round++) {
        await pass(({ key, cost }) => {
          const finding = findings.get(key)!;
          const verdict = judge(finding.before, cost, finding.accepted);
          if (verdict === 'ok') {
            findings.delete(key);
            verdicts.set(key, 'ok');
            unconfirmed.push(
              `${finding.viewer}: ${finding.read} (${finding.plan}), ${finding.after.pages} pages and then ${cost.pages}`,
            );
          } else {
            findings.set(key, { ...finding, verdict, after: cost });
          }
        }, new Set(findings.keys()));
      }
      await db.destroy();
      expect(measured.size).toBeGreaterThan(0);

      if (UPDATE && ONLY === undefined) {
        const viewers = new Set(measured.values().map((key) => key.split('|', 1)[0]));
        const entries = [...viewers].map((viewer) => [viewer, sorted(accepted[viewer] ?? {})] as const);
        // Read again: the other server may have been measured at the same time.
        const updated = sorted({ ...readKnown(), ...Object.fromEntries(entries) });
        writeFileSync(KNOWN_FILE, format(updated));
      }

      const explanations = findings
        .values()
        .toArray()
        .toSorted((a, b) => b.after.pages - a.after.pages)
        .map((finding) => {
          const other = plans.find((plan) => plan !== finding.plan)!;
          const otherPlan = verdicts.get(`${finding.viewer}|${finding.read}|${other}`)!;
          return explain({ ...finding, otherPlan }, { assets: ASSETS, unrelated: UNRELATED });
        });
      report(server, measured.size, explanations, { settled, unconfirmed });
      writeFileSync(join(REPORT, `${server}.tsv`), costs.map((row) => row.join('\t')).join('\n') + '\n');
      if (explanations.length > 0) {
        expect.fail(message(explanations));
      }
    },
    3_600_000,
  );
});

const message = (explanations: Explanation[]) => {
  const causes = causesOf(explanations);
  return [
    `Reads cost more because the server grew: ${explanations.length} measurements, by the query they come from.`,
    ...causes.map(({ title, worst, others }) =>
      [
        title,
        `  ${worst.title}`,
        ...worst.lines.map((line) => `    ${line}`),
        ...others.slice(0, 10).map((other) => `  ${other}`),
        ...(others.length > 10 ? [`  and ${others.length - 10} more`] : []),
      ].join('\n'),
    ),
    HOW_TO.join('\n'),
  ].join('\n\n');
};

const fileOf = (title: string) =>
  `${title
    .replaceAll(/[^\w]+/g, '-')
    .replace(/-$/, '')
    .toLowerCase()}.txt`;

type Notes = { settled: string[]; unconfirmed: string[] };
const report = (server: string, reads: number, explanations: Explanation[], { settled, unconfirmed }: Notes) => {
  mkdirSync(REPORT, { recursive: true });
  const causes = causesOf(explanations);
  const markdown = [
    `## Read cost, ${server} server: ${reads} reads, ${explanations.length} findings`,
    '',
    ...(explanations.length > 0 ? HOW_TO.flatMap((line) => [line, '']) : []),
    ...causes.flatMap(({ title, worst, others }) => [
      `### ${title}`,
      '',
      `**${worst.title}**`,
      '',
      ...worst.lines.map((line) => `- ${line}`),
      `- SQL and plan: \`${fileOf(worst.title)}\``,
      '',
      ...(others.length > 0
        ? [
            `<details><summary>${others.length} more measurements</summary>`,
            '',
            ...others.map((other) => `- ${other}`),
            '',
            '</details>',
            '',
          ]
        : []),
    ]),
    ...(unconfirmed.length > 0
      ? [
          `### Not confirmed (${unconfirmed.length})`,
          '',
          'Over the limit once, and not when measured again. Postgres is undecided between two plans here.',
          '',
          ...unconfirmed.map((entry) => `- ${entry}`),
          '',
        ]
      : []),
    ...(settled.length > 0
      ? [
          `### No longer growing (${settled.length})`,
          '',
          'If your change did this, run READ_COST_UPDATE=1 to take them off read-cost.known-growth.json, so that they stay that way. Some do either from run to run.',
          '',
          ...settled.map((entry) => `- ${entry}`),
          '',
        ]
      : []),
  ];
  writeFileSync(join(REPORT, `${server}.md`), markdown.join('\n'));
  for (const { title, detail } of explanations) {
    writeFileSync(join(REPORT, fileOf(title)), detail);
  }
  if (process.env.GITHUB_ACTIONS) {
    // Shown on the changed line when it is part of the pull request.
    for (const { title, worst, others } of causes.slice(0, 10)) {
      const place = worst.source ? `file=server/${worst.source.file},line=${worst.source.line},` : '';
      const text = [title, worst.title, ...worst.lines, `and ${others.length} more measurements`];
      console.log(`::error ${place}title=Read cost::${text.join('%0A')}`);
    }
  }
};
