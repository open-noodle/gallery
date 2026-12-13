import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { test } from 'node:test';
import {
  buildLedger,
  caseRows,
  checkLedger,
  classifyFile,
  globToRegExp,
  hashText,
  swiftTypes,
  mergeRows,
  parseCsv,
  run,
  scanDartTests,
  toCsv,
} from './ledger.mjs';

// ---- scanner

test('given nested groups, when scanned, then each case carries its full group path', () => {
  const src = `
    void main() {
      group('outer', () {
        group('inner', () {
          test('does a thing', () { expect(1, 1); });
        });
        testWidgets("shows it", (tester) async {});
      });
      test('top level', () {});
    }`;
  const cases = scanDartTests(src);
  assert.deepEqual(
    cases.map((c) => [c.groupPath.join('|'), c.name]),
    [['outer|inner', 'does a thing'], ['outer', 'shows it'], ['', 'top level']],
  );
});

test('given an interpolated or loop-generated name, when scanned, then the template is kept and flagged generated', () => {
  const src = `void main() { for (final m in modes) { test('sorts by $m and \${m.name}', () {}); } }`;
  const [c] = scanDartTests(src);
  assert.equal(c.name, 'sorts by $m and ${m.name}');
  assert.equal(c.generated, true);
});

test('given adjacent, plus-joined, raw, triple-quoted and variable names, when scanned, then each reads as written', () => {
  const src = `
    void main() {
      test('first '
          'second', () {});
      test('a' + 'b', () {});
      test(r'raw $x', () {});
      test('''multi
line''', () {});
      test(someName, () {});
    }`;
  assert.deepEqual(
    scanDartTests(src).map((c) => c.name),
    ['first second', 'ab', 'raw $x', 'multi\nline', '<someName>'],
  );
});

test('given test( inside comments and strings, when scanned, then it is not a case', () => {
  const src = `
    // test('commented', () {});
    /* group('block /* nested */ still comment', () {}); */
    void main() {
      final s = "test('in a string', () {})";
      test('real', () { final t = 'test(\\'inner\\', () {})'; });
    }`;
  assert.deepEqual(scanDartTests(src).map((c) => c.name), ['real']);
});

test('given a helper that declares test(String name, ...), when scanned, then the declaration is not a case', () => {
  const src = `void test(String name, void Function() body) {}\nvoid main() { test('x', () {}); }`;
  assert.deepEqual(scanDartTests(src).map((c) => c.name), ['x']);
});

test('given a method named .test( on an object, when scanned, then it is not a case', () => {
  assert.deepEqual(scanDartTests(`void main() { suite.test('nope', () {}); }`), []);
});

test('given an edited test body, when rescanned, then only that case hash changes', () => {
  const a = scanDartTests(`void main() { test('one', () { expect(1, 1); }); test('two', () { expect(2, 2); }); }`);
  const b = scanDartTests(`void main() { test('one', () { expect(1, 1); }); test('two', () { expect(2, 3); }); }`);
  assert.equal(a[0].hash, b[0].hash);
  assert.notEqual(a[1].hash, b[1].hash);
});

test('given the same name twice in a group, when keyed, then one row counts both', () => {
  const rows = caseRows('f_test.dart', scanDartTests(`void main() { group('g', () { test('same', () {}); test('same', () { }); }); }`));
  assert.equal(rows.length, 1);
  assert.equal(rows[0].key, 'f_test.dart > g > same');
  assert.equal(rows[0].count, 2);
});

test('given more distinct cases in one group than the limit, when keyed, then they collapse to one row', () => {
  const body = Array.from({ length: 6 }, (_, i) => `test('c${i}', () {});`).join('\n');
  const rows = caseRows('f_test.dart', scanDartTests(`void main() { group('big', () { ${body} }); }`), 5);
  assert.deepEqual(rows.map((r) => [r.key, r.count]), [['f_test.dart > big > <6 cases>', 6]]);
});

// ---- classification and csv

test('globs: ** crosses directories, * does not', () => {
  assert.ok(globToRegExp('mobile/test/**/x_test.dart').test('mobile/test/a/b/x_test.dart'));
  assert.ok(globToRegExp('mobile/test/**/x_test.dart').test('mobile/test/x_test.dart'));
  assert.ok(!globToRegExp('mobile/test/*_test.dart').test('mobile/test/a/x_test.dart'));
});

