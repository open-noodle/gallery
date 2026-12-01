import assert from 'node:assert/strict';
import { test } from 'node:test';
import { budgets, compare, median, noise, unusable } from './compare.mjs';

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
