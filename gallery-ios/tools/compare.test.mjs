import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import {
  benchNames, budgets, CLASSES, ci, compare, coveredGlobs, digest, IOS, kindOf, loadBudgets, median, noise, parseToml, PSEUDO, scenesOf,
  unusable, watched,
} from './compare.mjs';

const run = (change = {}, scene = {}) => ({
  format: 1, label: 'x', device: 'iPhone18,1', os: '27.0', hz: 60, simulator: true, build: 'release', photos: 200000, width: 402, height: 874,
  lowPower: false, thermalStart: 0, thermalEnd: 0, done: true,
  scenes: [{ name: '1 scroll z2', fps: 60, p99: 16.7, gap: 17, over33: 0, over16: 0, stalls: 0, memory: 100, ...scene }],
  ...change,
});
const ten = Array.from({ length: 10 }, (_, k) => run({}, { gap: 17 + k, memory: 100 + (k % 3) * 4 }));

test('median', () => {
  assert.equal(median([3, 1, 2]), 2);
  assert.equal(median([4, 1, 2, 3]), 2.5);
});

test('noise is how far medians of three are apart', () => {
  const n = noise(ten);
  // The smallest median of three of 17...26 is 18, the largest 25.
  assert.equal(n.scenes['1 scroll z2'].gap.spread, 7);
  assert.equal(n.scenes['1 scroll z2'].fps.spread, 0);
  assert.throws(() => noise(ten.slice(1)), /ten runs/);
});

test('noise passes, more does not', () => {
  const n = noise(ten);
  const base = [run(), run(), run()];
  assert.deepEqual(compare(n, base, [run({}, { gap: 23 }), run({}, { gap: 24 }), run({}, { gap: 90 })]).failures, []);
  assert.equal(compare(n, base, [run({}, { gap: 25 }), run({}, { gap: 25 }), run({}, { gap: 25 })]).failures.length, 1);
  assert.equal(compare(n, base, [run({}, { fps: 59 }), run({}, { fps: 59 }), run({}, { fps: 59 })]).failures.length, 1);
  assert.deepEqual(compare(n, base, [run({}, { fps: 70 }), run({}, { fps: 70 }), run({}, { fps: 70 })]).failures, [], 'better');
  assert.equal(compare(n, base, [run({}, { stalls: 1 }), run({}, { stalls: 1 }), run({}, { stalls: 0 })]).failures.length, 1);
});

test('one bad run of three is not a regression, and one good one does not hide one', () => {
  const n = noise(ten);
  const base = [run(), run(), run()];
  assert.deepEqual(compare(n, base, [run(), run(), run({}, { p99: 200 })]).failures, []);
  assert.equal(compare(n, base, [run(), run({}, { p99: 200 }), run({}, { p99: 200 })]).failures.length, 1);
});

test('what cannot be compared is refused', () => {
  const n = noise(ten);
  const base = [run(), run(), run()];
  const bad = (c) => () => compare(n, base, [run(), run(), run(c)]);
  assert.throws(bad({ refused: 'the device is locked' }), /locked/);
  assert.throws(bad({ refused: '1 scroll z2: the app is not in front' }), /not in front/);
  assert.throws(bad({ done: false }), /not finished/);
  assert.throws(bad({ scenes: [] }), /no scenes/);
  assert.throws(bad({ os: '27.1' }), /another os/);
  assert.throws(bad({ simulator: false }), /another simulator/);
  assert.throws(bad({ build: 'debug' }), /another build/);
  assert.throws(bad({ width: 834 }), /another width/);
  assert.throws(bad({ lowPower: true }), /low power/);
  assert.throws(bad({ thermalEnd: 2 }), /warm/);
  assert.throws(bad({ load: 60, cores: 18 }), /busy/);
  assert.equal(unusable(run({ load: 60, cores: 18, simulator: false })), undefined);
  assert.throws(() => compare(n, base.slice(1), base), /three runs/);
  assert.throws(() => compare({ ...n, device: 'iPad' }, base, base), /noise is of another device/);
  assert.equal(unusable(run()), undefined);
});