test('classifyFile: path rule beats content; widgets, databases and mocks are told apart', () => {
  const config = { classRules: [{ match: 'mobile/integration_test/**', class: 'integration' }], defaultClass: 'pure' };
  assert.equal(classifyFile('mobile/integration_test/a_test.dart', 'testWidgets(', config), 'integration');
  assert.equal(classifyFile('mobile/test/a_test.dart', 'testWidgets(', config), 'widget');
  assert.equal(classifyFile('mobile/test/a_test.dart', 'MediumRepositoryContext', config), 'database');
  assert.equal(classifyFile('mobile/test/a_test.dart', "import 'package:mocktail/mocktail.dart';", config), 'service');
  assert.equal(classifyFile('mobile/test/a_test.dart', 'void main() {}', config), 'pure');
});

test('csv round-trips commas, quotes and newlines', () => {
  const rows = [{ a: 'x, "y"', b: 'line\nbreak' }];
  assert.deepEqual(parseCsv(toCsv(['a', 'b'], rows)), rows);
});

// ---- merge

const merge = (existing, scanned, defaults = { slice: '6', status: 'todo', reason: '' }) =>
  mergeRows({ existing, scanned, idColumn: 'path', generatedColumns: ['hash'], defaultsOf: () => defaults });

test('given a new file, when merged, then it is todo with the mapped slice', () => {
  const [r] = merge([], [{ path: 'a', hash: 'h1' }]);
  assert.deepEqual([r.status, r.slice, r.note], ['todo', '6', '']);
});

test('given a new file that is obviously n/a, when merged, then it arrives na with its reason', () => {
  const [r] = merge([], [{ path: 'a', hash: 'h1' }], { slice: '6', status: 'na', reason: 'Drift migrations' });
  assert.deepEqual([r.status, r.reason], ['na', 'Drift migrations']);
});

test('given hand-edited columns, when the file is unchanged, then they survive a rewrite', () => {
  const existing = [{ path: 'a', hash: 'h1', slice: '9', status: 'ported', reason: '', note: 'in Swift' }];
  const [r] = merge(existing, [{ path: 'a', hash: 'h1' }]);
  assert.deepEqual([r.slice, r.status, r.note], ['9', 'ported', 'in Swift']);
});

test('given a ported, fixture or changed row, when the hash changes, then it flips to todo with a note', () => {
  for (const status of ['ported', 'fixture', 'changed']) {
    const [r] = merge([{ path: 'a', hash: 'h1', slice: '9', status, reason: 'why', note: '' }], [{ path: 'a', hash: 'h2' }]);
    assert.deepEqual([r.status, r.note, r.hash], ['todo', 'changed upstream', 'h2'], status);
  }
});

test('given an na or todo row, when the hash changes, then the status stays', () => {
  for (const status of ['na', 'todo']) {
    const [r] = merge([{ path: 'a', hash: 'h1', slice: '9', status, reason: 'x', note: '' }], [{ path: 'a', hash: 'h2' }]);
    assert.equal(r.status, status);
  }
});

test('given a row whose file is gone, when merged, then it is marked removed and kept', () => {
  const [r] = merge([{ path: 'gone', hash: 'h1', slice: '9', status: 'ported', reason: '', note: '' }], []);
  assert.deepEqual([r.path, r.status, r.note], ['gone', 'removed', 'removed upstream']);
});

test('given a removed row whose file comes back, when merged, then it is todo again', () => {
  const [r] = merge([{ path: 'a', hash: 'h1', slice: '9', status: 'removed', reason: '', note: '' }], [{ path: 'a', hash: 'h1' }]);
  assert.deepEqual([r.status, r.note], ['todo', 'back after removal']);
});

// ---- gates

const row = (over) => ({ path: 'p', key: 'k', hash: 'h', slice: '6', status: 'todo', reason: '', note: '', ...over });

test('given a todo in slice 6, when checked for slice 6, then it fails; other slices do not', () => {
  const ledger = { files: [row({ slice: '6' }), row({ path: 'q', slice: '7' })], cases: [] };
  assert.deepEqual(checkLedger(ledger, { slice: 6 }), ['p: still todo']);
  assert.deepEqual(checkLedger(ledger, { slice: 8 }), []);
});

