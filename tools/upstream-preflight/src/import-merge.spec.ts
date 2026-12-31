import { describe, expect, it } from 'vitest';
import { mergeImports, parseStatement } from './import-merge';

describe('parseStatement', () => {
  it('parses named, default, namespace, type-only and side-effect forms', () => {
    expect(
      parseStatement("import { A, B as C } from 'src/enum';"),
    ).toMatchObject({
      module: 'src/enum',
      typeOnly: false,
      named: ['A', 'B as C'],
    });
    expect(
      parseStatement("import type { JobOf } from 'src/types';"),
    ).toMatchObject({
      typeOnly: true,
      named: ['JobOf'],
    });
    expect(parseStatement("import * as fs from 'node:fs';")).toMatchObject({
      namespaceName: 'fs',
    });
    expect(parseStatement("import React from 'react';")).toMatchObject({
      defaultName: 'React',
    });
    expect(parseStatement("import 'reflect-metadata';")).toMatchObject({
      sideEffectOnly: true,
    });
  });

  it('refuses anything that is not an import', () => {
    expect(parseStatement('export const x = 1;')).toBeNull();
    expect(parseStatement('const y = 2;')).toBeNull();
  });
});

describe('mergeImports', () => {
  const file = (...lines: string[]) => [...lines, '', 'run();', ''].join('\n');
  const merge = (base: string, ours: string, theirs: string) => {
    const merged = mergeImports(base, ours, theirs);
    if (!merged) return null;
    // the same block everywhere, so the text merge that follows cannot conflict on it
    expect(new Set([merged.base, merged.ours, merged.theirs]).size).toBe(1);
    return merged.ours.replace(/\n\nrun\(\);\n$/, '').split('\n');
  };

  it('takes what each side added', () => {
    expect(
      merge(
        file("import { A } from 'src/m';"),
        file("import { A, Fork } from 'src/m';", "import { G } from 'src/g';"),
        file("import { A, New } from 'src/m';", "import { H } from 'src/h';"),
      ),
    ).toEqual([
      "import { A, Fork, New } from 'src/m';",
      "import { G } from 'src/g';",
      "import { H } from 'src/h';",
    ]);
  });

  it('does not bring back an import one side removed', () => {
    expect(
      merge(
        file("import { A, Old } from 'src/m';", "import { X } from 'src/x';"),
        file("import { A, Old, Fork } from 'src/m';"),
        file("import { A } from 'src/m';", "import { X } from 'src/x';"),
      ),
    ).toEqual(["import { A, Fork } from 'src/m';"]);
  });

  it('follows a module Immich moved and names what is no longer imported', () => {
    const base = file("import { A, Gone } from '$lib/m';");
    const merged = mergeImports(
      base,
      file("import { A, Gone, Fork } from '$lib/m';"),
      file("import { A } from '#lib/m';"),
    );
    expect(merged?.ours).toBe(
      file("import { Fork } from '$lib/m';", "import { A } from '#lib/m';"),
    );
    expect(merged?.dropped).toEqual(['Gone']);
  });

  it('reads `import type { A }` and `{ type A }` as the same name, and follows the side that needs the value', () => {
    expect(
      merge(
        file("import type { A, B } from 'src/m';"),
        file("import { type A, type B, fork } from 'src/m';"),
        file("import { A, type B } from 'src/m';"),
      ),
    ).toEqual(["import { type B, fork, A } from 'src/m';"]);
  });

  it('never writes a default and named types into one `import type`', () => {
    expect(
      merge(
        file("import type D from 'm';"),
        file("import type D from 'm';", "import { F } from 'f';"),
        file("import type D from 'm';", "import type { T } from 'm';"),
      ),
    ).toEqual([
      "import type D from 'm';",
      "import { F } from 'f';",
      "import type { T } from 'm';",
    ]);
  });

  it("keeps our statements' text and the comments of both sides", () => {
    expect(
      merge(
        file("import { A } from 'a';"),
        file(
          "import { A } from 'a';",
          '// gallery-fork: loads the fork styles',
          "import './fork.css';",
          'import {',
          '  B,',
          "} from 'b';",
        ),
        file(
          "import { A } from 'a';",
          '/* eslint-disable-next-line */',
          "import { C } from 'c';",
        ),
      ),
    ).toEqual([
      "import { A } from 'a';",
      '// gallery-fork: loads the fork styles',
      "import './fork.css';",
      'import {',
      '  B,',
      "} from 'b';",
      '/* eslint-disable-next-line */',
      "import { C } from 'c';",
    ]);
  });

  it('keeps a comment behind an import, and refuses when the import has to be rewritten', () => {
    const base = file("import { A } from 'a';", "import 's'; // styles");
    expect(
      merge(
        base,
        file(
          "import { A } from 'a';",
          "import 's'; // styles",
          "import { F } from 'f';",
        ),
        base,
      ),
    ).toEqual([
      "import { A } from 'a';",
      "import 's'; // styles",
      "import { F } from 'f';",
    ]);
    expect(
      merge(
        file("import { A } from 'a'; // why"),
        file("import { A } from 'a'; // why"),
        file("import { A, B } from 'a'; // why"),
      ),
    ).toBeNull();
  });

  it('does not take `import(…)` or a property called `import` for an import between code', () => {
    const base = [
      "import { A } from 'a';",
      '',
      'load({',
      '  import: (file) => import(file),',
      '});',
      '',
    ].join('\n');
    expect(mergeImports(base, `import 'x';\n${base}`, base)?.theirs).toBe(
      `import 'x';\n${base}`,
    );
  });

  it('keeps the indentation of a Svelte script', () => {
    const svelte = (...imports: string[]) =>
      ['<script lang="ts">', ...imports, '</script>', '<p />'].join('\n');
    expect(
      mergeImports(
        svelte("  import A from './A.svelte';"),
        svelte(
          "  import A from './A.svelte';",
          "  import B from './B.svelte';",
        ),
        svelte(
          "  import A from './A.svelte';",
          "  import C from './C.svelte';",
        ),
      )?.theirs,
    ).toBe(
      svelte(
        "  import A from './A.svelte';",
        "  import B from './B.svelte';",
        "  import C from './C.svelte';",
      ),
    );
  });

  const plain = file("import { A } from 'a';");
  it.each([
    [
      'code between the imports',
      file("import { A } from 'a';", "vi.mock('a');", "import { B } from 'b';"),
      plain,
    ],
    ['a file without imports', 'run();\n', plain],
    [
      'two answers for one local name',
      file("import { A } from 'a';", "import { X } from 'x';"),
      file("import { A } from 'a';", "import { X } from 'y';"),
    ],
    [
      'a comment that would be lost',
      plain,
      file('import {', '  A, // keep me', "} from 'a';"),
    ],
    [
      'a comment on a name that joins our statement',
      file("import { A, B } from 'a';"),
      file("import { A } from 'a';", '// why C', "import { C } from 'a';"),
    ],
    [
      'an import removed here and turned into a type there',
      file("import { B } from 'b';"),
      file("import { type A } from 'a';"),
    ],
    [
      'an import for its effect that Immich adds, whose place counts',
      file("import { A, Fork } from 'a';"),
      file("import 'first.css';", "import { A } from 'a';"),
    ],
    [
      'an import with attributes',
      file("import x from './x.json' with { type: 'json' };", 'const y = 1;'),
      plain,
    ],
  ])('leaves the file alone: %s', (_reason, ours, theirs) => {
    expect(mergeImports(plain, ours, theirs)).toBeNull();
  });

  it('leaves the file alone when Immich moved an import that is there for its effect', () => {
    expect(
      mergeImports(
        file("import 'a.css';", "import { A } from 'm';"),
        file("import 'a.css';", "import { A, Fork } from 'm';"),
        file("import { A } from 'm';", "import 'a.css';"),
      ),
    ).toBeNull();
  });

  it('leaves the file alone when the blocks sit in different Svelte scripts', () => {
    const instance = "<script>\nimport A from 'a';\n</script>";
    const module = "<script module>\nimport A from 'a';\n</script>";
    expect(mergeImports(instance, module, instance)).toBeNull();
  });
});

