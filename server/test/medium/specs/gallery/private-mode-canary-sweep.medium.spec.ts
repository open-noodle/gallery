/**
Private mode canary sweep (specs/2026-12-27-private-mode-design.md, Tests, "What enforces it"). One private photo
carries unique markers, and three more private photos are swept by their ids: one in the trash, and a Live Photo, its
still and its video half (Hidden, with a thumbhash); every GET route, found by reflection over the controllers registry as
src/controllers/index.spec.ts finds them, the POST routes that only read (POST_READS), and every sync stream
(`SyncRequestType`, enumerated) is called as each actor over HTTP, through the real guard, pipes, controllers, services
and database. No marker may appear in a response (body and headers) where the truth table says hidden:

| Viewer                                                         | The private photo                              |
| -------------------------------------------------------------- | ---------------------------------------------- |
| Owner, unlocked (this session)                                 | shown: the positive control                    |
| Owner, locked (another session); owner's API key               | hidden (sync: the row as hidden, see below)    |
| Partner; Space owner / editor / viewer; album editor / viewer  | hidden                                         |
| Server admin who is not a member; a user with no relation      | hidden                                         |
| Shared-link visitor (individual, album, Space link)            | hidden                                         |

The design's exceptions, each one asserted for what it is rather than skipped:
- the owner's own sync streams carry the row as hidden (design, Sync: "the row is sent with visibility = 'hidden'")
  together with the rows of their own that hang off it (EXIF, faces, OCR, metadata, memory links);
- marking sends other phones a delete, so a `*DeleteV1` sync row may carry the photo's id and nothing else;
- the owner's own tag is the owner's object, not the photo's: its name may reach the owner, locked or not, through the
  tag routes.

Routes are called over HTTP (supertest against a Nest app built from the production registries: every controller,
service and repository, with the Kysely connection of the test database), because a route's response is what leaks,
headers included (a download names the file in `Content-Disposition`), and the guard decides who the actor is from a
real token. External systems are mocks (job queue, events, websocket, ML, media, metadata, mail, telemetry, locks).
The photo's files exist on disk and hold a marker, so serving them to anyone else is caught as well. The world, the
actors and the app are in private-mode-canary-sweep.fixtures.ts; this file holds the lists a reviewer reads.

A route the sweep can't call is in NOT_CALLED with its reason, a route no actor gets a 2xx or 3xx from is in NO_SUCCESS
with its reason; a route in neither fails the sweep, and so does a stale entry in either list, or an allowance below that
no response needed. Each actor must get the ordinary photo beside the canary on the sync streams its relation gives it,
so a stream that answers nothing is not taken for one that hides the photo. A string sweep cannot see a count: counts
(statistics, album and Space totals) are pinned by the RBAC oracle.

Mutation-checked once: with `notPrivateFor` letting every viewer through, the sweep fails for every actor that reaches
the photo (all but the stranger), with 823 findings on 50 GET routes, 4 POST reads and 13 sync streams; with
`getDeniedIds` denying nothing, the by-id routes fail for the trashed photo, the Live Photo's still and its video half.
*/
import { INestApplication, RequestMethod } from '@nestjs/common';
import { METHOD_METADATA, PATH_METADATA } from '@nestjs/common/constants';
import { Reflector } from '@nestjs/core';
import { Kysely } from 'kysely';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import request from 'supertest';
import { controllers } from 'src/controllers/index.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { AssetMetadataKey, SyncRequestType } from 'src/enum.js';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
import { PrivateModeService } from 'src/gallery/services/private-mode.service.js';
import { DB } from 'src/schema/index.js';
import { unlockSessions } from 'test/gallery/private-mode.js';
import {
  Actor,
  ID_MARKERS,
  Marker,
  TIME_BUCKET,
  World,
  actors,
  markers,
  newApp,
  seed,
} from 'test/medium/specs/gallery/private-mode-canary-sweep.fixtures.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

