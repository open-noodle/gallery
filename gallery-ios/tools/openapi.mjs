// Swift models and calls for the server's API, from the OpenAPI document. A port of the Android app's own generator
// (gallery-android/build-logic/.../OpenApi.kt), for the same reasons: other generators give an absent and a null field the
// same value and turn an enum value they do not know into a failure.
//
// - Enum: a struct over the wire value, so a value from a newer server is kept and can be sent back.
// - Nullable, required or not: `Field<T>`, which is absent, null or a value. Optional only: `T?`.
// - Not generated: calls that are not JSON in and out; those belong to the upload, image and sync code.
//
//   node gallery-ios/tools/openapi.mjs [spec] [out]
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const JSON_TYPE = 'application/json';
/** Answers are streams or redirects although the document says nothing about a body. */
const STREAMING = new Set(['getSyncStream', 'redirectOAuthToMobile']);
const KEYWORDS = new Set(
  (
    'associatedtype class deinit enum extension fileprivate func import init inout internal let open operator private ' +
    'precedencegroup protocol public rethrows static struct subscript typealias var break case catch continue default defer ' +
    'do else fallthrough for guard if in repeat return throw switch where while Any as await false is nil self Self super ' +
    'throws true try Type Protocol'
  ).split(' '),
);

const literal = (text) => JSON.stringify(`${text}`);
const upper = (text) => text.charAt(0).toUpperCase() + text.slice(1);
const lower = (text) => text.charAt(0).toLowerCase() + text.slice(1);
const words = (text) => `${text}`.split(/[^A-Za-z0-9]+/).filter(Boolean);

export function identifier(name) {
  let id = `${name}`.replace(/[^A-Za-z0-9_]/g, '_');
  if (/^[0-9]/.test(id)) id = `_${id}`;
  return id;
}
const quoted = (id) => (KEYWORDS.has(id) ? `\`${id}\`` : id);

function enumConstant(value) {
  // IMAGE becomes image, LIVE_PHOTO livePhoto.
  const plain = words(value).map((w) => (/^[A-Z0-9]+$/.test(w) ? w.toLowerCase() : w));
  let name = lower(plain.map(upper).join('')) || 'empty';
  if (/^[0-9]/.test(name)) name = `_${name}`;
  // "known", "isKnown" and "rawValue" are taken by the struct itself.
  if (['known', 'isKnown', 'rawValue', 'hash', 'description'].includes(name)) name += '_';
  return `${value}`.startsWith('-') ? `minus${upper(name)}` : name;
}

/**
 * OpenAPI 3.1 says "nullable" as `type: [T, "null"]` or `anyOf: [S, {type: "null"}]`; 3.0 said `nullable: true`. Both become
 * the 3.0 form, so a document of either version gives the same Swift.
 */
export function nullableAsOpenApi30(node) {
  if (Array.isArray(node)) return node.map(nullableAsOpenApi30);
  if (!node || typeof node !== 'object') return node;
  let out = Object.fromEntries(Object.entries(node).map(([k, v]) => [k, nullableAsOpenApi30(v)]));
  if (Array.isArray(out.type)) {
    const types = out.type.filter((t) => t !== 'null');
    if (types.length !== 1) throw new Error(`openapi: a type of ${JSON.stringify(out.type)} is not supported`);
    out = { ...out, type: types[0], ...(types.length < out.type.length ? { nullable: true } : {}) };
  }
  const isNull = (s) => s && s.type === 'null' && Object.keys(s).length === 1;
  if (Array.isArray(out.anyOf) && out.anyOf.some(isNull)) {
    const rest = out.anyOf.filter((s) => !isNull(s));
    const { anyOf: _, ...outer } = out;
    out =
      rest.length === 1
        ? rest[0].$ref
          ? { ...outer, allOf: rest, nullable: true }
          : { ...outer, ...rest[0], nullable: true }
        : { ...outer, anyOf: rest, nullable: true };
  }
  return out;
}

