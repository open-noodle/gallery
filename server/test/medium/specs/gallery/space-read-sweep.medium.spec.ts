/**
Space read sweep (#1466), opt-in: runs every Space-scoped read through its service on a server of realistic size and
writes how long each takes, so a read whose cost follows the server instead of the Space stands out before a user
reports it. The viewers and their Spaces are in space-read-sweep.fixtures.ts, the reads in space-read-sweep.reads.ts.
`small` is a member of one 98-asset Space, so any of its rows that is not fast is suspect.

  SPACE_SWEEP=/tmp/sweep.txt pnpm exec vitest --config test/vitest.config.medium.mjs run \
    test/medium/specs/gallery/space-read-sweep.medium.spec.ts

SPACE_SWEEP_ONLY='^small space: buckets' keeps the reads whose viewer and name match. A summary goes next to the report,
as .md. The Gallery Space Sweep workflow runs all of it nightly.

Each read runs twice with the plan Postgres makes for its parameters (`custom`) and twice with the one it can settle on
once a long-running server has cached it (`generic`); the second run counts. Run nothing else meanwhile. Timings
depend on the machine, so it compares none with an earlier run. It fails when a read throws, takes longer than
READ_LIMIT_MS (or its own limit in KNOWN_SLOW) in the second run and in a third, or has a statement that runs into STATEMENT_LIMIT_MS.
*/
import { Kysely, KyselyPlugin, sql } from 'kysely';
import { appendFileSync, writeFileSync } from 'node:fs';
import { DB } from 'src/schema/index.js';
import { getKyselyConfig } from 'src/utils/database.js';
import { SyncTestContext } from 'test/medium.factory.js';
import { newSweepContext, seedSweep } from 'test/medium/specs/gallery/space-read-sweep.fixtures.js';
import { sweepReads } from 'test/medium/specs/gallery/space-read-sweep.reads.js';
import { getKyselyDB } from 'test/utils.js';

const REPORT = process.env.SPACE_SWEEP;
const ONLY = new RegExp(process.env.SPACE_SWEEP_ONLY ?? '');
const STATEMENT_LIMIT_MS = 10_000;
/** For a CI runner, where a read takes 2 to 5 times as long as on a recent Mac. */
const READ_LIMIT_MS = 6000;
/**
Reads already slow when the limit was set. Remove an entry once its read is fixed; do not add one for a new read.
The one here turns on the statistics Postgres happens to sample: 4.5 s in one run on CI, 0.05 s in one on a Mac.
*/
const KNOWN_SLOW: Record<string, number> = {
  'album: filter suggestions': 9000,
};
const PLANS = { custom: 'force_custom_plan', generic: 'force_generic_plan' };

type Row = { viewer: string; plan: string; label: string; cell: string | number };

/** Times each statement by its query id; `slowest` is reset per read. */
class StatementTimer implements KyselyPlugin {
  private started = new WeakMap<object, number>();
  slowest = 0;

  transformQuery({ node, queryId }: Parameters<KyselyPlugin['transformQuery']>[0]) {
    this.started.set(queryId, performance.now());
    return node;
  }

  transformResult({ result, queryId }: Parameters<KyselyPlugin['transformResult']>[0]) {
    this.slowest = Math.max(this.slowest, performance.now() - (this.started.get(queryId) ?? performance.now()));
    return Promise.resolve(result);
  }
}

/** Failures first, then the slowest reads. */
const summary = (rows: Row[], broken: string[]) => {
  const slowest = rows
    .filter((row): row is Row & { cell: number } => typeof row.cell === 'number')
    .toSorted((a, b) => b.cell - a.cell)
    .slice(0, 50);
  return [
    `## Space read sweep: ${rows.length} measurements, ${broken.length} failed`,
    '',
    ...broken.map((entry) => `- ${entry}`),
    '',
    '| ms | Viewer | Plan | Read |',
    '|---|---|---|---|',
    ...slowest.map(({ cell, viewer, plan, label }) => `| ${cell} | ${viewer} | ${plan} | ${label} |`),
    '',
  ].join('\n');
};

describe.skipIf(!REPORT)('space read sweep', () => {
  it('times every Space-scoped read', async () => {
    const db = await getKyselyDB();
    const seeding = performance.now();
    const worlds = await seedSweep(db);
    const seeded = Math.round(performance.now() - seeding);
    const { rows } = await sql<{ name: string }>`SELECT current_database() AS name`.execute(db);
    const url = new URL(process.env.IMMICH_TEST_POSTGRES_URL!);
    url.pathname = `/${rows[0].name}`;

    const line = (cells: unknown[]) => appendFileSync(REPORT!, cells.join('\t') + '\n');
    writeFileSync(REPORT!, '');
    line(['space', 'plan', 'read', 'ms', 'slowest statement ms']);
    line(['all', '-', 'seeding', seeded, '']);

    const broken: string[] = [];
    const measurements: Row[] = [];
    for (const [plan, mode] of Object.entries(PLANS)) {
      // Session defaults of this throwaway database; JIT is off on every Gallery server.
      await sql`ALTER DATABASE ${sql.id(rows[0].name)} SET jit = off`.execute(db);
      await sql`ALTER DATABASE ${sql.id(rows[0].name)} SET statement_timeout = ${sql.lit(STATEMENT_LIMIT_MS)}`.execute(
        db,
      );
      await sql`ALTER DATABASE ${sql.id(rows[0].name)} SET plan_cache_mode = ${sql.lit(mode)}`.execute(db);
      const measured = new Kysely<DB>(getKyselyConfig({ connectionType: 'url', url: url.href }));
      const timer = new StatementTimer();
      const ctx = newSweepContext(measured.withPlugin(timer));
      const sync = new SyncTestContext(measured.withPlugin(timer));
      for (const [size, world] of Object.entries(worlds)) {
        for (const [label, read] of Object.entries(sweepReads(ctx, sync, world))) {
          if (!ONLY.test(`${size} ${label}`)) {
            continue;
          }
          const limit = KNOWN_SLOW[label] ?? READ_LIMIT_MS;
          let cell: string | number = 0;
          // A third run only when the second is over the limit: one slow moment of the machine is no finding.
          for (let run = 0; run < 2 || (run === 2 && cell > limit); run++) {
            timer.slowest = 0;
            const start = performance.now();
            try {
              await read();
              cell = Math.round(performance.now() - start);
            } catch (error) {
              const { message } = error as Error;
              const limited = message.includes('statement timeout');
              cell = limited ? `>${STATEMENT_LIMIT_MS}` : `error: ${message}`;
              broken.push(
                `${size} ${plan} ${label}: ${limited ? `a statement over ${STATEMENT_LIMIT_MS} ms` : message}`,
              );
              break;
            }
          }
          if (typeof cell === 'number' && cell > limit) {
            broken.push(`${size} ${plan} ${label}: ${cell} ms, over its limit of ${limit} ms`);
          }
          line([size, plan, label, cell, Math.round(timer.slowest)]);
          measurements.push({ viewer: size, plan, label, cell });
        }
      }
      await measured.destroy();
    }
    writeFileSync(`${REPORT!}.md`, summary(measurements, broken));
    expect(broken).toEqual([]);
  }, 3_600_000);
});