const OWNER_ACTORS = new Set<Actor>(['ownerUnlocked', 'ownerLocked', 'ownerApiKey']);

// ---------------------------------------------------------------------------------------------------------------
// Routes, by reflection (as src/controllers/index.spec.ts)

type Route = { id: string; path: string };

const getRoutes = (method: RequestMethod): Route[] => {
  const reflector = new Reflector();
  const seen = new Set<string>();
  return controllers.flatMap((Controller) => {
    const prefix = reflector.get<string>(PATH_METADATA, Controller);
    return Object.getOwnPropertyNames(Controller.prototype).flatMap((name) => {
      const handler = Object.getOwnPropertyDescriptor(Controller.prototype, name)?.value;
      if (typeof handler !== 'function') {
        return [];
      }
      // A route without @Authenticated is not skipped: the guard refuses it, so it answers no one and fails the sweep.
      if (reflector.get<RequestMethod | undefined>(METHOD_METADATA, handler) !== method) {
        return [];
      }
      const path = [prefix, reflector.get<string>(PATH_METADATA, handler)].filter((part) => part !== '/').join('/');
      const id = `${RequestMethod[method]} ${path}`;
      // GalleryAlbumController and GallerySearchController are listed twice in the registry.
      if (seen.has(id)) {
        return [];
      }
      seen.add(id);
      return { id, path };
    });
  });
};

/** Routes the sweep does not call, with the reason. */
const NOT_CALLED: Record<string, string> = {
  'GET admin/database-backups/:filename': 'a backup file on disk, not a photo read',
  'GET admin/integrity/report/:id/file': 'a file of an integrity report; no report exists in the fixture',
  'GET admin/integrity/report/:type/csv': 'an integrity report export; no report exists in the fixture',
  'GET assets/:id/video/stream/:sessionId/:variantIndex/playlist.m3u8':
    'needs an HLS session of a transcoded video; the canary is a photo, refused by id like every asset route',
  'GET assets/:id/video/stream/:sessionId/:variantIndex/:filename':
    'needs an HLS session of a transcoded video; the canary is a photo, refused by id like every asset route',
  'GET libraries/:id': 'the canary is an upload, in no external library',
  'GET libraries/:id/statistics': 'the canary is an upload, in no external library',
  'GET map/reverse-geocode':
    'a place name for coordinates, from the geodata tables, never a photo; it answers only where the database has the geodata import (CI has it, a local test database may not)',
  'GET notifications/:id': 'the fixture creates no notification',
  'GET passkeys/:id': 'a passkey is a credential, not a photo read',
  'GET plugins/:id': 'plugins hold no photos',
  'GET queues/:name': 'job queues are mocked (no Redis)',
  'GET queues/:name/jobs': 'job queues are mocked (no Redis)',
  'GET uploads/:id': 'a resumable upload in progress; the fixture has none',
  'GET user-groups/:id': 'the fixture creates no user group',
  'GET workflows/:id': 'the fixture creates no workflow',
  'GET workflows/:id/share': 'the fixture creates no workflow',
  'GET workflows/:id/logs': 'the fixture creates no workflow',
};

/** Routes the sweep calls but no actor gets a 2xx from, with the reason. */
const NO_SUCCESS: Record<string, string> = {
  'GET .well-known/webauthn': 'passkeys are off in the test configuration',
  'GET admin/database-backups': 'reads the backup folder on disk, which the test has not',
  'GET admin/maintenance/detect-install': 'inspects the install on disk, which the test has not',
  'GET assets/:id/depth': 'the canary has no Spatial Scene depth map (others are refused by id first)',
  'GET assets/:id/trim': 'the canary is a photo, so it has no trim (others are refused by id first)',
  'GET assets/:id/video/stream/main.m3u8': 'the canary is a photo (others are refused by id first)',
  'GET faces/:id/frame': 'the canary is a photo, so its face has no video frame',
  'GET faces/:id/sightings/thumbnail': 'the canary is a photo, so its face has no video sightings',
  'GET queues': 'job queues are mocked (no Redis)',
  'GET server/license': 'no license is installed',
  'GET server/ml-health': 'machine learning is mocked',
  'GET server/storage': 'reads disk usage of the media location, which the test has not',
  'GET storage-migration/status': 'counts the migration jobs, and job queues are mocked (no Redis)',
  'GET users/:id/profile-image': 'the fixture sets no profile image',
  'GET users/me/license': 'no license is installed',
};