test('a scene that is gone is a failure', () => {
  const n = noise(ten);
  const other = { name: '1 fling z2', fps: 60, p99: 1, gap: 1, over33: 0, over16: 0, stalls: 0, memory: 1 };
  const without = run({ scenes: [other] });
  assert.deepEqual(compare(n, [run(), run(), run()], [run(), run(), without]).failures, ['1 scroll z2: not measured']);
});

test('budgets are about devices', () => {
  assert.deepEqual(budgets(run({}, { gap: 500, stalls: 3 })), []);
  assert.equal(budgets(run({ simulator: false }, { gap: 50, stalls: 3, memory: 900, over33: 2 })).length, 4);
  assert.equal(budgets(run({ simulator: false, hz: 120 }, { over16: 2 })).length, 1);
  assert.deepEqual(budgets(run({ simulator: false }, {})), []);
});

test('the peak in front is the device class own, for every scene and the whole run', () => {
  const phone = run({ simulator: false, peak: 349 }, { peak: 349 });
  assert.deepEqual(budgets(phone), []);
  assert.deepEqual(budgets({ ...phone, peak: 351 }), ['(whole run): 351 MB at most']);
  assert.deepEqual(budgets(run({ simulator: false }, { peak: 400 })), ['1 scroll z2: 400 MB at most']);
  assert.deepEqual(budgets(run({ simulator: false, device: 'iPad16,1' }, { peak: 400 })), [], 'an iPad has 450');
  // The start has no number until Flutter's is measured (section 9): it is held to the baseline only.
  assert.deepEqual(budgets(run({ simulator: false, start: { frame: 300, photos: 9000, sharp: 9500 } })), []);
  assert.deepEqual(budgets(run({ simulator: false }, { name: '1 somersault' })), ['1 somersault: no kind in budgets.toml']);
});

test('the start and the whole run are compared as scenes of their own', () => {
  const at = (photos, peak) => run({ start: { frame: 100, photos, sharp: photos + 100 }, peak });
  const ten = Array.from({ length: 10 }, (_, k) => at(800 + k * 10, 300 + (k % 2)));
  const n = noise(ten);
  assert.deepEqual(Object.keys(n.scenes), ['1 scroll z2', 'start photos', 'start sharp', '(whole run)']);
  assert.deepEqual(scenesOf(ten[0]).map((s) => s.name), Object.keys(n.scenes));
  const base = [at(800, 300), at(810, 300), at(820, 300)];
  assert.deepEqual(compare(n, base, [at(860, 305), at(860, 305), at(860, 305)], loadBudgets()).failures, []);
  assert.deepEqual(compare(n, base, [at(1500, 300), at(1500, 300), at(900, 300)], loadBudgets()).failures, [
    'start photos: wait 810.0 to 1500.0, 70.0 is noise',
    'start sharp: wait 910.0 to 1600.0, 70.0 is noise',
  ]);
  assert.equal(compare(n, base, [at(810, 340), at(810, 340), at(810, 340)], loadBudgets()).failures.length, 1);
});

test('budgets.toml reads as the gate does', () => {
  const b = parseToml('# x\n[a."b c"]\nn = 2 # two\ns = "x # y"\nl = [\n  "p", # one\n  "q",\n]\n[[ci.covered]]\npaths = ["A/**"]\nscenes = []\n[[ci.covered]]\npaths = []\nscenes = ["s"]\n');
  assert.deepEqual(b, { a: { 'b c': { n: 2, s: 'x # y', l: ['p', 'q'] } }, ci: { covered: [{ paths: ['A/**'], scenes: [] }, { paths: [], scenes: ['s'] }] } });
  assert.throws(() => parseToml('a = nothing'), /cannot read/);
});

test('every scene the bench has is of a kind, and every scene budgets.toml asks for is one it has', () => {
  const limits = loadBudgets();
  const names = benchNames();
  assert.ok(names.length > 20);
  assert.equal(new Set(names).size, names.length);
  for (const name of [...names, ...PSEUDO]) assert.ok(kindOf(`2 ${name}`, limits), `${name} has no kind`);
  for (const entry of limits.ci.covered) {
    assert.ok(entry.scenes.length && entry.paths.length);
    for (const s of entry.scenes) assert.ok(names.includes(s) || PSEUDO.includes(s), `budgets.toml asks for "${s}", which the bench does not have`);
  }
  assert.throws(() => benchNames('no list here'), /no Bench.names/);
});

