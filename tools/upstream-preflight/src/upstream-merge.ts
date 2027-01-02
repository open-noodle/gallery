import { execFileSync, spawnSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import micromatch from 'micromatch';
import { isForkDeletedPath } from './fork-deletions';
import {
  currentBranch,
  getGitPath,
  hasGitOperationInProgress,
  isAncestor,
  isCleanWorktree,
  revParse,
  runGit,
} from './git';
import { mergeImports } from './import-merge';

/** Files Gallery replaced outright. An update leaves them as they are and prints what Immich changed in them. */
export const KEEP_OURS = [
  'readme_i18n/**',
  'design/immich-text-*.png',
  'docs/static/img/{color-logo,favicon,immich-logo*}.*',
  'web/static/{apple-icon-180,favicon,icon,manifest-icon-*}.*',
  // Thin wrappers: port what Immich changed to PeoplePage.svelte and PersonPage.svelte in lib/gallery/people.
  'web/src/routes/*/people/+page.svelte',
  'web/src/routes/*/people/*/*/*/+page.svelte',
];

/** Generated files: a conflict takes Immich's side, and the command rebuilds the file with Gallery's part. */
export const GENERATED: { paths: string[]; command: string }[] = [
  {
    paths: ['pnpm-lock.yaml'],
    command: 'pnpm install --no-frozen-lockfile',
  },
  {
    paths: [
      'open-api/immich-openapi-specs.json',
      'packages/sdk/src/fetch-client.ts',
    ],
    command: 'mise run open-api',
  },
  { paths: ['server/src/queries/*.sql'], command: 'mise sql' },
  {
    paths: ['machine-learning/uv.lock'],
    command: 'uv lock --project machine-learning',
  },
  {
    paths: ['native/Cargo.lock'],
    command: 'cargo metadata --manifest-path native/Cargo.toml > /dev/null',
  },
  { paths: ['mise.lock', '.mise/locks/**'], command: 'mise lock' },
  {
    paths: ['mobile/pubspec.lock'],
    command: '(cd mobile && flutter pub get)',
  },
];

export const TYPE_CHECKS = [
  'pnpm --filter immich run check',
  'pnpm --filter immich-web run check:typescript',
  'pnpm --filter immich-web run check:svelte',
];

const TRAILER = 'Upstream-Merge';
const MARKER = '^(<<<<<<<|>>>>>>>|[|]{7})( |$)';

type Write = (message: string) => void;

/**
 * `git` with its output untouched (`runGit` trims, and stops at 1 MB) and paths taken literally: to git,
 * `people/[personId]` is a pattern.
 */
function gitRaw(cwd: string, args: string[]): string {
  return execFileSync('git', ['--literal-pathspecs', ...args], {
    cwd,
    encoding: 'utf8',
    maxBuffer: 1024 ** 3,
    stdio: ['ignore', 'pipe', 'pipe'],
  });
}

const splitNul = (output: string) => output.split('\0').filter(Boolean);

/**
 * The Immich commit this branch already holds. Git must not pick it: Immich cuts its tags on release branches, so
 * git goes back to the point where that branch left main and shows every release-only change as a conflict.
 */
function resolveBase(cwd: string): { sha: string; label: string } {
  // An update branch that already took a later Immich commit, before upstream.version moved.
  const taken = runGit(cwd, [
    'log',
    '-1',
    `--grep=^${TRAILER}: `,
    `--format=%(trailers:key=${TRAILER},valueonly)`,
  ]);
  const { version } = (
    JSON.parse(
      fs.readFileSync(path.join(cwd, 'branding/config.json'), 'utf8'),
    ) as { upstream: { version: string } }
  ).upstream;
  const ref = `refs/upstream/v${version}`;
  let tag: string;
  try {
    tag = revParse(cwd, ref);
  } catch {
    throw new Error(
      `${ref} is missing. Fetch the Immich release Gallery is based on:\n` +
        `  git fetch https://github.com/immich-app/immich.git refs/tags/v${version}:${ref}`,
    );
  }
  const base =
    taken && !isAncestor(cwd, taken, tag)
      ? { sha: taken, label: `${taken.slice(0, 11)} (the last update here)` }
      : { sha: tag, label: `v${version}` };
  if (!isAncestor(cwd, base.sha, 'HEAD')) {
    throw new Error(
      `The base ${base.label} is not in this branch's history. Check upstream.version in branding/config.json.`,
    );
  }
  return base;
}

type Stages = Map<string, Set<number>>;

function unmergedStages(cwd: string): Stages {
  const stages: Stages = new Map();
  for (const entry of splitNul(gitRaw(cwd, ['ls-files', '-u', '-z']))) {
    const [meta, file] = entry.split('\t');
    stages.set(file, (stages.get(file) ?? new Set()).add(Number(meta.at(-1))));
  }
  return stages;
}

function countHunks(text: string): number {
  return text.match(/^<<<<<<<( |$)/gm)?.length ?? 0;
}

function mergeText(
  cwd: string,
  texts: { base: string; ours: string; theirs: string },
): string {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'upstream-merge-'));
  try {
    for (const side of ['ours', 'base', 'theirs'] as const) {
      fs.writeFileSync(path.join(dir, side), texts[side]);
    }
    const result = spawnSync(
      'git',
      [
        'merge-file',
        '-p',
        ...['-L', 'HEAD', '-L', 'base', '-L', 'Immich'],
        ...['ours', 'base', 'theirs'].map((side) => path.join(dir, side)),
      ],
      { cwd, encoding: 'utf8', maxBuffer: 1024 ** 3 },
    );
    if (result.status === null || result.status > 127) {
      throw new Error(`git merge-file failed: ${result.stderr}`);
    }
    return result.stdout;
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
}