// ---------------------------------------------------------------------------------------------------------------
// Calls

type Query = Record<string, string>;
type Answer = { status: number; text: string };
type SyncRow = { type: string; data: Record<string, unknown> };

/** Every body as raw bytes, whatever its content type, so files are searched as well. */
const rawBody = (res: request.Response, done: (error: Error | null, body: Buffer) => void) => {
  const chunks: Buffer[] = [];
  const stream = res as unknown as NodeJS.ReadableStream;
  stream.on('data', (chunk: Buffer) => {
    chunks.push(Buffer.from(chunk));
  });
  stream.on('end', () => done(null, Buffer.concat(chunks)));
};

/** Concrete URLs for a route, its path parameters filled from the world; undefined when one is unknown. */
const fillPath = (world: World, path: string): string[] | undefined => {
  const { ids } = world;
  const [first, second] = path.split('/', 2);
  const byId: Record<string, string[]> = {
    albums: [ids.albumId],
    'api-keys': [ids.apiKeyId],
    'asset-files': ids.assetFileIds,
    assets: [ids.secretId, ids.trashedId, ids.liveStillId, ids.videoHalfId],
    'cluster-groups': [ids.clusterGroupId],
    faces: [ids.faceId],
    memories: [ids.memoryId],
    people: [ids.personId],
    // GET private-mode/albums/:id, the share notices' count
    'private-mode': [ids.albumId],
    'shared-links': ids.linkIds,
    'shared-spaces': [ids.spaceId],
    stacks: [ids.stackId],
    tags: [ids.tagId],
    users: [world.owner.id],
  };
  const admin: Record<string, string[]> = { users: [world.owner.id] };
  const params: Record<string, string[]> = {
    personId: first === 'shared-spaces' ? [ids.spacePersonId, ids.publicSpacePersonId] : [ids.personId],
    faceId: [ids.faceId],
    assetFaceId: [ids.faceId, ids.publicFaceId],
    assetId: [ids.secretId, ids.trashedId, ids.liveStillId, ids.videoHalfId],
    albumId: [ids.albumId],
    stackId: [ids.stackId],
    ownerId: [world.owner.id],
    key: [AssetMetadataKey.MobileApp],
    queue: ['space_hogs', 'bursts', 'screenshots', 'blurry', 'duplicates'],
    monthDay: ['315'],
    year: ['2024'],
  };

  let urls = [''];
  for (const segment of path.split('/')) {
    let values: string[] | undefined;
    if (!segment.startsWith(':')) {
      values = [segment];
    } else if (segment === ':id') {
      values = first === 'admin' ? admin[second] : byId[first];
    } else {
      values = params[segment.slice(1)];
    }
    if (!values || values.length === 0) {
      return undefined;
    }
    urls = urls.flatMap((url) => values.map((value) => (url ? `${url}/${value}` : value)));
  }
  return urls.map((url) => `/${url}`);
};

