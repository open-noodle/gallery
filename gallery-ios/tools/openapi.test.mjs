// node --test gallery-ios/tools/
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { generate } from './openapi.mjs';

const ref = (name) => ({ $ref: `#/components/schemas/${name}` });
const body = (schema) => ({ content: { 'application/json': { schema } } });
const files = generate({
  paths: {
    '/things/{id}': {
      get: {
        operationId: 'getThing', tags: ['Things (admin)'],
        parameters: [
          { name: 'withX', in: 'query', required: false, schema: { type: 'boolean' } },
          { name: 'id', in: 'path', required: true, schema: { type: 'string', format: 'uuid' } },
        ],
        responses: { 200: body(ref('Thing')) },
      },
      put: {
        operationId: 'updateThing', tags: ['Things (admin)'], responses: { 204: {} }, requestBody: body(ref('Thing')),
        parameters: [{ name: 'id', in: 'path', required: true, schema: { type: 'string' } }],
      },
    },
    '/upload': { post: { operationId: 'upload', tags: ['Things (admin)'], responses: { 201: {} }, requestBody: { content: { 'multipart/form-data': { schema: {} } } } } },
    '/sync/stream': { post: { operationId: 'getSyncStream', tags: ['Sync'], responses: { 200: {} } } },
  },
  components: {
    schemas: {
      Kind: { type: 'string', enum: ['image', 'live-photo', '3gp', 'default', 'IN_TIMELINE'] },
      Level: { type: 'integer', enum: [1, 2], 'x-enum-varnames': ['One', 'Two'] },
      Things: { type: 'array', items: ref('Thing') },
      Thing: {
        type: 'object', required: ['id', 'owner', 'kind'],
        properties: {
          id: { type: 'string' }, owner: { nullable: true, allOf: [ref('Level')] }, kind: ref('Kind'), note: { type: 'string' },
          album: { type: 'string', nullable: true }, mode: { type: 'string', enum: ['a'] },
          free: { type: 'object', additionalProperties: { type: 'integer' } }, any: {}, 'odd-name': { type: 'string' }, self: { type: 'string' },
        },
      },
    },
  },
});
const has = (line, file) => assert.ok(files[file].split('\n').some((l) => l.trim() === line), `${line}\nin\n${files[file]}`);

test('required, optional and nullable fields have different types', () => {
  for (const line of [
    'public var id: String', 'public var owner: Field<Level>', 'public var kind: Kind', 'public var note: String?',
    'public var album: Field<String>', 'public var mode: ThingMode?', 'public var free: [String: Int]?', 'public var any: JSONValue?',
    'public var `self`: String?', 'case odd_name = "odd-name"',
  ]) has(line, 'Models0.swift');
  assert.match(files['Models0.swift'], /owner: Field<Level> = \.null, .*album: Field<String> = \.absent/);
});

test('enums keep the wire value', () => {
  for (const line of [
    'public struct Kind: RawRepresentable, Hashable, Codable, Sendable {', 'public static let livePhoto = Kind(rawValue: "live-photo")',
    'public static let _3gp = Kind(rawValue: "3gp")', 'public static let `default` = Kind(rawValue: "default")', 'public static let inTimeline = Kind(rawValue: "IN_TIMELINE")',
    'public static let one = Level(rawValue: 1)', 'public typealias Things = [Thing]',
    'public struct ThingMode: RawRepresentable, Hashable, Codable, Sendable {',
  ]) has(line, 'Models0.swift');
});

test('calls name their path, query and body', () => {
  has('public func getThing(id: String, withX: Bool? = nil) async throws -> DTO.Thing {', 'ThingsAdminAPI.swift');
  has('try await caller.fetch(ApiRequest(method: "GET", path: ["things", id], query: [("withX", queryValue(withX))]))', 'ThingsAdminAPI.swift');
  has('public func updateThing(id: String, body: DTO.Thing) async throws {', 'ThingsAdminAPI.swift');
});

test('calls that are not JSON are listed, not generated', () => {
  assert.deepEqual(files['Skipped.swift'].split('\n').filter((l) => l.startsWith('  "')).map((l) => l.trim()), ['"upload",', '"getSyncStream",']);
});

test('OpenAPI 3.1 nullables give what 3.0 gave', () => {
  const thing = (properties) => ({ components: { schemas: { Level: { type: 'integer', enum: [1] }, Thing: { type: 'object', required: ['owner'], properties } } } });
  const of30 = generate(thing({
    owner: { nullable: true, allOf: [ref('Level')] }, album: { type: 'string', nullable: true }, ids: { type: 'array', nullable: true, items: { type: 'string', nullable: true } },
    note: { type: 'string' }, box: { type: 'object', nullable: true, properties: { x: { type: 'integer' } } },
  }));
  const of31 = generate(thing({
    owner: { anyOf: [ref('Level'), { type: 'null' }] }, album: { type: ['string', 'null'] }, ids: { type: ['array', 'null'], items: { type: ['string', 'null'] } },
    note: { type: ['string'] }, box: { anyOf: [{ type: 'object', properties: { x: { type: 'integer' } } }, { type: 'null' }] },
  }));
  assert.equal(of31['Models0.swift'], of30['Models0.swift']);
  for (const line of ['public var owner: Field<Level>', 'public var album: Field<String>', 'public var ids: Field<[String?]>', 'public var note: String?']) {
    assert.ok(of31['Models0.swift'].includes(line), line);
  }
  assert.throws(() => generate(thing({ odd: { type: ['string', 'integer'] } })), /not supported/);
});