test('given changed or na without a reason, when checked for its slice, then it fails', () => {
  const ledger = { files: [row({ status: 'changed' }), row({ path: 'q', status: 'na', reason: ' ' }), row({ path: 'r', status: 'na', reason: 'ok' })], cases: [] };
  assert.deepEqual(checkLedger(ledger, { slice: 6 }), ['p: status changed needs a reason', 'q: status na needs a reason']);
});

test('given a todo case, when checked for its slice, then the case row fails the gate', () => {
  const ledger = { files: [], cases: [row({ key: 'f > g > n', slice: '6' })] };
  assert.deepEqual(checkLedger(ledger, { slice: 6 }), ['f > g > n: still todo']);
});

test('given any todo anywhere, when checked for milestone 3, then it fails; removed rows do not', () => {
  assert.equal(checkLedger({ files: [row({ slice: '39' })], cases: [] }, { milestone: 3 }).length, 1);
  assert.deepEqual(checkLedger({ files: [row({ status: 'removed' })], cases: [] }, { milestone: 3 }), []);
});

test('given an unknown status, when checked, then it fails', () => {
  assert.deepEqual(checkLedger({ files: [row({ status: 'done' })], cases: [] }, {}), ['p: unknown status "done"']);
});

test('given a fixture row with no swift_test in its note, when the gate knows the Swift tests, then it fails', () => {
  const ledger = { files: [row({ status: 'fixture', slice: '13', note: 'Dart exporter in native_fixtures' })], cases: [] };
  assert.deepEqual(checkLedger(ledger, { slice: 4, swiftTests: new Set(['XTest']) }), ['p: status fixture needs "swift_test: TypeName" in its note']);
});

test('given a fixture row naming a class that does not exist, when checked, then the failure names the class', () => {
  const ledger = { files: [row({ status: 'fixture', slice: '13', note: 'swift_test: GoneTest' })], cases: [] };
  assert.deepEqual(checkLedger(ledger, { slice: 4, swiftTests: new Set(['XTest']) }), ['p: swift_test GoneTest does not exist']);
});

test('given a fixture row naming existing classes, when checked, then it passes, whatever its slice', () => {
  const ledger = {
    files: [row({ status: 'fixture', slice: '19', note: 'swift_test: AFixtureTest, BFixtureTest; more text' })],
    cases: [row({ key: 'f > g > n', status: 'fixture', slice: '6', note: 'swift_test: AFixtureTest' })],
  };
  assert.deepEqual(checkLedger(ledger, { slice: 4, swiftTests: new Set(['AFixtureTest', 'BFixtureTest']) }), []);
  assert.deepEqual(checkLedger(ledger, { slice: 4, swiftTests: new Set(['AFixtureTest']) }), ['p: swift_test BFixtureTest does not exist']);
});

test('given the Swift tests are unknown, when checked, then a fixture row is not judged', () => {
  const ledger = { files: [row({ status: 'fixture', slice: '13' })], cases: [] };
  assert.deepEqual(checkLedger(ledger, { slice: 4 }), []);
});

test('given a ported row, when checked, then it names its Swift tests as a fixture row does', () => {
  const ledger = { files: [row({ status: 'ported', slice: '13', note: 'done' }), row({ path: 'q', status: 'changed', reason: 'why', slice: '13' })], cases: [] };
  assert.deepEqual(checkLedger(ledger, { slice: 4, swiftTests: new Set() }), ['p: status ported needs "swift_test: TypeName" in its note']);
});