/** Query variants per route; one call with no query otherwise. Required parameters, and every scope a list takes. */
const queriesFor = (world: World): Record<string, Query[]> => {
  const { ids } = world;
  const scopes: Query[] = [
    {},
    { withPartners: 'true' },
    { albumId: ids.albumId },
    { spaceId: ids.spaceId },
    { personId: ids.personId },
    { tagId: ids.tagId },
    { withSharedSpaces: 'true' },
    { userId: world.owner.id },
    { isPrivate: 'true' },
    { isTrashed: 'true' },
    { isFavorite: 'true', withSharedFavorites: 'true' },
    { isFavorite: 'true', withSharedFavorites: 'true', spaceId: ids.spaceId },
  ];
  return {
    'GET timeline/buckets': scopes,
    'GET timeline/bucket': scopes.map((scope) => ({ ...scope, timeBucket: TIME_BUCKET })),
    'GET timeline/bucket-covers': scopes.map((scope) => ({ ...scope, timeBuckets: TIME_BUCKET })),
    'GET timeline/bucket-highlights': scopes.map((scope) => ({ ...scope, timeBuckets: TIME_BUCKET })),
    'GET activities': [{ albumId: ids.albumId }, { albumId: ids.albumId, assetId: ids.secretId }],
    'GET activities/statistics': [{ albumId: ids.albumId }, { albumId: ids.albumId, assetId: ids.secretId }],
    'GET albums': [{}, { assetId: ids.secretId }, { isShared: 'true' }],
    'GET asset-files': [{ assetId: ids.secretId }],
    'GET faces': [{ id: ids.secretId }],
    'GET map/markers': [{}, { withPartners: 'true', withSharedAlbums: 'true', withSharedSpaces: 'true' }],
    'GET gallery/map/markers': [{}, { withPartners: 'true', withSharedAlbums: 'true', withSharedSpaces: 'true' }],
    'GET partners': [{ direction: 'shared-by' }, { direction: 'shared-with' }],
    'GET people': [{}, { withHidden: 'true' }, { withSharedSpaces: 'true' }],
    'GET search/person': [{ name: 'Canary' }],
    'GET search/places': [{ name: markers.city }],
    'GET search/suggestions': ['country', 'state', 'city', 'camera-make', 'camera-model'].flatMap((type): Query[] => [
      { type },
      { type, withSharedSpaces: 'true' },
      { type, spaceId: ids.spaceId },
    ]),
    'GET search/suggestions/filters': [
      {},
      { withSharedSpaces: 'true' },
      { spaceId: ids.spaceId },
      { isFavorite: 'true', withSharedFavorites: 'true' },
    ],
    'GET search/suggestions/tags': [{}, { withSharedSpaces: 'true' }, { spaceId: ids.spaceId }],
    'GET stacks': [{}, { primaryAssetId: ids.publicId }],
    'GET view/folder': [{ path: world.filesDir }],
    'GET cleanup/calendar': [{ tz: 'UTC' }],
    'GET cleanup/queues/:queue': [{}, { minSize: '0', type: 'all' }],
    'GET cleanup/queues/:queue/count': [{}, { minSize: '0', type: 'all' }],
    'GET cleanup/rewind/:monthDay': [{ tz: 'UTC' }],
    'GET cleanup/rewind/:monthDay/:year': [{ tz: 'UTC' }],
    'GET storage-migration/estimate': [{ direction: 'toS3' }, { direction: 'toDisk' }],
    'GET admin/integrity/report': ['untracked_file', 'missing_file', 'checksum_mismatch'].map((type) => ({ type })),
  };
};

type PostCall = { query?: Query; body?: Record<string, unknown> };

/**
The POST routes that only read, with the scopes each takes. Smart search and smart facets are left out: they need the
machine-learning encoder, which is mocked; the RBAC oracle runs them at the service.
*/
const postReadsFor = (world: World): Record<string, PostCall[]> => {
  const { ids } = world;
  const scopes = [
    {},
    { withSharedSpaces: true },
    { spaceId: ids.spaceId },
    { albumIds: [ids.albumId] },
    { isFavorite: true, withSharedFavorites: true },
  ];
  return {
    'POST search/metadata': scopes.map((body) => ({ body: { ...body, withDeleted: true } })),
    'POST search/statistics': scopes.map((body) => ({ body })),
    'POST search/random': scopes.map((body) => ({ body })),
    'POST search/large-assets': [{ query: { minFileSize: '0' } }],
    'POST search/options': [
      {},
      { withSharedSpaces: true },
      { spaceId: ids.spaceId },
      { isFavorite: true, withSharedFavorites: true },
    ].map((body) => ({ body })),
    'POST download/info': [
      { body: { assetIds: [ids.secretId, ids.publicId, ids.liveStillId] } },
      { body: { albumId: ids.albumId } },
      { body: { spaceId: ids.spaceId } },
      { body: { userId: world.owner.id } },
    ],
    'POST download/archive': [{ body: { assetIds: [ids.secretId, ids.publicId, ids.liveStillId] } }],
  };
};

