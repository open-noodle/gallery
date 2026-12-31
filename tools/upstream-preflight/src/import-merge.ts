export interface ParsedStatement {
  module: string;
  typeOnly: boolean;
  defaultName?: string;
  namespaceName?: string;
  named: string[];
  sideEffectOnly: boolean;
}

const FROM_FORM =
  /^import\s+(?<body>[\s\S]*?)\s*from\s*['"](?<module>[^'"]+)['"]\s*;?$/;
const BARE_FORM = /^import\s*['"](?<module>[^'"]+)['"]\s*;?$/;
/** A legal `{ … }` binding: optional `type`, an identifier or `default`, optional `as <ident>`. */
const NAMED_SPECIFIER =
  /^(?:type\s+)?(?:[A-Za-z_$][\w$]*|default)(?:\s+as\s+[A-Za-z_$][\w$]*)?$/;
/** A static import statement, not `import(…)`, `import.meta` or a property called `import`. */
const IMPORT_START = /^\s*import(?:\s+[\w$]|\s*[*{'"])/;
/** The last line of a statement, with an optional comment behind it. */
const STATEMENT_END = /(?<=['"]\s*;?)\s*(?<comment>\/\/.*)?$/;

export function parseStatement(text: string): ParsedStatement | null {
  const flat = text.trim();

  const bare = BARE_FORM.exec(flat);
  if (bare?.groups) {
    return {
      module: bare.groups.module,
      typeOnly: false,
      named: [],
      sideEffectOnly: true,
    };
  }

  const match = FROM_FORM.exec(flat);
  if (!match?.groups) return null;

  const module = match.groups.module;
  let body = match.groups.body.trim();
  // A single import's body can never contain a statement terminator. If it does, the lazy
  // FROM_FORM regex backtracked past an embedded `;` to find a later `from '...'` — i.e. two (or
  // more) statements were squished onto one physical line and matched as one. Refuse rather than
  // silently absorb the extra statement's tail into this one's specifier list.
  if (body.includes(';')) return null;
  let typeOnly = false;
  if (/^type\s+(?!,)/.test(body)) {
    typeOnly = true;
    body = body.slice(4).trim();
  }

  let defaultName: string | undefined;
  let namespaceName: string | undefined;
  const named: string[] = [];

  const braceStart = body.indexOf('{');
  const head = (braceStart === -1 ? body : body.slice(0, braceStart))
    .replace(/,\s*$/, '')
    .trim();
  if (head.length > 0) {
    const namespace = /^\*\s+as\s+([A-Za-z_$][\w$]*)$/.exec(head);
    if (namespace) {
      namespaceName = namespace[1];
    } else if (/^[A-Za-z_$][\w$]*$/.test(head)) {
      defaultName = head;
    } else {
      return null;
    }
  }

  if (braceStart !== -1) {
    const braceEnd = body.lastIndexOf('}');
    if (braceEnd < braceStart) return null;
    for (const piece of body.slice(braceStart + 1, braceEnd).split(',')) {
      const specifier = piece.trim().replace(/\s+/g, ' ');
      if (specifier.length === 0) continue;
      if (!NAMED_SPECIFIER.test(specifier)) return null;
      named.push(specifier);
    }
  }

  return {
    module,
    typeOnly,
    defaultName,
    namespaceName,
    named,
    sideEffectOnly: false,
  };
}

export function renderStatement(statement: ParsedStatement): string {
  if (statement.sideEffectOnly) return `import '${statement.module}';`;

  const clauses: string[] = [];
  if (statement.defaultName) clauses.push(statement.defaultName);
  if (statement.namespaceName) clauses.push(`* as ${statement.namespaceName}`);
  if (statement.named.length > 0)
    clauses.push(`{ ${statement.named.join(', ')} }`);

  const prefix = statement.typeOnly ? 'import type' : 'import';
  return `${prefix} ${clauses.join(', ')} from '${statement.module}';`;
}

/** One name a file imports. `form` says how: `import X`, `import * as X`, `import { X }` or `import 'm'`. */
interface Binding {
  module: string;
  form: 'default' | 'namespace' | 'named' | 'side-effect';
  /** As written, without `type`: `A` or `A as B`. */
  name: string;
  type: boolean;
}

interface Statement {
  parsed: ParsedStatement;
  bindings: Binding[];
  /** The statement's own lines. */
  text: string;
  /** Blank lines and comments between the previous statement and this one. */
  lead: string[];
  /** The comments in `lead`, and the one behind the statement. */
  comments: string[];
}

interface ImportBlock {
  before: string[];
  statements: Statement[];
  after: string[];
}

const keyOf = (binding: Binding) =>
  [binding.module, binding.form, binding.name].join('\0');

const localName = (binding: Binding) =>
  binding.form === 'side-effect' ? '' : binding.name.split(' as ').at(-1)!;

function bindingsOf(statement: ParsedStatement): Binding[] {
  const { module, typeOnly } = statement;
  if (statement.sideEffectOnly) {
    return [{ module, form: 'side-effect', name: '', type: false }];
  }
  const bindings: Binding[] = [];
  if (statement.defaultName) {
    bindings.push({
      module,
      form: 'default',
      name: statement.defaultName,
      type: typeOnly,
    });
  }
  if (statement.namespaceName) {
    bindings.push({
      module,
      form: 'namespace',
      name: statement.namespaceName,
      type: typeOnly,
    });
  }
  for (const specifier of statement.named) {
    const name = specifier.replace(/^type (?!as\b)/, '');
    bindings.push({
      module,
      form: 'named',
      name,
      type: typeOnly || name !== specifier,
    });
  }
  return bindings;
}

/** Finds the file's import block. Null if there is none, or if anything but comments sits between imports. */
function findImportBlock(source: string): ImportBlock | null {
  const lines = source.split('\n');
  const start = lines.findIndex((line) => IMPORT_START.test(line));
  if (start === -1) return null;

  const statements: Statement[] = [];
  let end = start;
  let lead: string[] = [];
  let index = start;
  while (index < lines.length) {
    const line = lines[index].trim();
    if (line === '' || line.startsWith('//')) {
      lead.push(lines[index]);
      index += 1;
      continue;
    }
    if (line.startsWith('/*')) {
      while (index < lines.length && !lines[index].includes('*/')) {
        lead.push(lines[index]);
        index += 1;
      }
      if (index === lines.length || !lines[index].trim().endsWith('*/')) {
        return null;
      }
      lead.push(lines[index]);
      index += 1;
      continue;
    }
    if (!IMPORT_START.test(line)) break;

    const from = index;
    while (index < lines.length && !STATEMENT_END.test(lines[index])) {
      index += 1;
    }
    const text = lines.slice(from, index + 1).join('\n');
    const parsed = parseStatement(text.replace(STATEMENT_END, ''));
    if (!parsed) return null;
    const comments = [...lead, STATEMENT_END.exec(text)?.groups?.comment ?? '']
      .map((comment) => comment.trim())
      .filter(Boolean);
    statements.push({
      parsed,
      bindings: bindingsOf(parsed),
      text,
      lead,
      comments,
    });
    lead = [];
    index += 1;
    end = index;
  }

  const after = lines.slice(end);
  if (after.some((line) => IMPORT_START.test(line))) return null;
  return { before: lines.slice(0, start), statements, after };
}

/** Svelte: which script tag the block sits in, so a block in `<script module>` never merges with another. */
const scriptTag = (block: ImportBlock) =>
  block.before.findLast((line) => line.includes('<script'))?.trim();

export interface MergedImports {
  base: string;
  ours: string;
  theirs: string;
  /** Local names one side stopped importing. The merged file must not use them any more. */
  dropped: string[];
}

/**
 * Three-way merge of the import block as a set of names: every name either side has, minus the names one side
 * removed from the base. The same block goes into all three texts, so a text merge of them afterwards can only
 * conflict on the code below. Null means "leave this file to the text merge": no import block on one side, code
 * between the imports, a comment that would be lost, or two answers for one name.
 */
export function mergeImports(
  base: string,
  ours: string,
  theirs: string,
): MergedImports | null {
  const blocks = [base, ours, theirs].map((text) => findImportBlock(text));
  if (blocks.includes(null)) return null;
  const [baseBlock, ourBlock, theirBlock] = blocks as ImportBlock[];
  if (
    scriptTag(baseBlock) !== scriptTag(ourBlock) ||
    scriptTag(baseBlock) !== scriptTag(theirBlock)
  ) {
    return null;
  }

  // Our order is kept, so where Immich moved an import that is there for its effect, or one around it, a person decides.
  const order = (block: ImportBlock, other: ImportBlock) =>
    block.statements
      .map(({ parsed }) => parsed.module)
      .filter((module) =>
        other.statements.some(({ parsed }) => parsed.module === module),
      )
      .join('\n');
  if (
    baseBlock.statements.some(({ parsed }) => parsed.sideEffectOnly) &&
    order(baseBlock, theirBlock) !== order(theirBlock, baseBlock)
  ) {
    return null;
  }

  const merged = mergeBindings(baseBlock, ourBlock, theirBlock);
  if (!merged) return null;
  const lines = renderBlock(merged, ourBlock, theirBlock);

  // Comments follow the same rule as names: all of them, minus what one side removed.
  const [inBase, inOurs, inTheirs] = [baseBlock, ourBlock, theirBlock].map(
    ({ statements }) => new Set(statements.flatMap(({ comments }) => comments)),
  );
  const rendered = lines.join('\n');
  const isLost = (comment: string) =>
    !rendered.includes(comment) &&
    (!inBase.has(comment) || (inOurs.has(comment) && inTheirs.has(comment)));
  if ([...inOurs, ...inTheirs].some(isLost)) return null;

  const locals = [...merged.values()].map(localName).filter(Boolean);
  if (new Set(locals).size !== locals.length) return null;

  const withBlock = ({ before, after }: ImportBlock) =>
    [...before, ...lines, ...after].join('\n');
  return {
    base: withBlock(baseBlock),
    ours: withBlock(ourBlock),
    theirs: withBlock(theirBlock),
    dropped: [
      ...new Set(
        [baseBlock, ourBlock, theirBlock]
          .flatMap(({ statements }) => statements)
          .flatMap(({ bindings }) => bindings)
          .map(localName)
          .filter((name) => name && !locals.includes(name)),
      ),
    ],
  };
}

function mergeBindings(
  base: ImportBlock,
  ours: ImportBlock,
  theirs: ImportBlock,
): Map<string, Binding> | null {
  const [inBase, inOurs, inTheirs] = [base, ours, theirs].map(
    ({ statements }) =>
      new Map(
        statements
          .flatMap(({ bindings }) => bindings)
          .map((binding) => [keyOf(binding), binding]),
      ),
  );
  const merged = new Map<string, Binding>();
  for (const key of new Set([...inOurs.keys(), ...inTheirs.keys()])) {
    const [was, our, their] = [inBase, inOurs, inTheirs].map((side) =>
      side.get(key),
    );
    if (our && their) {
      // Both import it: `type` follows the side that changed it. A name new on both sides is a value if either
      // side needs the value.
      const type = was
        ? our.type === was.type
          ? their.type
          : our.type
        : our.type && their.type;
      merged.set(key, { ...our, type });
      continue;
    }
    const present = (our ?? their)!;
    if (!was) {
      // Loaded for its effect, so its place counts, and what is added here goes to the end.
      if (!our && present.form === 'side-effect') return null;
      merged.set(key, present);
    } else if (was.type !== present.type) {
      return null; // one side removed it, the other changed how it is imported
    }
  }
  return merged;
}

/** Keeps our statements and their comments where they are, then adds what only their side brings. */
function renderBlock(
  merged: Map<string, Binding>,
  ours: ImportBlock,
  theirs: ImportBlock,
): string[] {
  const pending = new Map(merged);
  const kept: {
    statement: Statement;
    bindings: Binding[];
    changed: boolean;
  }[] = [];
  for (const statement of ours.statements) {
    const bindings = statement.bindings.filter(
      (binding) => pending.get(keyOf(binding))?.type === binding.type,
    );
    for (const binding of bindings) pending.delete(keyOf(binding));
    if (bindings.length === 0) continue;
    kept.push({
      statement,
      bindings,
      changed: bindings.length !== statement.bindings.length,
    });
  }

  const indent = /^\s*/.exec(ours.statements[0].text)![0];
  const added: string[] = [];
  for (const { bindings, lead } of theirs.statements) {
    const fresh = bindings
      .map((binding) => pending.get(keyOf(binding)))
      .filter((binding) => binding !== undefined);
    if (fresh.length === 0) continue;
    for (const binding of fresh) pending.delete(keyOf(binding));

    const host = kept.find(
      ({ statement: { parsed } }) =>
        parsed.module === fresh[0].module &&
        !parsed.sideEffectOnly &&
        !parsed.namespaceName &&
        !(parsed.typeOnly && parsed.defaultName) && // `import type D, { X }` is not legal
        fresh.every(
          ({ form, type }) => form === 'named' && (type || !parsed.typeOnly),
        ),
    );
    if (host) {
      host.bindings.push(...fresh);
      host.changed = true;
    } else {
      added.push(
        ...lead.filter((line) => line.trim() !== ''),
        indent + renderBindings(fresh),
      );
    }
  }

  return [
    ...kept.flatMap(({ statement, bindings, changed }) => [
      ...statement.lead,
      changed ? indent + renderBindings(bindings) : statement.text,
    ]),
    ...added,
  ];
}

/** One statement for these bindings, all of one module. */
function renderBindings(bindings: Binding[]): string {
  const typeOnly = bindings.every(({ type }) => type);
  const nameOf = (form: Binding['form']) =>
    bindings.find((binding) => binding.form === form)?.name;
  return renderStatement({
    module: bindings[0].module,
    typeOnly,
    defaultName: nameOf('default'),
    namespaceName: nameOf('namespace'),
    named: bindings
      .filter(({ form }) => form === 'named')
      .map(({ name, type }) => (type && !typeOnly ? `type ${name}` : name)),
    sideEffectOnly: bindings[0].form === 'side-effect',
  });
}