test('given a Swift tree, when scanned, then test types are found, a comment and the sources are not', () => {
  const root = mkdtempSync(path.join(tmpdir(), 'ledger-swift-'));
  try {
    mkdirSync(path.join(root, 'gallery-ios/Tests/ATests'), { recursive: true });
    mkdirSync(path.join(root, 'gallery-ios/Sources/A'), { recursive: true });
    writeFileSync(
      path.join(root, 'gallery-ios/Tests/ATests/A.swift'),
      'import Testing\nstruct ATests {\n  struct Inner {}\n}\n@MainActor struct BTests {}\nprivate final class Hidden {}\n// struct InComment\nlet text = "struct InText"\n',
    );
    writeFileSync(path.join(root, 'gallery-ios/Sources/A/S.swift'), 'struct NoTest {}');
    assert.deepEqual([...swiftTypes(root)].sort(), ['ATests', 'BTests', 'Hidden', 'Inner']);
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});

// ---- end to end on a throwaway repo

function fixtureRepo() {
  const root = mkdtempSync(path.join(tmpdir(), 'ledger-'));
  mkdirSync(path.join(root, 'gallery-ios/parity'), { recursive: true });
  mkdirSync(path.join(root, 'mobile/test/domain/services'), { recursive: true });
  mkdirSync(path.join(root, 'mobile/test/drift/main'), { recursive: true });
  writeFileSync(
    path.join(root, 'gallery-ios/parity/config.json'),
    JSON.stringify({
      testRoots: ['mobile/test'],
      caseAreas: ['mobile/test/domain/services/*'],
      sliceRules: [
        { match: 'mobile/test/drift/**', slice: 6, status: 'na', reason: 'Drift migrations' },
        { match: 'mobile/test/domain/services/*', slice: 6 },
      ],
    }),
  );
  writeFileSync(path.join(root, 'mobile/test/domain/services/sync_test.dart'), `void main() { group('g', () { test('a', () {}); }); }`);
  writeFileSync(path.join(root, 'mobile/test/drift/main/migration_test.dart'), `void main() { test('m', () {}); }`);
  return root;
}

const quiet = (root, args) => {
  const lines = [];
  const code = run(args, { repoRoot: root, out: (m) => lines.push(m), err: (m) => lines.push(m) });
  return { code, text: lines.join('\n') };
};

test('end to end: write, hand edit, change a file, then check', () => {
  const root = fixtureRepo();
  try {
    assert.equal(quiet(root, ['write']).code, 0);
    const filesCsv = path.join(root, 'gallery-ios/parity/files.csv');
    const casesCsv = path.join(root, 'gallery-ios/parity/cases.csv');
    assert.match(readFileSync(filesCsv, 'utf8'), /migration_test\.dart,[0-9a-f]+,pure,6,na,Drift migrations,/);
    assert.match(readFileSync(casesCsv, 'utf8'), /sync_test\.dart > g > a,[0-9a-f]+,1,6,todo/);

    // The slice gate fails while a todo is in the slice.
    assert.equal(quiet(root, ['check', '--slice', '6']).code, 1);

    mkdirSync(path.join(root, 'gallery-ios/Tests/ATests'), { recursive: true });
    writeFileSync(path.join(root, 'gallery-ios/Tests/ATests/A.swift'), 'struct ATests {}');

    // Mark everything ported by hand; the gate passes and a rewrite keeps the edit.
    writeFileSync(filesCsv, readFileSync(filesCsv, 'utf8').replace(/,6,todo,,/g, ',6,ported,,swift_test: ATests'));
    writeFileSync(casesCsv, readFileSync(casesCsv, 'utf8').replace(/,6,todo,,/g, ',6,ported,,swift_test: ATests'));
    assert.equal(quiet(root, ['check', '--slice', '6']).code, 0);
    assert.equal(quiet(root, ['write']).code, 0);
    assert.match(readFileSync(casesCsv, 'utf8'), /> g > a,[0-9a-f]+,1,6,ported/);

    // A Dart PR edits the test: out of sync is a warning, the gate then sees todo.
    writeFileSync(path.join(root, 'mobile/test/domain/services/sync_test.dart'), `void main() { group('g', () { test('a', () { expect(1, 1); }); }); }`);
    const warn = quiet(root, ['check']);
    assert.equal(warn.code, 0);
    assert.match(warn.text, /warning: ledger is out of sync/);
    assert.equal(quiet(root, ['check', '--require-sync']).code, 1);
    assert.equal(quiet(root, ['check', '--slice', '6']).code, 1);
    assert.equal(quiet(root, ['check', '--milestone', '3']).code, 1);

    quiet(root, ['write']);
    assert.match(readFileSync(path.join(root, 'gallery-ios/parity/cases.csv'), 'utf8'), /> g > a,[0-9a-f]+,1,6,todo,,changed upstream/);
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});

test('hashText ignores line endings', () => {
  assert.equal(hashText('a\r\nb'), hashText('a\nb'));
});