const markerValues = (world: World): Record<Marker, string> => ({
  ...markers,
  assetId: world.ids.secretId,
  trashedId: world.ids.trashedId,
  liveStillId: world.ids.liveStillId,
  videoHalfId: world.ids.videoHalfId,
});

const findMarkers = (world: World, text: string): Marker[] =>
  Object.entries(markerValues(world))
    .filter(([, value]) => text.includes(value))
    .map(([marker]) => marker as Marker);

// ---------------------------------------------------------------------------------------------------------------
// What may carry a marker

/**
The design's allowances, per finding (`<route or SYNC request type> <marker>`). Owner actors only: the owner's tag is
their own object, whatever photos it is on. So is the person they named: like a person seen only in their Locked
Folder, it is still found by id and still on their phone (PersonV1 in OWNER_OWN_SYNC_ROWS), never listed and with no picture while private photos are
locked away (design, "Counts and covers").
*/
const OWNER_ALLOWED = new Set(['GET tags tagName', 'GET tags/:id tagName', 'GET people/:id personName']);

/**
Face repair shows the admin every person of a user, as it shows one seen only in that user's Locked Folder: a private
photo is never kept more strictly than a Locked Folder one.
*/
const ADMIN_FACE_REPAIR = new Set([
  'GET admin/face-repair/owner/:ownerId/people personName',
  'GET admin/face-repair/person/:personId personName',
]);

/**
The admin's takeout of a user's library lists every original, the Locked Folder included, so it lists private photos
too: a private photo is never kept more strictly than a Locked Folder one (the owner's decision, 2026-12-27). Required,
not only allowed: see the test below.
*/
const ADMIN_TAKEOUT = [
  'GET admin/users/:id/library-manifest assetId',
  'GET admin/users/:id/library-manifest fileName',
  // The Live Photo, still and video half alike (a trashed photo is in no takeout).
  'GET admin/users/:id/library-manifest liveStillId',
  'GET admin/users/:id/library-manifest videoHalfId',
];

/**
Sync rows the owner's own streams send for their private photo (design, Sync: "the row is sent with visibility =
'hidden'", and the owner's other arms stay): the asset row only as hidden, and the rows of the owner's own that
hang off it.
*/
const OWNER_OWN_SYNC_ROWS = new Set([
  'AssetV2',
  'AssetExifV1',
  'AssetFavoriteV1',
  'AssetMetadataV1',
  'AssetOcrV1',
  'AssetFaceV2',
  'AssetFaceV3',
  'MemoryToAssetV1',
  'MemoryToAssetV2',
  // The person they named, seen only on the private photo: kept like one seen only in the Locked Folder.
  'PersonV1',
]);