test('which paths need results', () => {
  const globs = coveredGlobs(loadBudgets());
  for (const [path, covered] of [
    ['Sources/UITimeline/GridView.swift', true], ['Sources/UITimeline/Deep/A.swift', true], ['Sources/FeatureViewer/ViewerController.swift', true],
    ['Bench/App/Bench.swift', true], ['Bench/App/BenchShell.swift', true], ['Sources/FeatureSearch/SearchSessionModel.swift', true],
    ['Sources/CoreSync/SyncEngine.swift', false],
    ['Tests/UITimelineTests/A.swift', false], ['Sources/UITimelineX/A.swift', false],
  ]) assert.equal(watched(path, globs), covered, path);
});

test('ci: what changes covered code needs results, until there is a device baseline nothing is asked', () => {
  const root = mkdtempSync(join(tmpdir(), 'compare-ci-'));
  const ios = join(root, 'gallery-ios');
  const git = (...a) => execFileSync('git', a, { cwd: root, encoding: 'utf8' });
  const put = (path, text) => {
    mkdirSync(dirname(join(ios, path)), { recursive: true });
    writeFileSync(join(ios, path), text);
  };
  const budgetsText = (baseline) => readFileSync(join(IOS, 'Bench', 'budgets.toml'), 'utf8').replace('baseline = ""', `baseline = "${baseline}"`);
  git('init', '-q', '-b', 'main');
  git('config', 'user.email', 'a@b.c');
  git('config', 'user.name', 'a');
  put('Bench/budgets.toml', budgetsText(''));
  put('Sources/UITimeline/A.swift', 'a');
  put('Sources/CoreSync/A.swift', 'a');
  git('add', '.');
  git('commit', '-qm', 'base');
  const said = [];
  const log = (t) => said.push(t);
  put('Sources/CoreSync/A.swift', 'b');
  git('commit', '-qam', 'sync');
  assert.equal(ci('main~1', 'HEAD', log, ios), 0);
  assert.match(said.join('\n'), /no results needed/);
  put('Sources/UITimeline/A.swift', 'b');
  git('commit', '-qam', 'grid');
  said.length = 0;
  assert.equal(ci('main~2', 'HEAD', log, ios), 0, 'no baseline yet');
  assert.match(said.join('\n'), /No device baseline yet.*28 scenes/);
  // Once there is one, the branch has to bring results of what it changed.
  git('checkout', '-q', '-b', 'later');
  put('Bench/budgets.toml', budgetsText('base'));
  git('commit', '-qam', 'baseline');
  put('Sources/UITimeline/A.swift', 'c');
  git('commit', '-qam', 'grid again');
  said.length = 0;
  assert.equal(ci('HEAD~1', 'HEAD', log, ios), 1);
  assert.match(said.join('\n'), /no committed device results/);
  // Results of other sources do not count.
  const device = (c, n, sources) => put(`Bench/results/new/${c}/run-${n}.json`, JSON.stringify(run({ simulator: false, label: `run-${n}`, sources, device: c === 'ipad' ? 'iPad16,1' : 'iPhone18,2' })));
  for (const c of CLASSES) for (const n of [1, 2, 3]) device(c, n, 'stale');
  git('add', '.');
  git('commit', '-qm', 'results');
  said.length = 0;
  assert.equal(ci('HEAD~2', 'HEAD', log, ios), 1);
  assert.match(said.join('\n'), /new does not count: run-\d measured other sources/);
  // Of the code as it is: held to the budgets and asked for every covered scene.
  const now = digest('HEAD', coveredGlobs(parseToml(budgetsText('base'))), ios);
  for (const c of CLASSES) for (const n of [1, 2, 3]) device(c, n, now);
  git('add', '.');
  git('commit', '-qm', 'results again');
  said.length = 0;
  assert.equal(ci('HEAD~3', 'HEAD', log, ios), 1);
  assert.match(said.join('\n'), /FAIL new iphone: fling z2 missing, and changed code needs it/);
  assert.doesNotMatch(said.join('\n'), /rest viewer/, 'the viewer was not changed');
  rmSync(root, { recursive: true, force: true });
});
