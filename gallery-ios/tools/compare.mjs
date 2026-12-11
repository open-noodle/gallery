// Holds a benchmark against another one, beyond what the machine's own noise explains, and against the budgets of spec 9
// (Bench/budgets.toml).
//
//   node tools/compare.mjs noise OUT.json RUN.json ...            ten runs of one build
//   node tools/compare.mjs check NOISE.json BASE.json x3 -- NEW.json x3
//   node tools/compare.mjs budgets RUN.json ...                    each run against the budgets alone
//   node tools/compare.mjs ci --base REF [--head REF]              what CI runs: a branch that changes code a scene covers has
//                                                                  results of that code from both devices, and they pass
//   node tools/compare.mjs digest [REF]                            what the covered code holds, written into each device run
//
// Each side is the median of its runs, three at least. A scene fails when a number got worse by more than three runs of the
// same build differ from three others. Runs of a locked or covered screen, unfinished runs, and runs that are not of the same
// device, system, library, window and build kind are refused. Simulator numbers are compared with simulator numbers only, and
// never with the budgets.
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
export const IOS = join(HERE, '..');
export const BUDGETS = join(IOS, 'Bench', 'budgets.toml');
export const CLASSES = ['iphone', 'ipad'];

/** Which way is worse. Floors are in budgets.toml; these are what a test without one uses. */
export const METRICS = {
  fps: { worse: -1, floor: 0.5 },
  p99: { worse: 1, floor: 0.5 },
  gap: { worse: 1, floor: 2 },
  over33: { worse: 1, floor: 0.2 },
  over16: { worse: 1, floor: 0.5 },
  stalls: { worse: 1, floor: 0 },
  memory: { worse: 1, floor: 5 },
  peak: { worse: 1, floor: 5 },
  wait: { worse: 1, floor: 50 },
};

const SAME = ['format', 'device', 'os', 'hz', 'simulator', 'build', 'photos', 'width', 'height', 'lowPower'];

// ---- budgets.toml ------------------------------------------------------------------------------------------------------

/** The part of TOML budgets.toml uses: tables, arrays of tables, numbers, strings, booleans and arrays of those. */
export function parseToml(text) {
  const root = {};
  let table = root;
  const lines = text.split('\n');
  const strip = (line) => {
    let inString = false;
    for (let i = 0; i < line.length; i++) {
      if (line[i] === '"' && line[i - 1] !== '\\') inString = !inString;
      if (line[i] === '#' && !inString) return line.slice(0, i);
    }
    return line;
  };
  const keys = (path) => [...path.matchAll(/"([^"]*)"|([^.\s]+)/g)].map((m) => m[1] ?? m[2]);
  const value = (v, at) => {
    v = v.trim();
    if (v.startsWith('"')) return JSON.parse(v);
    if (v === 'true' || v === 'false') return v === 'true';
    if (v.startsWith('[')) {
      const inner = v.slice(1, -1).trim();
      if (!inner) return [];
      return [...inner.matchAll(/"(?:[^"\\]|\\.)*"|[^,\s][^,]*/g)].map((m) => value(m[0], at));
    }
    const n = Number(v);
    if (v === '' || Number.isNaN(n)) throw new Error(`budgets.toml line ${at}: cannot read ${v}`);
    return n;
  };
  for (let i = 0; i < lines.length; i++) {
    let line = strip(lines[i]).trim();
    if (!line) continue;
    const many = line.match(/^\[\[(.+)\]\]$/);
    const one = !many && line.match(/^\[(.+)\]$/);
    if (many || one) {
      const path = keys((many ?? one)[1]);
      let at = root;
      for (const k of path.slice(0, -1)) at = at[k] ??= {};
      const last = path.at(-1);
      if (many) {
        at[last] ??= [];
        at[last].push((table = {}));
      } else table = at[last] ??= {};
      continue;
    }
    const eq = line.indexOf('=');
    if (eq < 0) throw new Error(`budgets.toml line ${i + 1}: ${line}`);
    const key = keys(line.slice(0, eq).trim())[0];
    let rest = line.slice(eq + 1).trim();
    const start = i + 1;
    // An array goes on until its brackets close.
    while (rest.startsWith('[') && (rest.match(/\[/g) ?? []).length > (rest.match(/\]/g) ?? []).length) {
      if (++i >= lines.length) throw new Error(`budgets.toml line ${start}: an array that does not end`);
      rest += ' ' + strip(lines[i]).trim();
    }
    table[key] = value(rest.replace(/,\s*\]$/, ']'), start);
  }
  return root;
}