/** The sync request types that carry the ordinary photo beside the canary to each actor, by its relation. */
const OWN_STREAMS = [
  'AssetsV2',
  'AssetExifsV1',
  'AssetFavoritesV1',
  'AssetFacesV2',
  'AssetFacesV3',
  'MemoryToAssetsV1',
  'MemoryToAssetsV2',
];
const ALBUM_STREAMS = ['AlbumsV2', 'AlbumsV3', 'AlbumToAssetsV1', 'AlbumAssetsV2', 'AlbumAssetExifsV1'];
const SPACE_STREAMS = [
  'SharedSpaceAssetsV1',
  'SharedSpaceAssetExifsV1',
  'SharedSpaceAssetFacesV1',
  'SharedSpaceToAssetsV1',
  'SharedSpaceAlbumsV1',
  'SharedSpaceAlbumToAssetsV1',
  'SharedSpaceAlbumAssetsV1',
  'SharedSpaceAlbumAssetExifsV1',
];
const SYNC_REACH: Record<Actor, string[]> = {
  // The owner owns the album and is an editor of the Space.
  ownerUnlocked: [...OWN_STREAMS, ...ALBUM_STREAMS, ...SPACE_STREAMS],
  ownerLocked: [...OWN_STREAMS, ...ALBUM_STREAMS, ...SPACE_STREAMS],
  // Sync takes a session token.
  ownerApiKey: [],
  partner: ['PartnerAssetsV2', 'PartnerAssetExifsV1'],
  spaceOwner: SPACE_STREAMS,
  spaceEditor: SPACE_STREAMS,
  spaceViewer: SPACE_STREAMS,
  albumEditor: ALBUM_STREAMS,
  albumViewer: ALBUM_STREAMS,
  admin: [],
  stranger: [],
  individualLink: [],
  albumLink: [],
  spaceLink: [],
};

// ---------------------------------------------------------------------------------------------------------------

type ActorResult = {
  /** `<route> <marker>` for every marker found in a response, the allowances already taken out. */
  findings: Set<string>;
  /** The allowances that took a finding out. */
  allowed: Set<string>;
  /** Sync rows taken out as allowed, by entity type. */
  allowedSync: Set<string>;
  /** Sync request types that delivered the ordinary photo. */
  syncReach: Set<string>;
  /** Markers per route, unfiltered (for the positive control). */
  seen: Map<string, Set<Marker>>;
  statuses: Map<string, number[]>;
  sawPublicPhoto: boolean;
};

