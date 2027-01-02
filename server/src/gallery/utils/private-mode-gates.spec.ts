// The two static gates of private mode (specs/2026-12-27-private-mode-design.md, "Tests"), in one file so they read one
// program of the whole server: each needs the TypeScript checker over all of server/src, about half the memory of a
// full type check, and two files built it twice in two workers. Each gate's lists and reasons are in its own file:
// test/gallery/private-read-gate.ts (every photo read reaches the check, or is listed) and
// test/gallery/private-viewer-gate.ts (every call that leaves the viewer out is listed).
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  CHECK_FILE,
  PHOTO_TABLES,
  ALLOWED as READ_ALLOWED,
  REASON,
  analyse,
  photoTables,
} from 'test/gallery/private-read-gate.js';
import { ALLOWED as VIEWER_ALLOWED, findCallsWithoutViewer } from 'test/gallery/private-viewer-gate.js';
import { serverProgram, syntheticProgram } from 'test/gallery/server-program.js';

const SERVER_ROOT = process.cwd();

let server: ReturnType<typeof serverProgram> | undefined;
/** Built by the first gate that needs it, then shared; the checker only reads it. */
const wholeServer = () => (server ??= serverProgram());

describe('private read gate', () => {
  it('finds a read without the check, and follows the check through calls', () => {
    const files: Record<string, string> = {
      [join(SERVER_ROOT, CHECK_FILE)]: 'export const notPrivateFor = () => true;\nexport const isPrivate = () => true;',
      [join(SERVER_ROOT, 'src/x.ts')]: [
        "import { notPrivateFor } from 'src/gallery/utils/asset-private.js';",
        'declare const db: any;',
        'const gate = () => notPrivateFor();',
        "export const leaks = () => db.selectFrom('asset').selectAll();",
        "export const direct = () => db.selectFrom('asset').where(notPrivateFor());",
        "export const viaHelper = () => db.selectFrom('asset as a').where(gate());",
        'export const rawLeak = () => db.raw(`SELECT * FROM "asset_face" f`);',
        "export const notAPhoto = () => db.selectFrom('user').selectAll();",
        'export class Repo {',
        "  private base() { return db.selectFrom('asset').where(gate()); }",
        '  viaMethod() { return this.base(); }',
        "  ownLeak() { return db.selectFrom('album_asset').selectAll(); }",
        '  table(t: string) { return db.selectFrom(db.dynamic.table(t).as(t)); }',
        "  viaTableHelper() { return this.table('asset_face').selectAll(); }",
        "  notAPhotoViaHelper() { return this.table('user').selectAll(); }",
        "  private readonly propertyLeak = () => db.selectFrom('asset').selectAll();",
        '}',
        'export const fragment = db.raw(`(select 1 from asset_face f)`);',
      ].join('\n'),
    };
    const { program, files: sources } = syntheticProgram(files);
    const result = analyse(program, sources, new Set(['asset', 'asset_face', 'album_asset']));

    expect(result.unchecked).toEqual([
      'src/x.ts::<module>',
      'src/x.ts::Repo.ownLeak',
      'src/x.ts::Repo.propertyLeak',
      'src/x.ts::Repo.viaTableHelper',
      'src/x.ts::leaks',
      'src/x.ts::rawLeak',
    ]);
    expect(result.reads['src/x.ts::Repo.viaTableHelper']).toEqual(['asset_face']);
    expect(result.callers['src/x.ts::Repo.base']).toEqual(['src/x.ts::Repo.viaMethod']);
    expect(Object.keys(result.reads)).toContain('src/x.ts::viaHelper');
    expect(Object.keys(result.reads)).not.toContain('src/x.ts::notAPhoto');
    expect(Object.keys(result.reads)).not.toContain('src/x.ts::Repo.notAPhotoViaHelper');
  });

  it('derives the photo tables from the schema', () => {
    expect([...photoTables()].toSorted()).toEqual(PHOTO_TABLES);
  });

  it('lists every photo read that does not reach the check, each with its reason', { timeout: 300_000 }, () => {
    const { program, files } = wholeServer();
    const { reads, unchecked, callers } = analyse(program, files, photoTables());
    const keys = unchecked.map((name) => `${name} (${reads[name].join(', ')})`);
    const unlisted = keys.filter((key) => !(key in READ_ALLOWED));
    const stale = Object.keys(READ_ALLOWED).filter((key) => !keys.includes(key));
    // An `unused` function may be named only by functions nothing calls.
    const called = Object.keys(READ_ALLOWED)
      .filter((key) => READ_ALLOWED[key] === REASON.unused)
      .filter((key) => (callers[key.split(' ', 1)[0]] ?? []).some((caller) => callers[caller]?.length));

    // An unlisted read: apply the check (`notPrivateWhere(viewer)`, a stand-in helper), or, if it
    // is right without one, add it above with the reason that holds. A stale entry: the read is gone or now checked, or
    // reads other tables. A called `unused` entry: classify it again.
    expect({ unlisted, stale, called }).toEqual({ unlisted: [], stale: [], called: [] });
  });
});

describe('private viewer gate', () => {
  it('finds a viewer left out, and lets one passed on through', () => {
    const { program, files } = syntheticProgram({
      [join(SERVER_ROOT, 'src/x.ts')]: [
        'type PrivateViewer = { userId: string };',
        'type Options = { privateViewer?: PrivateViewer; limit?: number };',
        'declare const viewer: PrivateViewer;',
        'declare const options: Options;',
        'declare const bare: { limit?: number };',
        'const read = (privateViewer?: PrivateViewer) => privateViewer;',
        'const search = (query?: Options) => query;',
        'export const passes = () => [read(viewer), search({ privateViewer: viewer }), search(options), search({ ...bare })];',
        'export const omitsViewer = () => read();',
        'export const omitsProperty = () => search({ limit: 1 });',
        'export const omitsObject = () => search();',
        'export const variable = () => search(bare);',
        'export const twice = () => [read(undefined), read()];',
      ].join('\n'),
    });

    expect(findCallsWithoutViewer(program, files)).toEqual([
      'src/x.ts::omitsObject -> search',
      'src/x.ts::omitsProperty -> search',
      'src/x.ts::omitsViewer -> read',
      'src/x.ts::twice -> read',
      'src/x.ts::twice -> read #2',
      'src/x.ts::variable -> search',
    ]);
  });

  it('lists every call that leaves the viewer out, each with its reason', { timeout: 300_000 }, () => {
    const { program, files } = wholeServer();
    const found = findCallsWithoutViewer(program, files);
    const unlisted = found.filter((key) => !(key in VIEWER_ALLOWED));
    const stale = Object.keys(VIEWER_ALLOWED).filter((key) => !found.includes(key));

    // An unlisted call: pass `privateViewer(auth)` (a request) or `PROCESSING` (a job), or, if the strict form is
    // meant, add it above with the reason. A stale entry: the call is gone or now passes a viewer; remove it.
    expect({ unlisted, stale }).toEqual({ unlisted: [], stale: [] });
  });
});