export const loadBudgets = (path = BUDGETS) => parseToml(readFileSync(path, 'utf8'));

/** The kind of a scene, by its name without the pass ("2 scroll z2" is "scroll z2"). */
export function kindOf(name, limits) {
  const bare = name.replace(/^\d+ /, '');
  for (const [kind, k] of Object.entries(limits.kinds ?? {})) {
    if ((k.match ?? []).some((m) => bare.startsWith(m))) return kind;
  }
  return undefined;
}

/** The scenes of Bench.names in Bench/App/Bench.swift. */
export function benchNames(source = readFileSync(join(IOS, 'Bench', 'App', 'Bench.swift'), 'utf8')) {
  const list = source.match(/static let names = \[([\s\S]*?)\]/);
  if (!list) throw new Error('Bench.swift has no Bench.names');
  return [...list[1].matchAll(/"([^"]+)"/g)].map((m) => m[1]);
}

/** What a run measured besides its scenes, as scenes: when the photos came, and its footprint at most. */
export const PSEUDO = ['start photos', 'start sharp', '(whole run)'];

// ---- runs --------------------------------------------------------------------------------------------------------------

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

/** Its scenes, and the start and the whole run's peak as scenes of their own. */
export function scenesOf(run) {
  const out = [...run.scenes];
  if (run.start?.photos > 0) out.push({ name: 'start photos', wait: run.start.photos });
  if (run.start?.sharp > 0) out.push({ name: 'start sharp', wait: run.start.sharp });
  if (run.peak > 0) out.push({ name: '(whole run)', peak: run.peak });
  return out;
}

const scene = (run, name) => scenesOf(run).find((s) => s.name === name);
const measured = (row) => Object.keys(METRICS).filter((m) => typeof row[m] === 'number');

/** How far medians of three runs of the same build are apart. */
export function noise(runs) {
  if (runs.length < 10) throw new Error(`ten runs, not ${runs.length}`);
  assertAlike(runs);
  const out = { runs: runs.length, scenes: {} };
  const busiest = Math.max(...runs.map((r) => r.load ?? 0));
  if (busiest > runs[0].cores) out.busy = busiest;
  for (const k of SAME) out[k] = runs[0][k];
  for (const { name } of scenesOf(runs[0])) {
    const rows = runs.map((r) => scene(r, name));
    if (rows.some((r) => !r)) throw new Error(`"${name}" is not in every run`);
    out.scenes[name] = {};
    for (const m of measured(rows[0])) {
      const v = rows.map((r) => r[m]);
      const medians = [];
      for (let a = 0; a < v.length; a++)
        for (let b = a + 1; b < v.length; b++) for (let c = b + 1; c < v.length; c++) medians.push(median([v[a], v[b], v[c]]));
      out.scenes[name][m] = { median: median(v), spread: Math.max(...medians) - Math.min(...medians) };
    }
  }
  return out;
}

export function compare(known, base, next, limits = {}) {
  if (base.length < 3 || next.length < 3) throw new Error('three runs on each side');
  assertAlike([...base, ...next]);
  for (const k of SAME) if (known[k] !== base[0][k]) throw new Error(`the noise is of another ${k}: ${known[k]}, not ${base[0][k]}`);
  const failures = [];
  const rows = [];
  for (const { name } of scenesOf(base[0])) {
    if (!known.scenes[name]) throw new Error(`no noise for "${name}"`);
    const missing = next.some((r) => !scene(r, name));
    if (missing) {
      failures.push(`${name}: not measured`);
      continue;
    }
    for (const m of measured(scene(base[0], name))) {
      const { worse, floor } = METRICS[m];
      const a = median(base.map((r) => scene(r, name)[m]));
      const b = median(next.map((r) => scene(r, name)[m]));
      const allowed = Math.max(limits.floors?.[m] ?? floor, known.scenes[name][m]?.spread ?? 0);
      const by = (b - a) * worse;
      rows.push({ name, metric: m, base: a, next: b, allowed, worse: by > allowed });
      if (by > allowed) failures.push(`${name}: ${m} ${a.toFixed(1)} to ${b.toFixed(1)}, ${allowed.toFixed(1)} is noise`);
    }
  }
  return { failures, rows };
}

