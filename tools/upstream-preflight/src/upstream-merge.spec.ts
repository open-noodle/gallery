import fs from 'node:fs';
import path from 'node:path';
import micromatch from 'micromatch';
import { beforeEach, describe, expect, it } from 'vitest';
import { createTempRepo, type TempRepo } from '../test/fixtures';
import { FORK_DELETED_PATHS } from './fork-deletions';
import { runGit } from './git';
import {
  finishUpstreamMerge,
  GENERATED,
  KEEP_OURS,
  startUpstreamMerge,
} from './upstream-merge';

const PERSON_PAGE = 'web/src/routes/(user)/people/[personId]/+page.svelte';
const lines = (...items: string[]) => `${items.join('\n')}\n`;

/**
 * Immich's history as it is: v1.0.0 cut on a release branch with a change main never got, so git's own merge base
 * is the commit before it. Gallery's main sits on the tag.
 */
describe('make upstream-merge', () => {
  let repo: TempRepo;
  let target: string;
  let report: string[];
  const read = (file: string) =>
    fs.readFileSync(path.join(repo.path, file), 'utf8');
  const exists = (file: string) => fs.existsSync(path.join(repo.path, file));
  const unmerged = () => repo.git('diff', '--name-only', '--diff-filter=U');
  const start = (ref = 'refs/upstream/main') => {
    report = [];
    startUpstreamMerge(repo.path, ref, (text) => report.push(text));
    return report.join('\n');
  };
  const finish = (checks: string[] = []) =>
    finishUpstreamMerge(repo.path, () => {}, checks);

  beforeEach(() => {
    repo = createTempRepo();
    repo.git('checkout', '-qb', 'immich');
    repo.write('version.txt', '1.0.0-rc.0\n');
    repo.write('packages/scripts/package.json', '{}\n');
    repo.write('readme_i18n/README_de.md', 'Immich\n');
    repo.write('pnpm-lock.yaml', 'lock: 1\n');
    repo.write(
      'server/src/a.service.ts',
      lines("import { A } from 'a';", '', 'run();'),
    );
    repo.write(PERSON_PAGE, lines('<p>', 'person', '</p>'));
    repo.commit('rc.0');
    repo.git('checkout', '-qb', 'release');
    repo.write('version.txt', '1.0.0\n');
    repo.commit('v1.0.0');
    repo.git('update-ref', 'refs/upstream/v1.0.0', 'HEAD');

    repo.git('checkout', '-qB', 'main');
    repo.write('branding/config.json', '{"upstream":{"version":"1.0.0"}}');
    repo.git('rm', '-rqf', 'packages/scripts');
    repo.write('readme_i18n/README_de.md', 'Gallery\n');
    repo.write('pnpm-lock.yaml', 'lock: gallery\n');
    repo.write(
      'server/src/a.service.ts',
      lines(
        "import { A } from 'a';",
        "import { Fork } from 'src/gallery/fork';",
        '',
        'run();',
      ),
    );
    repo.write(PERSON_PAGE, lines('<p>', 'gallery person', '</p>'));
    repo.commit('gallery');

    repo.git('checkout', '-q', 'immich');
    repo.write('version.txt', '1.1.0\n');
    repo.write('packages/scripts/package.json', '{"changed":true}\n');
    repo.write('packages/scripts/new.ts', 'export {};\n');
    repo.write('readme_i18n/README_de.md', 'Immich 1.1\n');
    repo.write('pnpm-lock.yaml', 'lock: 2\n');
    repo.write(
      'server/src/a.service.ts',
      lines("import { A } from 'a';", "import { New } from 'b';", '', 'run();'),
    );
    repo.write(PERSON_PAGE, lines('<p>', 'immich person', '</p>'));
    target = repo.commit('main moved');
    repo.git('update-ref', 'refs/upstream/main', target);
    repo.git('checkout', '-qb', 'update', 'main');
  });

  it('settles the mechanical conflicts, leaves the rest as a normal merge and reports both', () => {
    const text = start();

    // git's own base is rc.0, and there version.txt conflicts
    expect(read('version.txt')).toBe('1.1.0\n');
    expect(exists('packages/scripts')).toBe(false);
    expect(read('readme_i18n/README_de.md')).toBe('Gallery\n');
    expect(read('pnpm-lock.yaml')).toBe('lock: 2\n');
    expect(read('server/src/a.service.ts')).toBe(
      lines(
        "import { A } from 'a';",
        "import { Fork } from 'src/gallery/fork';",
        "import { New } from 'b';",
        '',
        'run();',
      ),
    );
    expect(unmerged()).toBe(PERSON_PAGE);
    expect(read(PERSON_PAGE)).toContain('<<<<<<<');
    expect(repo.git('rev-parse', 'MERGE_HEAD')).toBe(target);

    expect(text).toContain('Base: Immich v1.0.0. 5 files conflicted.');
    expect(text).toMatch(/Kept deleted[^#]*packages\/scripts\/new\.ts/);
    expect(text).toMatch(/Kept Gallery's version[^#]*README_de\.md/);
    expect(text).toContain('- pnpm-lock.yaml');
    expect(text).toContain('- server/src/a.service.ts');
    expect(text).toContain(
      `Left for you: 1 files\n\n- ${PERSON_PAGE}: 1 to settle`,
    );
    expect(text).toContain('pnpm install --no-frozen-lockfile');
    expect(text).not.toContain('mise sql');
  });

  it('names an import it dropped although the code still in conflict uses it', () => {
    const file = 'server/src/b.service.ts';
    const write = (branch: string, ...text: string[]) => {
      repo.git('checkout', '-q', branch);
      repo.write(file, lines(...text));
      return repo.commit(`b on ${branch}`);
    };
    const old = "import { Old } from 'old';";
    const between = ['', 'a();', 'b();', 'c();', 'd();', ''];
    const base = write('release', old, ...between, 'Old(1);');
    repo.git('update-ref', 'refs/upstream/v1.0.0', base);
    repo.git('checkout', '-q', 'update');
    repo.git('merge', '-q', '--no-edit', 'release');
    const fork = "import { Fork } from 'fork';";
    write('update', old, fork, ...between, 'Old(2);');
    const added = "import { New } from 'b';";
    const immich = write('immich', added, ...between, 'New();');
    repo.git('checkout', '-q', 'update');

    const text = start(immich);

    expect(unmerged()).toContain(file);
    expect(text).toMatch(/Check these[^#]*b\.service\.ts: Old/);
  });

  it('commits with the branch and the Immich commit as parents, once all is settled', () => {
    const tip = repo.git('rev-parse', 'HEAD');
    start();
    expect(() => finish()).toThrow(PERSON_PAGE);

    repo.git('add', '.'); // added with its markers
    expect(() => finish()).toThrow('Conflict markers left');

    repo.write(PERSON_PAGE, 'settled\n');
    expect(() => finish()).toThrow('Not added yet');
    repo.git('add', '.');
    repo.write('generated.txt', 'x');
    expect(() => finish()).toThrow('generated.txt');
    fs.rmSync(path.join(repo.path, 'generated.txt'));

    expect(() => finish(['exit 3'])).toThrow('Nothing was committed');
    expect(repo.git('rev-parse', 'HEAD')).toBe(tip);

    finish(['true']);
    expect(repo.git('log', '-1', '--format=%P')).toBe(`${tip} ${target}`);
    expect(repo.git('status', '--porcelain')).toBe('');
  });

  it('starts the next merge on the same branch from the Immich commit it already took', () => {
    start();
    repo.write(PERSON_PAGE, 'settled\n');
    repo.git('add', '.');
    finish();
    repo.git('checkout', '-q', 'immich');
    repo.write('later.txt', 'x\n');
    repo.commit('later');
    repo.git('update-ref', 'refs/upstream/main', 'HEAD');
    repo.git('checkout', '-q', 'update');

    expect(start()).toContain(`Base: Immich ${target.slice(0, 11)}`);
    expect(unmerged()).toBe('');
    expect(read(PERSON_PAGE)).toBe('settled\n');
    repo.git('merge', '--abort');
    expect(repo.git('status', '--porcelain')).toBe('');
  });

  it('refuses to start where it could do harm or take the wrong base', () => {
    repo.git('checkout', '-q', 'main');
    expect(() => start()).toThrow('not on main');
    repo.git('checkout', '-q', 'update');
    expect(() => start('refs/upstream/v1.0.0')).toThrow('already contains');
    expect(() => finish()).toThrow('No Immich merge is under way');

    repo.write('dirty.txt', 'x');
    expect(() => start()).toThrow('must be clean');
    fs.rmSync(path.join(repo.path, 'dirty.txt'));

    repo.git('update-ref', '-d', 'refs/upstream/v1.0.0');
    expect(() => start()).toThrow(
      'git fetch https://github.com/immich-app/immich.git refs/tags/v1.0.0:refs/upstream/v1.0.0',
    );
    repo.git('update-ref', 'refs/upstream/v1.0.0', target);
    expect(() => start()).toThrow("not in this branch's history");
  });

  it('never takes a deletion on one side for an import conflict', () => {
    repo.git('rm', '-q', 'server/src/a.service.ts');
    repo.git('commit', '-qm', 'not listed in fork-deletions.ts');
    expect(start()).toContain(
      '- server/src/a.service.ts: Gallery deleted it, Immich changed it',
    );
    expect(unmerged()).toContain('server/src/a.service.ts');
  });
});

describe('the rules match real files', () => {
  const generated = GENERATED.flatMap(({ paths }) => paths);
  // Also catches a glob that git would read but micromatch does not, such as `(user)`.
  it.each(KEEP_OURS)('%s', (glob) => {
    const root = path.resolve(process.cwd(), '../..');
    const files = runGit(root, ['ls-files', glob.split('/')[0]]);
    expect(micromatch(files.split('\n'), glob)).not.toEqual([]);
  });

  it('and never the same file twice', () => {
    expect(micromatch(generated, KEEP_OURS)).toEqual([]);
    expect(
      FORK_DELETED_PATHS.filter(({ path: file }) =>
        micromatch.isMatch(file, [...KEEP_OURS, ...generated]),
      ),
    ).toEqual([]);
  });
});
