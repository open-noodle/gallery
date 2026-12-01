// Holds a benchmark against another one, beyond what the machine's own noise explains (spec 9).
//
//   node tools/compare.mjs noise OUT.json RUN.json ...            ten runs of one build
//   node tools/compare.mjs check NOISE.json BASE.json x3 -- NEW.json x3
//
// Each side is the median of its runs, three at least. A scene fails when a number got worse by more than three runs of the
// same build differ from three others. Runs of a locked or covered screen, unfinished runs, and runs that are not of the same
// device, system, library, window and build kind are refused. Simulator numbers are compared with simulator numbers only.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

/** Which way is worse, and differences too small to mean anything. */
export const METRICS = {
  fps: { worse: -1, floor: 0.5 },
  p99: { worse: 1, floor: 0.5 },
  gap: { worse: 1, floor: 2 },
  over33: { worse: 1, floor: 0.2 },
  over16: { worse: 1, floor: 0.5 },
  stalls: { worse: 1, floor: 0 },
  memory: { worse: 1, floor: 5 },
};

const SAME = ['format', 'device', 'os', 'hz', 'simulator', 'build', 'photos', 'width', 'height', 'lowPower'];

export const median = (list) => {
  const a = [...list].sort((x, y) => x - y);
  const m = a.length >> 1;
  return a.length % 2 ? a[m] : (a[m - 1] + a[m]) / 2;
};

/** Why a run cannot be used, or nothing. */
export function unusable(run) {
  if (run.refused) return `refused: ${run.refused}`;
  if (!run.done) return 'not finished';
  if (!run.scenes?.length) return 'no scenes';
  if (run.lowPower) return 'low power mode';
  // On a busy Mac a simulator measures the others. BUSY=1 looks anyway, and says so in the noise it makes.
  if (run.simulator && run.load > run.cores && !process.env.BUSY) return `the Mac was busy (load ${run.load.toFixed(0)} on ${run.cores} processors)`;
  if (run.thermalStart > 0 || run.thermalEnd > 1) return `too warm (${run.thermalStart}, ${run.thermalEnd})`;
  return undefined;
}

export function assertAlike(runs) {
  for (const r of runs) {
    const why = unusable(r);
    if (why) throw new Error(`${r.label || 'a run'} cannot be used: ${why}`);
    for (const k of SAME) {
      if (r[k] !== runs[0][k]) throw new Error(`${r.label} is another ${k}: ${r[k]}, not ${runs[0][k]}`);
    }
  }
}

const scene = (run, name) => run.scenes.find((s) => s.name === name);

/** How far medians of three runs of the same build are apart. */
export function noise(runs) {
  if (runs.length < 10) throw new Error(`ten runs, not ${runs.length}`);
  assertAlike(runs);
  const out = { runs: runs.length, scenes: {} };
  const busiest = Math.max(...runs.map((r) => r.load ?? 0));
  if (busiest > runs[0].cores) out.busy = busiest;
  for (const k of SAME) out[k] = runs[0][k];
  for (const { name } of runs[0].scenes) {
    const rows = runs.map((r) => scene(r, name));
    if (rows.some((r) => !r)) throw new Error(`"${name}" is not in every run`);
    out.scenes[name] = {};
    for (const m of Object.keys(METRICS)) {
      const v = rows.map((r) => r[m]);
      const medians = [];
      for (let a = 0; a < v.length; a++)
        for (let b = a + 1; b < v.length; b++) for (let c = b + 1; c < v.length; c++) medians.push(median([v[a], v[b], v[c]]));
      out.scenes[name][m] = { median: median(v), spread: Math.max(...medians) - Math.min(...medians) };
    }
  }
  return out;
}

export function compare(known, base, next) {
  if (base.length < 3 || next.length < 3) throw new Error('three runs on each side');
  assertAlike([...base, ...next]);
  for (const k of SAME) if (known[k] !== base[0][k]) throw new Error(`the noise is of another ${k}: ${known[k]}, not ${base[0][k]}`);
  const failures = [];
  const rows = [];
  for (const { name } of base[0].scenes) {
    if (!known.scenes[name]) throw new Error(`no noise for "${name}"`);
    const missing = next.some((r) => !scene(r, name));
    if (missing) {
      failures.push(`${name}: not measured`);
      continue;
    }
    for (const [m, { worse, floor }] of Object.entries(METRICS)) {
      const a = median(base.map((r) => scene(r, name)[m]));
      const b = median(next.map((r) => scene(r, name)[m]));
      const allowed = Math.max(floor, known.scenes[name][m].spread);
      const by = (b - a) * worse;
      rows.push({ name, metric: m, base: a, next: b, allowed, worse: by > allowed });
      if (by > allowed) failures.push(`${name}: ${m} ${a.toFixed(1)} to ${b.toFixed(1)}, ${allowed.toFixed(1)} is noise`);
    }
  }
  return { failures, rows };
}

/** The budgets of spec 9. They are about devices. */
export function budgets(run) {
  if (run.simulator) return [];
  const out = [];
  const memory = run.device.startsWith('iPad') ? 450 : 350;
  for (const s of run.scenes) {
    const share = run.hz > 60 ? s.over16 : s.over33;
    if (share >= 1) out.push(`${s.name}: ${share.toFixed(1)}% of frames too late`);
    if (s.gap > 33.5) out.push(`${s.name}: a gap of ${s.gap.toFixed(1)} ms`);
    if (s.stalls > 0) out.push(`${s.name}: ${s.stalls} stalls over 100 ms`);
    if (s.memory > memory) out.push(`${s.name}: ${s.memory} MB`);
  }
  return out;
}

const read = (f) => JSON.parse(readFileSync(f, 'utf8'));

function main([what, ...args]) {
  if (what === 'noise') {
    const n = noise(args.slice(1).map(read));
    writeFileSync(args[0], JSON.stringify(n, undefined, 1) + '\n');
    for (const [name, s] of Object.entries(n.scenes)) {
      console.log(name.padEnd(24), ...Object.entries(s).map(([m, v]) => `${m} ${v.median.toFixed(1)}±${v.spread.toFixed(1)}`));
    }
    return 0;
  }
  if (what === 'check') {
    const cut = args.indexOf('--');
    const { failures } = compare(read(args[0]), args.slice(1, cut).map(read), args.slice(cut + 1).map(read));
    const over = args.slice(cut + 1).flatMap((f) => budgets(read(f)));
    for (const f of [...failures, ...over]) console.log(f);
    console.log(failures.length || over.length ? `${failures.length} worse, ${over.length} over budget` : 'no worse than noise');
    return failures.length || over.length ? 1 : 0;
  }
  console.log('compare.mjs noise OUT RUN... | check NOISE BASE... -- NEW...');
  return 2;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  try {
    process.exitCode = main(process.argv.slice(2));
  } catch (e) {
    console.error(e.message);
    process.exitCode = 2;
  }
}