export const classOf = (run) => (run.device.startsWith('iPad') ? 'ipad' : 'iphone');

/** The budgets of spec 9 (budgets.toml). They are about devices: a simulator's run has none. */
export function budgets(run, limits = loadBudgets()) {
  if (run.simulator) return [];
  const out = [];
  const own = limits[classOf(run)] ?? {};
  for (const s of scenesOf(run)) {
    const kind = kindOf(s.name, limits);
    if (!kind) {
      out.push(`${s.name}: no kind in budgets.toml`);
      continue;
    }
    const k = limits.kinds[kind];
    const share = run.hz > 60 ? s.over16 : s.over33;
    if (k.over !== undefined && share !== undefined && share >= k.over) out.push(`${s.name}: ${share.toFixed(1)}% of frames too late`);
    if (k.gap !== undefined && s.gap !== undefined && Math.round(s.gap) > k.gap) out.push(`${s.name}: a gap of ${s.gap.toFixed(1)} ms`);
    if (k.stalls !== undefined && s.stalls > k.stalls) out.push(`${s.name}: ${s.stalls} stalls over 100 ms`);
    if (k.wait !== undefined && s.wait > k.wait) out.push(`${s.name}: ${s.wait.toFixed(0)} ms`);
    const peak = s.peak ?? s.memory;
    if (own.peak !== undefined && peak > own.peak) out.push(`${s.name}: ${peak} MB at most`);
  }
  return out;
}

// ---- CI ----------------------------------------------------------------------------------------------------------------

const git = (args, cwd = IOS) => execFileSync('git', args, { cwd, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] });

/** `path` from gallery-ios; `**` is any depth, `*` any name. */
export function watched(path, globs) {
  return globs.some((g) => new RegExp('^' + g.replace(/[.+^${}()|[\]\\]/g, '\\$&').replace(/\*\*/g, '\0').replace(/\*/g, '[^/]*').replace(/\0/g, '.*') + '$').test(path));
}

export const coveredGlobs = (...configs) => [...new Set(configs.flatMap((c) => (c?.ci?.covered ?? []).flatMap((e) => e.paths)))];

/** What the watched files hold at `ref`. Unlike a commit id it survives a rebase. */
export function digest(ref = 'HEAD', globs = coveredGlobs(loadBudgets()), ios = IOS) {
  const h = createHash('sha256');
  for (const line of git(['ls-tree', '-r', '-z', ref, '--', '.'], ios).split('\0')) {
    if (!line) continue;
    const path = line.split('\t')[1];
    if (watched(path, globs)) h.update(line + '\0');
  }
  return h.digest('hex').slice(0, 16);
}

function baseBudgets(fork, ios) {
  try {
    return parseToml(git(['show', `${fork}:./Bench/budgets.toml`], ios));
  } catch {
    return {};
  }
}

/** {class: [runs]} of a tag, from Bench/results/TAG/CLASS/*.json. */
export function readTag(tag, results = join(IOS, 'Bench', 'results')) {
  const out = {};
  for (const c of CLASSES) {
    const dir = join(results, tag, c);
    if (!existsSync(dir)) continue;
    out[c] = readdirSync(dir).filter((f) => f.endsWith('.json') && f !== 'noise.json').map((f) => JSON.parse(readFileSync(join(dir, f), 'utf8')));
  }
  return out;
}