export function generate(document) {
  const spec = nullableAsOpenApi30(document);
  const schemas = spec.components?.schemas ?? {};
  let nested = new Map();

  function enumStruct(name, schema) {
    const wire = schema.type === 'integer' ? 'Int' : 'String';
    const names = schema['x-enum-varnames'] ?? [];
    const used = new Set();
    const constants = schema.enum.map((value, i) => {
      let constant = enumConstant(names[i] ?? value);
      while (used.has(constant)) constant += '_';
      used.add(constant);
      return [quoted(constant), wire === 'Int' ? `${value}` : literal(value)];
    });
    return [
      `  public struct ${name}: RawRepresentable, Hashable, Codable, Sendable {`,
      `    public let rawValue: ${wire}`,
      `    public init(rawValue: ${wire}) { self.rawValue = rawValue }`,
      ...constants.map(([c, v]) => `    public static let ${c} = ${name}(rawValue: ${v})`),
      `    public static let known: Set<${name}> = [${constants.map(([c]) => `.${c}`).join(', ')}]`,
      `    /// False for a value this version of the app does not know.`,
      `    public var isKnown: Bool { Self.known.contains(self) }`,
      `  }`,
      '',
    ].join('\n');
  }

  function type(schema, inlineName) {
    if (schema.$ref) return schema.$ref.split('/').pop();
    if (schema.allOf?.length === 1) return type(schema.allOf[0], inlineName);
    if (schema.enum || (schema.type === 'object' && schema.properties)) {
      nested.set(inlineName, declaration(inlineName, schema));
      return inlineName;
    }
    switch (schema.type) {
      case 'string': return 'String';
      case 'boolean': return 'Bool';
      case 'integer': return 'Int';
      case 'number': return 'Double';
      case 'array': return `[${item(schema.items ?? {}, `${inlineName}Item`)}]`;
      case 'object':
        return schema.additionalProperties && typeof schema.additionalProperties === 'object'
          ? `[String: ${item(schema.additionalProperties, `${inlineName}Value`)}]`
          : '[String: JSONValue]';
      default: return 'JSONValue'; // {} and anyOf
    }
  }
  const item = (schema, name) => type(schema, name) + (schema.nullable ? '?' : '');

  function struct(name, schema) {
    const required = new Set(schema.required ?? []);
    const entries = Object.entries(schema.properties);
    if (entries.length === 0) return `  public typealias ${name} = [String: JSONValue]\n`;
    const fields = entries.map(([key, property]) => {
      const base = type(property, name + upper(key).replace(/[^A-Za-z0-9]/g, ''));
      const id = identifier(key);
      const [swift, fallback] = property.nullable
        ? [`Field<${base}>`, required.has(key) ? '.null' : '.absent']
        : required.has(key) ? [base, null] : [`${base}?`, 'nil'];
      return { key, id, swift, fallback };
    });
    const ordered = [...fields.filter((f) => f.fallback === null), ...fields.filter((f) => f.fallback !== null)];
    const lines = [
      `  public struct ${name}: Codable, Hashable, Sendable {`,
      ...fields.map((f) => `    public var ${quoted(f.id)}: ${f.swift}`),
      `    public init(${ordered.map((f) => `${quoted(f.id)}: ${f.swift}${f.fallback === null ? '' : ` = ${f.fallback}`}`).join(', ')}) {`,
      ...fields.map((f) => `      self.${quoted(f.id)} = ${quoted(f.id)}`),
      '    }',
    ];
    if (fields.some((f) => f.id !== f.key)) {
      lines.push('    private enum CodingKeys: String, CodingKey {', ...fields.map((f) => `      case ${quoted(f.id)} = ${literal(f.key)}`), '    }');
    }
    lines.push('  }', '');
    return lines.join('\n');
  }

  function declaration(name, schema) {
    if (schema.enum) return enumStruct(name, schema);
    if (schema.type === 'object' && schema.properties) return struct(name, schema);
    return `  public typealias ${name} = ${type(schema, `${name}Inline`)}\n`;
  }

  const models = [];
  for (const [name, schema] of Object.entries(schemas)) {
    nested = new Map();
    models.push(declaration(name, schema), ...nested.values());
  }

  // Calls
  const operations = Object.entries(spec.paths ?? {}).flatMap(([path, methods]) =>
    Object.entries(methods).filter(([, node]) => node.operationId).map(([method, node]) => ({ id: node.operationId, method: method.toUpperCase(), path, node })),
  );
  const successes = (node) => Object.entries(node.responses ?? {}).filter(([code]) => code.startsWith('2')).map(([, r]) => r);
  const isJson = (o) =>
    !STREAMING.has(o.id) &&
    Object.keys(o.node.requestBody?.content ?? {}).every((t) => t === JSON_TYPE) &&
    successes(o.node).every((r) => Object.keys(r.content ?? {}).every((t) => t === JSON_TYPE));

  function parameterType(p) {
    const schema = p.schema ?? {};
    // Enums declared in place in a parameter are sent as their plain value.
    if (schema.enum) return schema.type === 'integer' ? 'Int' : 'String';
    if (schema.type === 'array' && schema.items?.enum) return '[String]';
    return qualified(type(schema, 'JSONValue'));
  }
  const qualified = (t) => t.replace(/\b([A-Z]\w*)\b/g, (n) => (['String', 'Bool', 'Int', 'Double', 'JSONValue', 'Field'].includes(n) ? n : `DTO.${n}`));

  function call(o) {
    const parameters = [...(o.node.parameters ?? [])].filter((p) => p.in !== 'header').sort((a, b) => (a.required === true ? 0 : 1) - (b.required === true ? 0 : 1));
    const body = o.node.requestBody?.content?.[JSON_TYPE]?.schema;
    const bodyType = body && qualified(type(body, 'JSONValue'));
    const answer = successes(o.node)[0]?.content?.[JSON_TYPE]?.schema;
    const answerType = answer && qualified(type(answer, 'JSONValue'));
    const argument = (p, optional) => `${quoted(identifier(p.name))}: ${parameterType(p)}${optional ? '? = nil' : ''}`;
    const args = [
      ...parameters.filter((p) => p.required === true).map((p) => argument(p, false)),
      ...(bodyType ? [`body: ${bodyType}`] : []),
      ...parameters.filter((p) => p.required !== true).map((p) => argument(p, true)),
    ];
    const path = o.path.split('/').filter(Boolean).map((segment) => {
      if (!segment.startsWith('{')) return literal(segment);
      const p = parameters.find((x) => x.name === segment.slice(1, -1));
      const id = quoted(identifier(p.name));
      return parameterType(p) === 'String' ? id : `queryText(${id})`;
    });
    const query = parameters.filter((p) => p.in === 'query');
    const request = [`method: "${o.method}"`, `path: [${path.join(', ')}]`];
    if (query.length) request.push(`query: [${query.map((p) => `(${literal(p.name)}, queryValue(${quoted(identifier(p.name))}))`).join(', ')}]`);
    if (bodyType) request.push('body: try caller.encode(body)');
    return [
      `  public func ${quoted(identifier(o.id))}(${args.join(', ')}) async throws${answerType ? ` -> ${answerType}` : ''} {`,
      `    try await caller.${answerType ? 'fetch' : 'send'}(ApiRequest(${request.join(', ')}))`,
      '  }',
    ].join('\n');
  }

  const json = operations.filter(isJson);
  const groups = new Map();
  for (const o of json) {
    const name = `${words(o.node.tags[0]).map(upper).join('')}API`;
    groups.set(name, [...(groups.get(name) ?? []), o]);
  }
  const header = '// Generated from open-api/immich-openapi-specs.json by gallery-ios/tools/openapi.mjs.\n';
  const files = {};
  const size = 60;
  for (let i = 0; i * size < models.length; i++) {
    files[`Models${i}.swift`] = `${header}\nextension DTO {\n${models.slice(i * size, (i + 1) * size).join('\n')}}\n`;
  }
  for (const [name, calls] of groups) {
    files[`${name}.swift`] =
      `${header}import CoreHTTP\n\npublic struct ${name}: Sendable {\n  let caller: ApiCaller\n  public init(_ caller: ApiCaller) { self.caller = caller }\n\n${calls.map(call).join('\n\n')}\n}\n`;
  }
  const skipped = operations.filter((o) => !isJson(o)).map((o) => o.id);
  files['Skipped.swift'] = `${header}\n/// Operations that are not JSON in and out.\npublic let skippedOperations: Set<String> = [\n${skipped.map((s) => `  ${literal(s)},`).join('\n')}\n]\n`;
  return files;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const here = dirname(fileURLToPath(import.meta.url));
  const spec = JSON.parse(readFileSync(process.argv[2] ?? join(here, '../../open-api/immich-openapi-specs.json'), 'utf8'));
  const out = process.argv[3] ?? join(here, '../Sources/CoreREST/Generated');
  mkdirSync(out, { recursive: true });
  for (const [name, text] of Object.entries(generate(spec))) {
    const path = join(out, name);
    let old;
    try { old = readFileSync(path, 'utf8'); } catch {}
    if (old !== text) writeFileSync(path, text);
  }
}