/** Merges the import blocks of one conflicted file as sets, then the rest as text. Null if that settles nothing. */
function mergeConflictedImports(
  cwd: string,
  file: string,
): { hunks: number; droppedButUsed: string[] } | null {
  const [base, ours, theirs] = [1, 2, 3].map((stage) =>
    gitRaw(cwd, ['cat-file', 'blob', `:${stage}:${file}`]),
  );
  const merged = mergeImports(base, ours, theirs);
  if (!merged) return null;
  const text = mergeText(cwd, merged);
  const hunks = countHunks(text);
  if (hunks >= countHunks(mergeText(cwd, { base, ours, theirs }))) return null;

  fs.writeFileSync(path.join(cwd, file), text);
  if (hunks === 0) gitRaw(cwd, ['add', '--', file]);
  const code = text.replace(/'[^'\n]*'/g, '');
  return {
    hunks,
    droppedButUsed: merged.dropped.filter((name) =>
      new RegExp(
        `(?<![\\w$.-])${name.replaceAll('$', '\\$')}(?![\\w$:-])`,
      ).test(code),
    ),
  };
}

/** Starts the merge and settles what has one right answer. The rest stays as normal conflicts in the work tree. */
export function startUpstreamMerge(
  cwd: string,
  target: string,
  write: Write,
): void {
  if (['', 'main'].includes(currentBranch(cwd))) {
    throw new Error('Run this on an update branch, not on main.');
  }
  if (hasGitOperationInProgress(cwd) || !isCleanWorktree(cwd)) {
    throw new Error(
      'Commit or stash first: the work tree must be clean, with no merge or rebase under way.',
    );
  }
  const targetSha = revParse(cwd, target);
  if (isAncestor(cwd, targetSha, 'HEAD')) {
    throw new Error(`This branch already contains ${target}.`);
  }
  const base = resolveBase(cwd);
  const name = target.replace(/^refs\/(upstream|tags)\//, '');

  // `git merge` takes no base. A stand-in with Immich's files and the base as its parent gives it one; the real
  // commit replaces the stand-in as second parent below.
  const standIn = runGit(cwd, [
    'commit-tree',
    `${targetSha}^{tree}`,
    '-p',
    base.sha,
    '-m',
    name,
  ]);
  const merge = spawnSync(
    'git',
    ['merge', '--quiet', '--no-commit', '--no-ff', standIn],
    { cwd, encoding: 'utf8', maxBuffer: 1024 ** 3 },
  );
  const mergeHead = path.resolve(cwd, getGitPath(cwd, 'MERGE_HEAD'));
  if (!fs.existsSync(mergeHead)) {
    throw new Error(`git merge failed: ${merge.stderr}${merge.stdout}`);
  }
  fs.writeFileSync(mergeHead, `${targetSha}\n`);
  fs.writeFileSync(
    path.resolve(cwd, getGitPath(cwd, 'MERGE_MSG')),
    `chore: merge Immich ${name}\n\nBase: Immich ${base.label}\n\n${TRAILER}: ${targetSha}\n`,
  );

  const report: string[] = [
    `# Immich ${name} into ${currentBranch(cwd)}`,
    '',
    `Base: Immich ${base.label}. ${unmergedStages(cwd).size} files conflicted.`,
  ];
  const section = (title: string, lines: string[]) => {
    if (lines.length > 0) report.push('', `## ${title}`, '', ...lines);
  };
  const changesBy = (files: string[]) => [
    `Read one with \`git diff ${base.sha.slice(0, 11)} ${targetSha.slice(0, 11)} -- '<path>'\`:`,
    '',
    ...gitRaw(cwd, ['diff', '--stat=120', base.sha, targetSha, '--', ...files])
      .trimEnd()
      .split('\n'),
  ];

  const touched = splitNul(
    gitRaw(cwd, [
      'diff',
      '--name-only',
      '--no-renames',
      '-z',
      base.sha,
      targetSha,
    ]),
  );
  const inHead = new Set(
    splitNul(gitRaw(cwd, ['ls-tree', '-r', '--name-only', '-z', 'HEAD'])),
  );

  // Both rules cover what merged cleanly too: a file Immich adds under a deleted folder never conflicts.
  const deleted = touched.filter(
    (file) => isForkDeletedPath(file) && !inHead.has(file),
  );
  const kept = micromatch(touched, KEEP_OURS, { dot: true });
  const absent = [...deleted, ...kept.filter((file) => !inHead.has(file))];
  if (absent.length > 0) {
    gitRaw(cwd, ['rm', '-qf', '--ignore-unmatch', '--', ...absent]);
  }
  const present = kept.filter((file) => inHead.has(file));
  if (present.length > 0) {
    gitRaw(cwd, ['checkout', '-q', 'HEAD', '--', ...present]);
  }
  if (deleted.length > 0) {
    section('Kept deleted (src/fork-deletions.ts)', [
      'Immich changed these. Where Gallery has its own version, take over what it needs.',
      ...changesBy(deleted),
    ]);
  }
  if (kept.length > 0) {
    section("Kept Gallery's version", [
      'Immich changed or added these, and none of it was taken: a new file is not in the tree. Take over what Gallery needs.',
      ...changesBy(kept),
    ]);
  }

  const settled: string[] = [];
  const generated: string[] = [];
  const warnings: string[] = [];
  for (const [file, stages] of unmergedStages(cwd)) {
    if (stages.size < 3) continue; // a deletion or an addition on one side is a decision
    if (GENERATED.some(({ paths }) => micromatch.isMatch(file, paths))) {
      gitRaw(cwd, ['checkout', '-q', '--theirs', '--', file]);
      gitRaw(cwd, ['add', '--', file]);
      generated.push(`- ${file}`);
    } else if (/\.(ts|svelte)$/.test(file)) {
      const result = mergeConflictedImports(cwd, file);
      if (!result) continue;
      if (result.droppedButUsed.length > 0) {
        warnings.push(`- ${file}: ${result.droppedButUsed.join(', ')}`);
      }
      if (result.hunks === 0) settled.push(`- ${file}`);
    }
  }
  section("Generated files: took Immich's side", generated);
  section('Import lists merged', settled);
  section(
    'Check these: a name the merged file no longer imports may still be in use',
    warnings,
  );

  const left = [...unmergedStages(cwd)].map(([file, stages]) => {
    if (!stages.has(2))
      return `- ${file}: Gallery deleted it, Immich changed it`;
    if (!stages.has(3))
      return `- ${file}: Immich deleted it, Gallery changed it`;
    const hunks = fs
      .statSync(path.join(cwd, file), { throwIfNoEntry: false })
      ?.isFile()
      ? countHunks(fs.readFileSync(path.join(cwd, file), 'utf8'))
      : 0;
    return `- ${file}: ${hunks > 0 ? `${hunks} to settle` : 'choose a side'}`;
  });
  section(`Left for you: ${left.length} files`, left);

  const commands = GENERATED.filter(({ paths }) =>
    touched.some((file) => micromatch.isMatch(file, paths)),
  ).map(({ command }) => command);
  section('Next', [
    '1. Settle what is left and `git add` it. `git merge --abort` undoes everything.',
    '2. If this is a release, set upstream.version in branding/config.json to it.',
    '3. Generate and format, then `git add` the result:',
    ...[...commands, 'mise //server:format-fix', 'mise //web:format-fix'].map(
      (command) => `   - ${command}`,
    ),
    '4. make upstream-merge CONTINUE=1',
  ]);

  const text = `${report.join('\n')}\n`;
  const reportPath = path.join(
    path.resolve(cwd, getGitPath(cwd, 'upstream-preflight')),
    'upstream-merge.md',
  );
  fs.mkdirSync(path.dirname(reportPath), { recursive: true });
  fs.writeFileSync(reportPath, text);
  write(text);
  write(`Saved as ${reportPath}`);
}

/** Commits the merge started above, once nothing is left open and the types check. */
export function finishUpstreamMerge(
  cwd: string,
  write: Write,
  checks: string[] = TYPE_CHECKS,
): void {
  const mergeHead = path.resolve(cwd, getGitPath(cwd, 'MERGE_HEAD'));
  const message = path.resolve(cwd, getGitPath(cwd, 'MERGE_MSG'));
  if (
    !fs.existsSync(mergeHead) ||
    !fs.readFileSync(message, 'utf8').includes(`${TRAILER}: `)
  ) {
    throw new Error(
      'No Immich merge is under way here. Start one with `make upstream-merge TARGET=<ref>`.',
    );
  }
  const refuse = (reason: string, files: string[]) => {
    if (files.length > 0) {
      throw new Error(`${reason}\n${files.map((f) => `- ${f}`).join('\n')}`);
    }
  };

  refuse('Not settled yet:', [...unmergedStages(cwd).keys()]);
  // The checks below read the work tree and the commit takes the index, so the two must be equal.
  refuse(
    'Not added yet (`git add` or remove):',
    splitNul(
      gitRaw(cwd, [
        'ls-files',
        '-mdo',
        '--exclude-standard',
        '--deduplicate',
        '-z',
      ]),
    ),
  );
  const changed = new Set(
    splitNul(gitRaw(cwd, ['diff', '--cached', '--name-only', '-z', 'HEAD'])),
  );
  const marked = spawnSync('git', ['grep', '--cached', '-lzE', MARKER], {
    cwd,
    encoding: 'utf8',
  });
  refuse(
    'Conflict markers left:',
    splitNul(marked.stdout).filter((file) => changed.has(file)),
  );

  for (const command of checks) {
    write(`$ ${command}`);
    const { status } = spawnSync(command, {
      cwd,
      shell: true,
      stdio: 'inherit',
    });
    if (status !== 0) {
      throw new Error(`\`${command}\` failed. Nothing was committed.`);
    }
  }

  runGit(cwd, ['commit', '--no-edit', '--cleanup=strip']);
  write(
    gitRaw(cwd, ['log', '-1', '--format=Committed %h with parents %p: %s']),
  );
}