export function ci(base, head = 'HEAD', log = console.log, ios = IOS) {
  const limits = loadBudgets(join(ios, 'Bench', 'budgets.toml'));
  const fork = git(['merge-base', base, head], ios).trim();
  const before = baseBudgets(fork, ios);
  const entries = [...(limits.ci?.covered ?? []), ...(before.ci?.covered ?? [])];
  for (const e of entries) if (!e.scenes?.length) throw new Error(`budgets.toml: ${e.paths.join(', ')} is covered by no scene`);
  // What the base covers stays covered: a branch does not take its own paths off the list.
  const globs = coveredGlobs(limits, before);
  const top = git(['rev-parse', '--show-prefix'], ios).trim();
  const changed = git(['diff', '--name-only', '-z', fork, head, '--', '.'], ios).split('\0').filter(Boolean).map((p) => p.slice(top.length));
  const touched = changed.filter((p) => watched(p, globs));
  if (!touched.length) {
    log('No code that a benchmark scene covers changed: no results needed.');
    return 0;
  }
  const wanted = [...new Set(entries.filter((e) => touched.some((p) => watched(p, e.paths))).flatMap((e) => e.scenes))];
  log(`Changed:\n  ${touched.slice(0, 8).join('\n  ')}${touched.length > 8 ? '\n  and more' : ''}`);
  const baseline = before.gate?.baseline || limits.gate?.baseline;
  if (!baseline) {
    log(`No device baseline yet (Bench/README.md, "Gate"): results from both devices with ${wanted.length} scenes would be asked for. Passes.`);
    return 0;
  }
  const failures = [];
  const results = join(ios, 'Bench', 'results');
  const now = digest(head, globs, ios);
  const tags = [...new Set(changed.filter((p) => p.startsWith('Bench/results/') && p.endsWith('.json')).map((p) => p.split('/')[2]))];
  const old = readTag(baseline, results);
  let counted = 0;
  for (const tag of tags.filter((t) => t !== baseline)) {
    const found = readTag(tag, results);
    const runs = Object.values(found).flat();
    const why = (r) =>
      r.simulator ? 'is a simulator run' : r.dirty ? 'measured uncommitted changes' : r.only ? 'ran only some scenes' : r.sources !== now ? 'measured other sources' : undefined;
    const other = runs.find(why);
    if (other) {
      log(`${tag} does not count: ${other.label} ${why(other)}`);
      continue;
    }
    counted++;
    for (const c of CLASSES) {
      const runs = found[c] ?? [];
      if (runs.length < 3) {
        failures.push(`${tag}: ${runs.length} runs from an ${c}, the gate takes the median of three`);
        continue;
      }
      for (const r of runs) failures.push(...budgets(r, limits).map((f) => `${tag} ${c} ${r.label}: ${f}`));
      const names = new Set(runs.flatMap((r) => scenesOf(r).map((s) => s.name.replace(/^\d+ /, ''))));
      for (const s of wanted) if (!names.has(s)) failures.push(`${tag} ${c}: ${s} missing, and changed code needs it`);
      const noiseFile = join(ios, 'Bench', 'noise', `${c}.json`);
      if (!old[c]?.length || !existsSync(noiseFile)) {
        failures.push(`${tag} ${c}: no baseline runs or no noise for an ${c}`);
        continue;
      }
      failures.push(...compare(JSON.parse(readFileSync(noiseFile, 'utf8')), old[c], runs, limits).failures.map((f) => `${tag} ${c}: ${f}`));
    }
  }
  if (!counted) failures.push('no committed device results of the code as it is now. Run tools/bench-device.sh on each device after the last change and commit the results.');
  for (const f of failures) log(`FAIL ${f}`);
  log(failures.length ? 'FAIL' : 'PASS');
  return failures.length ? 1 : 0;
}

// ---- commands ----------------------------------------------------------------------------------------------------------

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
    const limits = loadBudgets();
    const { failures } = compare(read(args[0]), args.slice(1, cut).map(read), args.slice(cut + 1).map(read), limits);
    const over = args.slice(cut + 1).flatMap((f) => budgets(read(f), limits));
    for (const f of [...failures, ...over]) console.log(f);
    console.log(failures.length || over.length ? `${failures.length} worse, ${over.length} over budget` : 'no worse than noise');
    return failures.length || over.length ? 1 : 0;
  }
  if (what === 'budgets') {
    const limits = loadBudgets();
    let failed = 0;
    for (const f of args) {
      const run = read(f);
      const why = unusable(run);
      const over = budgets(run, limits);
      console.log(`${relative(process.cwd(), f)}: ${why ?? (run.simulator ? 'a simulator: no budgets' : over.length ? over.join('; ') : 'within budget')}`);
      if (why || over.length) failed++;
    }
    return failed ? 1 : 0;
  }
  if (what === 'ci') {
    const at = (flag) => (args.includes(flag) ? args[args.indexOf(flag) + 1] : undefined);
    if (!at('--base')) throw new Error('ci --base REF');
    return ci(at('--base'), at('--head') ?? 'HEAD');
  }
  if (what === 'digest') {
    console.log(digest(args[0] ?? 'HEAD'));
    return 0;
  }
  console.log('compare.mjs noise OUT RUN... | check NOISE BASE... -- NEW... | budgets RUN... | ci --base REF | digest [REF]');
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
