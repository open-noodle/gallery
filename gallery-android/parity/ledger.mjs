#!/usr/bin/env node
// Parity ledger generator (spec 2026-12-01-native-android-app-design.md, sections 8 and 10).
//
// Why Node and a static scanner:
//  - Node .mjs with `node --test` is how this repo already ships small tooling (i18n/gallery/merge.mjs), needs no
//    Flutter toolchain and runs in seconds. The ledger must work in a plain checkout, in a Dart-only PR and in the
//    Android PRs, none of which should have to build the Flutter app to know which tests exist.
//  - `flutter test --reporter json` was rejected for case listing: it has no list-only mode, so it would run every test
//    (databases, widgets, timers) and needs the generated Dart code from `mise //mobile:codegen`. A static scan reads
//    groups and test names from source in milliseconds, tracks the group path through nested closures, and a loop- or
//    interpolation-generated case keeps its template (`$mode ...`), which collapses the generated set to one row.
//
// Rows: files.csv has one row per mobile `*_test.dart` file; cases.csv one row per case, only for the critical areas
// listed in config.json `caseAreas`, keyed `file > group path > name`.
// Hand-edited columns (slice, status, reason, note) survive `write`. See README.md.

import { createHash } from 'node:crypto';
import { existsSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export const STATUSES = ['todo', 'fixture', 'ported', 'changed', 'na', 'removed'];
const NEEDS_REASON = new Set(['changed', 'na']);
const FLIPS_ON_CHANGE = new Set(['fixture', 'ported', 'changed']);
export const FILE_COLUMNS = ['path', 'hash', 'class', 'slice', 'status', 'reason', 'note'];
export const CASE_COLUMNS = ['key', 'hash', 'count', 'slice', 'status', 'reason', 'note'];
const SEP = ' > ';

// ---------------------------------------------------------------- hashing / globs / csv

export const hashText = (text) =>
  createHash('sha256').update(text.replace(/\r\n/g, '\n')).digest('hex').slice(0, 12);

export function globToRegExp(glob) {
  let out = '';
  for (let i = 0; i < glob.length; i++) {
    const c = glob[i];
    if (c === '*') {
      if (glob[i + 1] === '*') {
        if (glob[i + 2] === '/') {
          out += '(?:.*/)?';
          i += 2;
        } else {
          out += '.*';
          i += 1;
        }
      } else {
        out += '[^/]*';
      }
    } else {
      out += c.replace(/[.+^${}()|[\]\\?]/g, '\\$&');
    }
  }
  return new RegExp(`^${out}$`);
}

export function csvEscape(value) {
  const s = String(value ?? '');
  return /[",\n\r]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
}

export function toCsv(columns, rows) {
  return [columns.join(','), ...rows.map((r) => columns.map((c) => csvEscape(r[c])).join(','))].join('\n') + '\n';
}

export function parseCsv(text) {
  const rows = [];
  let row = [];
  let field = '';
  let quoted = false;
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (quoted) {
      if (c === '"' && text[i + 1] === '"') {
        field += '"';
        i++;
      } else if (c === '"') {
        quoted = false;
      } else {
        field += c;
      }
    } else if (c === '"') {
      quoted = true;
    } else if (c === ',') {
      row.push(field);
      field = '';
    } else if (c === '\n' || c === '\r') {
      if (c === '\r' && text[i + 1] === '\n') i++;
      row.push(field);
      field = '';
      if (row.length > 1 || row[0] !== '') rows.push(row);
      row = [];
    } else {
      field += c;
    }
  }
  if (field !== '' || row.length) {
    row.push(field);
    rows.push(row);
  }
  if (!rows.length) return [];
  const [header, ...body] = rows;
  return body.map((r) => Object.fromEntries(header.map((h, i) => [h, r[i] ?? ''])));
}

// ---------------------------------------------------------------- Dart scanner

const TEST_FUNCTIONS = new Set(['test', 'testWidgets', 'testGoldens']);
const GROUP_FUNCTIONS = new Set(['group']);

const isIdentStart = (c) => /[A-Za-z_$]/.test(c ?? '');
const isIdentPart = (c) => /[A-Za-z0-9_$]/.test(c ?? '');

/** Reads a Dart string literal starting at `i` (at the quote or an `r` prefix). Returns { value, end }. */
export function scanString(src, i) {
  let raw = false;
  if (src[i] === 'r' && (src[i + 1] === "'" || src[i + 1] === '"')) {
    raw = true;
    i++;
  }
  const quote = src[i];
  const triple = src.startsWith(quote.repeat(3), i);
  const open = triple ? quote.repeat(3) : quote;
  i += open.length;
  let value = '';
  while (i < src.length) {
    if (src.startsWith(open, i)) return { value, end: i + open.length };
    const c = src[i];
    if (!raw && c === '\\') {
      value += src.slice(i, i + 2);
      i += 2;
      continue;
    }
    if (!raw && c === '$' && src[i + 1] === '{') {
      let depth = 0;
      const start = i;
      i += 1;
      while (i < src.length) {
        if (src[i] === '{') depth++;
        else if (src[i] === '}') {
          depth--;
          if (depth === 0) {
            i++;
            break;
          }
        } else if (src[i] === "'" || src[i] === '"') {
          i = scanString(src, i).end;
          continue;
        }
        i++;
      }
      value += src.slice(start, i);
      continue;
    }
    if (c === '\n' && !triple) break; // unterminated: bail out rather than swallow the file
    value += c;
    i++;
  }
  return { value, end: i };
}

function skipSpace(src, i) {
  for (;;) {
    while (i < src.length && /\s/.test(src[i])) i++;
    if (src.startsWith('//', i)) {
      while (i < src.length && src[i] !== '\n') i++;
    } else if (src.startsWith('/*', i)) {
      let depth = 1;
      i += 2;
      while (i < src.length && depth) {
        if (src.startsWith('/*', i)) (depth++, (i += 2));
        else if (src.startsWith('*/', i)) (depth--, (i += 2));
        else i++;
      }
    } else return i;
  }
}

/** Reads the first argument after `(` at `i`. Literal strings (adjacent or `+` joined) give their text; any other
 * expression gives its source text. Returns { name, end, dynamic } or null when it is a parameter declaration. */
function scanFirstArgument(src, i) {
  i = skipSpace(src, i);
  const startsLiteral = src[i] === "'" || src[i] === '"' || (src[i] === 'r' && (src[i + 1] === "'" || src[i + 1] === '"'));
  if (startsLiteral) {
    let name = '';
    for (;;) {
      const s = scanString(src, i);
      name += s.value;
      i = skipSpace(src, s.end);
      if (src[i] === '+') i = skipSpace(src, i + 1);
      const next = src[i];
      if (next === "'" || next === '"' || (next === 'r' && (src[i + 1] === "'" || src[i + 1] === '"'))) continue;
      break;
    }
    return { name, end: i, dynamic: false };
  }
  const start = i;
  let depth = 0;
  while (i < src.length) {
    const c = src[i];
    if (c === "'" || c === '"') {
      i = scanString(src, i).end;
      continue;
    }
    if ('([{'.includes(c)) depth++;
    else if (')]}'.includes(c)) {
      if (depth === 0) break;
      depth--;
    } else if (c === ',' && depth === 0) break;
    i++;
  }
  const expr = src.slice(start, i).trim().replace(/\s+/g, ' ');
  if (!expr || /^[A-Za-z_]\w*(<[^>]*>)?\??\s+[A-Za-z_]/.test(expr)) return null; // `String name`, a declaration
  return { name: `<${expr}>`, end: i, dynamic: true };
}

/** Finds every group and test in Dart source. Returns [{ groupPath, name, hash, generated }]. */
export function scanDartTests(src) {
  const cases = [];
  const stack = []; // open ( [ { frames
  let i = 0;
  while (i < src.length) {
    const c = src[i];
    if (c === '/' && (src[i + 1] === '/' || src[i + 1] === '*')) {
      i = skipSpace(src, i);
      continue;
    }
    if (c === "'" || c === '"' || (c === 'r' && (src[i + 1] === "'" || src[i + 1] === '"') && !isIdentPart(src[i - 1]))) {
      i = scanString(src, i).end;
      continue;
    }
    if (c === '(' || c === '[' || c === '{') {
      stack.push({ kind: c });
      i++;
      continue;
    }
    if (c === ')' || c === ']' || c === '}') {
      const frame = stack.pop();
      if (frame?.test) frame.test.hash = hashText(src.slice(frame.test.start, i + 1));
      i++;
      continue;
    }
    if (isIdentStart(c) && !isIdentPart(src[i - 1]) && src[i - 1] !== '.') {
      let j = i;
      while (isIdentPart(src[j])) j++;
      const ident = src.slice(i, j);
      const isGroup = GROUP_FUNCTIONS.has(ident);
      const isTest = TEST_FUNCTIONS.has(ident);
      const k = skipSpace(src, j);
      if ((isGroup || isTest) && src[k] === '(') {
        const arg = scanFirstArgument(src, k + 1);
        if (arg) {
          const frame = { kind: '(' };
          if (isGroup) frame.group = arg.name;
          else {
            const groupPath = stack.filter((f) => f.group !== undefined).map((f) => f.group);
            frame.test = { start: i, hash: '' };
            cases.push({ groupPath, name: arg.name, generated: arg.name.includes('$') || arg.dynamic, test: frame.test });
          }
          stack.push(frame);
          i = arg.end;
          continue;
        }
      }
      i = j;
      continue;
    }
    i++;
  }
  return cases.map(({ test, ...rest }) => ({ ...rest, hash: test.hash }));
}

/** Turns scanned cases into keyed rows, merging duplicates and collapsing over-large groups. */
export function caseRows(file, scanned, collapseOverPerGroup = 150) {
  const byKey = new Map();
  for (const c of scanned) {
    const key = [file, ...c.groupPath, c.name].join(SEP);
    const prev = byKey.get(key);
    if (prev) {
      prev.count += 1;
      prev.hash = hashText(prev.hash + c.hash);
    } else byKey.set(key, { key, hash: c.hash, count: 1, group: [file, ...c.groupPath].join(SEP) });
  }
  const groups = new Map();
  for (const r of byKey.values()) (groups.get(r.group) ?? groups.set(r.group, []).get(r.group)).push(r);
  const out = [];
  for (const [group, rows] of groups) {
    if (rows.length > collapseOverPerGroup) {
      out.push({
        key: `${group}${SEP}<${rows.length} cases>`,
        hash: hashText(rows.map((r) => r.hash).join('')),
        count: rows.reduce((n, r) => n + r.count, 0),
      });
    } else out.push(...rows.map(({ group: _g, ...r }) => r));
  }
  return out;
}

// ---------------------------------------------------------------- classification

export function classifyFile(relPath, content, config) {
  for (const rule of config.classRules ?? []) if (globToRegExp(rule.match).test(relPath)) return rule.class;
  if (/MediumRepositoryContext|NativeDatabase|Drift\(|DriftDatabase|createTestDb|inMemory|Isar/.test(content)) return 'database';
  if (/testWidgets\(|WidgetTester|pumpWidget|testGoldens\(/.test(content)) return 'widget';
  if (/package:mocktail|extends Mock\b|Mock\w*\(\)/.test(content)) return 'service';
  return config.defaultClass ?? 'pure';
}

export function defaultsFor(relPath, config) {
  for (const rule of config.sliceRules ?? []) {
    if (globToRegExp(rule.match).test(relPath)) {
      return { slice: rule.slice === undefined ? '' : String(rule.slice), status: rule.status ?? 'todo', reason: rule.reason ?? '' };
    }
  }
  return { slice: '', status: 'todo', reason: '' };
}

export const isCaseArea = (relPath, config) => (config.caseAreas ?? []).some((g) => globToRegExp(g).test(relPath));

// ---------------------------------------------------------------- merge

/** Merges freshly scanned rows into the hand-edited ledger rows. `scanned` items need { id, hash, ...generated }. */
export function mergeRows({ existing, scanned, idColumn, generatedColumns, defaultsOf }) {
  const old = new Map(existing.map((r) => [r[idColumn], r]));
  const seen = new Set();
  const out = [];
  for (const s of scanned) {
    seen.add(s[idColumn]);
    const prev = old.get(s[idColumn]);
    if (!prev) {
      out.push({ ...s, ...defaultsOf(s), note: '' });
      continue;
    }
    const row = { ...prev, ...Object.fromEntries(generatedColumns.map((c) => [c, s[c]])) };
    if (prev.status === 'removed') {
      row.status = 'todo';
      row.note = 'back after removal';
    } else if (prev.hash !== s.hash && FLIPS_ON_CHANGE.has(prev.status)) {
      row.status = 'todo';
      row.note = 'changed upstream';
    }
    out.push(row);
  }
  for (const prev of existing) {
    if (seen.has(prev[idColumn])) continue;
    out.push({ ...prev, status: 'removed', note: prev.note || 'removed upstream' });
  }
  return out.sort((a, b) => (a[idColumn] < b[idColumn] ? -1 : a[idColumn] > b[idColumn] ? 1 : 0));
}

export function walkTests(repoRoot, config) {
  const found = [];
  const visit = (dir) => {
    for (const name of readdirSync(dir).sort()) {
      if (name === 'node_modules' || name.startsWith('.')) continue;
      const full = path.join(dir, name);
      if (statSync(full).isDirectory()) visit(full);
      else if (name.endsWith(config.testSuffix ?? '_test.dart')) found.push(path.relative(repoRoot, full).split(path.sep).join('/'));
    }
  };
  for (const root of config.testRoots) if (existsSync(path.join(repoRoot, root))) visit(path.join(repoRoot, root));
  return found.sort();
}

/** The whole ledger as it would be written now: { files, cases } rows. */
export function buildLedger({ repoRoot, config, existingFiles = [], existingCases = [] }) {
  const paths = walkTests(repoRoot, config);
  const scannedFiles = [];
  const scannedCases = [];
  const fileDefaults = new Map();
  for (const p of paths) {
    const content = readFileSync(path.join(repoRoot, p), 'utf8');
    scannedFiles.push({ path: p, hash: hashText(content), class: classifyFile(p, content, config) });
    fileDefaults.set(p, defaultsFor(p, config));
    if (isCaseArea(p, config)) {
      for (const r of caseRows(p, scanDartTests(content), config.collapseOverPerGroup)) scannedCases.push({ ...r, file: p });
    }
  }
  const files = mergeRows({
    existing: existingFiles,
    scanned: scannedFiles,
    idColumn: 'path',
    generatedColumns: ['hash', 'class'],
    defaultsOf: (s) => fileDefaults.get(s.path),
  });
  const fileByPath = new Map(files.map((f) => [f.path, f]));
  const cases = mergeRows({
    existing: existingCases,
    scanned: scannedCases,
    idColumn: 'key',
    generatedColumns: ['hash', 'count'],
    defaultsOf: (s) => {
      const f = fileByPath.get(s.file);
      return f && f.status === 'na' ? { slice: f.slice, status: 'na', reason: f.reason } : { slice: f?.slice ?? '', status: 'todo', reason: '' };
    },
  }).map(({ file: _f, ...r }) => ({ count: '', ...r }));
  return { files, cases };
}

export const serialize = ({ files, cases }) => ({
  files: toCsv(FILE_COLUMNS, files),
  cases: toCsv(CASE_COLUMNS, cases),
});

// ---------------------------------------------------------------- checks

/** Returns the list of failures for the requested gate. `slice` and `milestone` are optional numbers. */
export function checkLedger({ files, cases }, { slice, milestone, kotlinTests } = {}) {
  const errors = [];
  const rows = [...files.map((r) => ({ id: r.path, ...r })), ...cases.map((r) => ({ id: r.key, ...r }))];
  for (const r of rows) {
    if (!STATUSES.includes(r.status)) errors.push(`${r.id}: unknown status "${r.status}"`);
  }
  const inScope = (r) => (slice !== undefined && String(r.slice) === String(slice)) || milestone !== undefined;
  for (const r of rows.filter(inScope)) {
    if (r.status === 'todo') errors.push(`${r.id}: still todo`);
    if (NEEDS_REASON.has(r.status) && !String(r.reason).trim()) errors.push(`${r.id}: status ${r.status} needs a reason`);
  }
  // A `fixture` row says the Kotlin side replays the same file, so it names the test class that does, in any slice.
  if (kotlinTests) {
    for (const r of rows.filter((x) => x.status === 'fixture')) {
      const named = /kotlin_test:\s*([\w, ]+)/.exec(r.note ?? '')?.[1].split(',').map((n) => n.trim()).filter(Boolean) ?? [];
      if (!named.length) errors.push(`${r.id}: status fixture needs "kotlin_test: ClassName" in its note`);
      for (const name of named) if (!kotlinTests.has(name)) errors.push(`${r.id}: kotlin_test ${name} does not exist`);
    }
  }
  if (milestone !== undefined && Number(milestone) === 3) {
    for (const r of rows.filter((x) => x.slice === '' && x.status !== 'removed')) errors.push(`${r.id}: has no slice`);
  }
  return errors;
}

// ---------------------------------------------------------------- Kotlin tests

/** Names of the classes declared in the Kotlin sources under gallery-android (build output left out). */
export function kotlinClasses(repoRoot) {
  const names = new Set();
  const visit = (dir) => {
    if (!existsSync(dir)) return;
    for (const name of readdirSync(dir)) {
      if (name === 'build' || name === 'node_modules' || name.startsWith('.')) continue;
      const full = path.join(dir, name);
      if (statSync(full).isDirectory()) visit(full);
      else if (name.endsWith('.kt')) {
        const text = readFileSync(full, 'utf8');
        for (const m of text.matchAll(/^[ \t]*(?:(?:private|internal|public|abstract|open|final|data)\s+)*class\s+(\w+)/gm)) names.add(m[1]);
      }
    }
  };
  visit(path.join(repoRoot, 'gallery-android'));
  return names;
}

// ---------------------------------------------------------------- CLI

function readLedger(dir, name, columns) {
  const file = path.join(dir, name);
  return existsSync(file) ? parseCsv(readFileSync(file, 'utf8')) : [];
}

export function run(argv, { repoRoot, out = console.log, err = console.error } = {}) {
  const here = path.dirname(fileURLToPath(import.meta.url));
  repoRoot ??= path.resolve(here, '..', '..');
  const args = argv.slice();
  const mode = args[0] && !args[0].startsWith('--') ? args.shift() : 'check';
  const opt = (name) => {
    const at = args.indexOf(name);
    return at === -1 ? undefined : args[at + 1];
  };
  if (!['check', 'write'].includes(mode)) {
    err(`usage: ledger.mjs [check|write] [--slice N] [--milestone 3] [--require-sync]`);
    return 2;
  }
  const dir = path.join(repoRoot, 'gallery-android', 'parity');
  const config = JSON.parse(readFileSync(path.join(dir, 'config.json'), 'utf8'));
  const existing = { files: readLedger(dir, 'files.csv'), cases: readLedger(dir, 'cases.csv') };
  const ledger = buildLedger({ repoRoot, config, existingFiles: existing.files, existingCases: existing.cases });
  const next = serialize(ledger);

  const diskFiles = existsSync(path.join(dir, 'files.csv')) ? readFileSync(path.join(dir, 'files.csv'), 'utf8') : '';
  const diskCases = existsSync(path.join(dir, 'cases.csv')) ? readFileSync(path.join(dir, 'cases.csv'), 'utf8') : '';
  const inSync = diskFiles === next.files && diskCases === next.cases;

  const count = (rows, status) => rows.filter((r) => r.status === status).length;
  out(
    `files: ${ledger.files.length} (todo ${count(ledger.files, 'todo')}), cases: ${ledger.cases.length} (todo ${count(ledger.cases, 'todo')})`,
  );

  if (mode === 'write') {
    writeFileSync(path.join(dir, 'files.csv'), next.files);
    writeFileSync(path.join(dir, 'cases.csv'), next.cases);
    out(inSync ? 'ledger already up to date' : 'ledger written');
    return 0;
  }

  let code = 0;
  if (!inSync) {
    const msg = 'ledger is out of sync with the Dart tests; run `node gallery-android/parity/ledger.mjs write` and commit the CSVs';
    if (args.includes('--require-sync')) {
      err(`error: ${msg}`);
      code = 1;
    } else out(`warning: ${msg} (not a failure for a Dart change)`);
  }
  const slice = opt('--slice');
  const milestone = opt('--milestone');
  if (slice !== undefined || milestone !== undefined) {
    const errors = checkLedger(ledger, { slice, milestone, kotlinTests: kotlinClasses(repoRoot) });
    for (const e of errors.slice(0, 50)) err(`error: ${e}`);
    if (errors.length > 50) err(`error: ... and ${errors.length - 50} more`);
    if (errors.length) code = 1;
    else out(`ledger gate passed (${slice !== undefined ? `slice ${slice}` : `milestone ${milestone}`})`);
  }
  return code;
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  process.exitCode = run(process.argv.slice(2));
}