describe('private mode canary sweep', () => {
  let world: World;
  let app: INestApplication;
  let files: string;
  const routes = getRoutes(RequestMethod.GET);
  const results = new Map<Actor, ActorResult>();

  const call = async (
    actor: Actor,
    method: 'get' | 'post',
    url: string,
    { query, body }: PostCall,
  ): Promise<Answer> => {
    const auth = world.auths[actor];
    const res = await request(app.getHttpServer())
      [method](url)
      .query({ ...query, ...auth.query })
      .set(auth.headers)
      .send(body)
      .buffer(true)
      .parse(rawBody);
    return { status: res.status, text: JSON.stringify(res.headers) + (res.body as Buffer).toString('utf8') };
  };

  const syncRows = async (actor: Actor, type: SyncRequestType) => {
    const auth = world.auths[actor];
    const res = await request(app.getHttpServer())
      .post('/sync/stream')
      .query(auth.query)
      .set(auth.headers)
      .send({ types: [type] })
      .buffer(true)
      .parse(rawBody);
    const text = (res.body as Buffer).toString('utf8');
    if (res.status >= 400) {
      return [{ type: `HTTP ${res.status}`, data: { text } }] as SyncRow[];
    }
    return text
      .split('\n')
      .filter((line) => line.trim())
      .map((line) => JSON.parse(line) as SyncRow);
  };

  const sweep = async (actor: Actor): Promise<ActorResult> => {
    const result: ActorResult = {
      findings: new Set(),
      allowed: new Set(),
      allowedSync: new Set(),
      syncReach: new Set(),
      seen: new Map(),
      statuses: new Map(),
      sawPublicPhoto: false,
    };
    const record = (route: string, { status, text }: Answer) => {
      result.statuses.set(route, [...(result.statuses.get(route) ?? []), status]);
      result.sawPublicPhoto ||= status < 400 && text.includes(world.ids.publicId);
      for (const marker of findMarkers(world, text)) {
        result.seen.set(route, new Set([...(result.seen.get(route) ?? []), marker]));
        const finding = `${route} ${marker}`;
        const allowed =
          (OWNER_ACTORS.has(actor) && OWNER_ALLOWED.has(finding)) ||
          (actor === 'admin' && (ADMIN_TAKEOUT.includes(finding) || ADMIN_FACE_REPAIR.has(finding)));
        if (allowed) {
          result.allowed.add(finding);
        } else {
          result.findings.add(finding);
        }
      }
    };
    const queries = queriesFor(world);
    for (const route of routes) {
      if (route.id in NOT_CALLED) {
        continue;
      }
      for (const url of fillPath(world, route.path) ?? []) {
        for (const query of queries[route.id] ?? [{}]) {
          record(route.id, await call(actor, 'get', url, { query }));
        }
      }
    }
    for (const [route, calls] of Object.entries(postReadsFor(world))) {
      for (const postCall of calls) {
        record(route, await call(actor, 'post', `/${route.slice('POST '.length)}`, postCall));
      }
    }

    for (const type of Object.values(SyncRequestType)) {
      for (const row of await syncRows(actor, type)) {
        if (!row.type.startsWith('HTTP') && JSON.stringify(row.data).includes(world.ids.publicId)) {
          result.syncReach.add(type);
        }
        const found = findMarkers(world, JSON.stringify(row));
        if (found.length === 0) {
          continue;
        }
        // Marking sends the other phones a delete: the photo's id, and nothing else of it.
        const isDelete =
          row.type.endsWith('DeleteV1') && found.every((marker) => (ID_MARKERS as readonly string[]).includes(marker));
        const isOwnersOwn =
          OWNER_ACTORS.has(actor) &&
          OWNER_OWN_SYNC_ROWS.has(row.type) &&
          (row.type !== 'AssetV2' || (row.data.visibility === 'hidden' && row.data.thumbhash === null));
        if (isDelete || isOwnersOwn) {
          result.allowedSync.add(row.type);
          continue;
        }
        for (const marker of found) {
          result.findings.add(`SYNC ${type} ${marker}`);
        }
      }
    }
    return result;
  };

  beforeAll(async () => {
    defaultDatabase = await getKyselyDB();
    files = mkdtempSync(join(tmpdir(), 'canary-sweep-'));
    world = { ...(await seed(defaultDatabase, files)), filesDir: files };
    app = await newApp(defaultDatabase);

    // Mark the canary as the mark endpoint does (covers re-picked), with private mode on, then unlock one session.
    const ownerId = world.owner.id;
    await app.get(PrivateModeRepository).upsertSettings(ownerId, { enabled: true });
    await app
      .get(PrivateModeService)
      .setPrivate({ user: { id: ownerId }, session: { id: world.ownerUnlockedSession } } as AuthDto, {
        ids: [world.ids.secretId, world.ids.trashedId, world.ids.liveStillId],
        isPrivate: true,
      });
    await unlockSessions(defaultDatabase, world.ownerUnlockedSession);

    for (const actor of actors) {
      results.set(actor, await sweep(actor));
    }
  }, 600_000);

  afterAll(async () => {
    await app?.close();
    rmSync(files, { recursive: true, force: true });
  });

  it('calls every GET route, or lists why not', () => {
    const known = new Set(routes.map(({ id }) => id));
    expect(Object.keys(NOT_CALLED).filter((id) => !known.has(id))).toEqual([]);
    const posts = new Set(getRoutes(RequestMethod.POST).map(({ id }) => id));
    expect(Object.keys(postReadsFor(world)).filter((id) => !posts.has(id))).toEqual([]);
    expect(routes.filter(({ id, path }) => !(id in NOT_CALLED) && !fillPath(world, path)).map(({ id }) => id)).toEqual(
      [],
    );
  });

  it('gets an answer from every route it calls, or lists why not', () => {
    const answered = new Set<string>();
    for (const { statuses } of results.values()) {
      for (const [route, codes] of statuses) {
        if (codes.some((code) => code < 400)) {
          answered.add(route);
        }
      }
    }
    const called = [
      ...routes.filter(({ id }) => !(id in NOT_CALLED)).map(({ id }) => id),
      ...Object.keys(postReadsFor(world)),
    ];
    expect(called.filter((id) => !answered.has(id)).toSorted()).toEqual(Object.keys(NO_SUCCESS).toSorted());
  });

  it('finds every marker for the unlocked owner (the positive control)', () => {
    const { seen } = results.get('ownerUnlocked')!;
    const everywhere = new Set(seen.values().flatMap((found) => found.values()));
    expect([...everywhere].toSorted()).toEqual(Object.keys(markerValues(world)).toSorted());
    expect([...(seen.get('GET assets/:id') ?? [])].toSorted()).toEqual(
      expect.arrayContaining(['assetId', 'city', 'country', 'description', 'fileName', 'tagName']),
    );
    expect([...(seen.get('GET timeline/bucket') ?? [])]).toContain('assetId');
    expect([...(seen.get('GET assets/:id/original') ?? [])]).toEqual(expect.arrayContaining(['fileContent']));
    expect([...(seen.get('GET assets/:id') ?? [])]).toEqual(
      expect.arrayContaining(['trashedId', 'liveStillId', 'videoHalfId']),
    );
    // The owner's phones get the row, as hidden (design, Sync), whether the session is unlocked or not.
    for (const actor of ['ownerUnlocked', 'ownerLocked'] as const) {
      expect({ actor, allowedSync: results.get(actor)!.allowedSync.has('AssetV2') }).toEqual({
        actor,
        allowedSync: true,
      });
    }
  });

  it('uses every allowance it makes (none is a standing exemption)', () => {
    const fired = new Set(results.values().flatMap(({ allowed }) => allowed.values()));
    expect([...OWNER_ALLOWED, ...ADMIN_FACE_REPAIR, ...ADMIN_TAKEOUT].filter((finding) => !fired.has(finding))).toEqual(
      [],
    );
    const firedSync = new Set(results.values().flatMap(({ allowedSync }) => allowedSync.values()));
    expect([...OWNER_OWN_SYNC_ROWS].filter((type) => !firedSync.has(type))).toEqual([]);
    expect([...firedSync].some((type) => type.endsWith('DeleteV1'))).toBe(true);
  });

  it('gets the ordinary photo to each actor on the sync streams its relation gives it', () => {
    const reach = Object.fromEntries(actors.map((actor) => [actor, [...results.get(actor)!.syncReach].toSorted()]));
    expect(reach).toEqual(Object.fromEntries(actors.map((actor) => [actor, SYNC_REACH[actor].toSorted()])));
  });

  it('reaches the shared places as every actor (the sweep is not vacuous)', () => {
    const reach = Object.fromEntries(
      actors.map((actor) => {
        const result = results.get(actor)!;
        const answered = result.statuses
          .values()
          .flatMap((codes) => codes)
          .filter((code) => code < 400)
          .toArray().length;
        return [actor, { answered: answered > 0, sawPublicPhoto: result.sawPublicPhoto }];
      }),
    );
    // The admin and the stranger have no album, Space, link or partner; the admin may still see the ordinary photo
    // through admin tools, which is not asserted either way.
    const noReach = new Set<Actor>(['admin', 'stranger']);
    const expected = actors.map((actor) => [
      actor,
      noReach.has(actor) ? { answered: true } : { answered: true, sawPublicPhoto: true },
    ]);
    expect(reach).toMatchObject(Object.fromEntries(expected));
  });

  it("lists the private photo in the admin's takeout, as it lists the Locked Folder", () => {
    const seen = results.get('admin')!.seen.get('GET admin/users/:id/library-manifest') ?? new Set();
    expect(ADMIN_TAKEOUT.filter((finding) => !seen.has(finding.split(' ').at(-1) as Marker))).toEqual([]);
  });

  it.each(actors.filter((actor) => actor !== 'ownerUnlocked'))(
    'serves no trace of the private photo to %s',
    (actor) => {
      expect([...results.get(actor)!.findings].toSorted()).toEqual([]);
    },
  );
});