describe('parseStatement refuses statements squished onto one physical line', () => {
  it('refuses two full import statements matched as one (the reviewer-found case)', () => {
    expect(
      parseStatement(
        "import { A } from 'src/m'; import { Lost } from 'src/m';",
      ),
    ).toBeNull();
  });

  it('refuses an illegal named specifier that does not start with a letter', () => {
    expect(parseStatement("import { A, 3bad } from 'src/m';")).toBeNull();
  });

  it('still parses every legal form (does not over-reject)', () => {
    expect(parseStatement("import type { A } from 'src/m';")).toMatchObject({
      typeOnly: true,
      named: ['A'],
    });
    expect(
      parseStatement("import { type A, B as C } from 'src/m';"),
    ).toMatchObject({
      named: ['type A', 'B as C'],
    });
    expect(
      parseStatement("import { default as D } from 'src/m';"),
    ).toMatchObject({
      named: ['default as D'],
    });
    expect(parseStatement("import X, { Y } from 'src/m';")).toMatchObject({
      defaultName: 'X',
      named: ['Y'],
    });
    expect(parseStatement("import * as ns from 'node:fs';")).toMatchObject({
      namespaceName: 'ns',
    });
    expect(parseStatement("import 'reflect-metadata';")).toMatchObject({
      sideEffectOnly: true,
    });
    expect(
      parseStatement("import {\n  A,\n  B,\n} from 'src/m';"),
    ).toMatchObject({
      named: ['A', 'B'],
    });
  });
});
