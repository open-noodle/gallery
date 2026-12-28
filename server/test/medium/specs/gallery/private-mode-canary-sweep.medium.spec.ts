/**
Private mode canary sweep (specs/2026-12-27-private-mode-design.md, Tests, "What enforces it"). One private photo
carries unique markers, and three more private photos are swept by their ids: one in the trash, and a Live Photo, its
still and its video half (Hidden, with a thumbhash); every GET route, found by reflection over the controllers registry as
src/controllers/index.spec.ts finds them, and every sync stream (`SyncRequestType`, enumerated) is called as each actor
over HTTP, through the real guard, pipes, controllers, services and database. No marker may appear in a response (body
and headers) where the truth table says hidden:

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
The photo's files exist on disk and hold a marker, so serving them to anyone else is caught as well.

A route the sweep can't call is in NOT_CALLED with its reason, a route no actor gets a 2xx or 3xx from is in NO_SUCCESS
with its reason; a route in neither fails the sweep, and so does a stale entry in either list. Gaps another change is
fixing are in KNOWN_GAPS (TODO): expected until fixed, and failing the sweep once they no longer reproduce.

Mutation-checked once: with `notPrivateFor` letting every viewer through, the sweep fails for every actor that reaches
the photo (all but the stranger), with 471 findings.
*/
import { registerSchemas } from '@immich/nestjs-standard-schema';
import { INestApplication, RequestMethod } from '@nestjs/common';
import { METHOD_METADATA, PATH_METADATA } from '@nestjs/common/constants';
import { APP_FILTER, APP_GUARD, APP_PIPE, Reflector } from '@nestjs/core';
import { Test } from '@nestjs/testing';
import { json } from 'express';
import { Kysely } from 'kysely';
import { ClsService } from 'nestjs-cls';
import { KYSELY_MODULE_CONNECTION_TOKEN } from 'nestjs-kysely';
import { randomBytes } from 'node:crypto';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import request from 'supertest';
import { IWorker } from 'src/constants.js';
import { controllers } from 'src/controllers/index.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import {
  AlbumUserRole,
  AssetFileType,
  AssetMetadataKey,
  AssetStatus,
  AssetType,
  AssetVisibility,
  ImmichWorker,
  MemoryType,
  Permission,
  SharedLinkType,
  SyncRequestType,
} from 'src/enum.js';
import { SharedSpaceRole } from 'src/gallery/enum.js';
import { galleryProviders } from 'src/gallery/index.js';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
import { PrivateModeService } from 'src/gallery/services/private-mode.service.js';
import { AuthGuard, getAuthenticatedOptions } from 'src/middleware/auth.guard.js';
import { FileUploadInterceptor } from 'src/middleware/file-upload.interceptor.js';
import { GlobalExceptionFilter } from 'src/middleware/global-exception.filter.js';
import { GlobalValidationPipe } from 'src/middleware/global-validation.pipe.js';
import { ActivityRepository } from 'src/repositories/activity.repository.js';
import { ApiKeyRepository } from 'src/repositories/api-key.repository.js';
import { AppRepository } from 'src/repositories/app.repository.js';
import { AppriseRepository } from 'src/repositories/apprise.repository.js';
import { CronRepository } from 'src/repositories/cron.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { EmailRepository } from 'src/repositories/email.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { repositories } from 'src/repositories/index.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LockRepository } from 'src/repositories/lock.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MachineLearningRepository } from 'src/repositories/machine-learning.repository.js';
import { MediaRepository } from 'src/repositories/media.repository.js';
import { MetadataRepository } from 'src/repositories/metadata.repository.js';
import { OAuthRepository } from 'src/repositories/oauth.repository.js';
import { ProcessRepository } from 'src/repositories/process.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { ServerInfoRepository } from 'src/repositories/server-info.repository.js';
import { TelemetryRepository } from 'src/repositories/telemetry.repository.js';
import { WebsocketRepository } from 'src/repositories/websocket.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { services } from 'src/services/index.js';
import { newMediumService } from 'test/medium.factory.js';
import { newTelemetryRepositoryMock } from 'test/repositories/telemetry.repository.mock.js';
import { newUuid } from 'test/small.factory.js';
import { automock, getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

const TAKEN = new Date('2024-03-15T12:00:00.000Z');
const TIME_BUCKET = '2024-03-01T00:00:00.000Z';
const tag = randomBytes(6).toString('hex');

/** Unique strings only the private photo carries. Alphanumeric and dashes, so JSON leaves them as they are. */
const markers = {
  fileName: `canary-file-${tag}.jpg`,
  city: `CanaryCity${tag}`,
  country: `CanaryLand${tag}`,
  description: `canary-description-${tag}`,
  tagName: `canary-tag-${tag}`,
  personName: `Canary Person ${tag}`,
  spacePersonName: `Canary Space Person ${tag}`,
  comment: `canary-comment-${tag}`,
  ocrText: `canary-ocr-${tag}`,
  fileContent: `canary-bytes-${tag}`,
};
/** Ids that mark a photo by themselves: the canary, a private photo in the trash, a private Live Photo and its video half. */
const ID_MARKERS = ['assetId', 'trashedId', 'liveStillId', 'videoHalfId'] as const;
type Marker = keyof typeof markers | (typeof ID_MARKERS)[number];

const actors = [
  'ownerUnlocked',
  'ownerLocked',
  'ownerApiKey',
  'partner',
  'spaceOwner',
  'spaceEditor',
  'spaceViewer',
  'albumEditor',
  'albumViewer',
  'admin',
  'stranger',
  'individualLink',
  'albumLink',
  'spaceLink',
] as const;
type Actor = (typeof actors)[number];
const OWNER_ACTORS = new Set<Actor>(['ownerUnlocked', 'ownerLocked', 'ownerApiKey']);

// ---------------------------------------------------------------------------------------------------------------
// Routes, by reflection (as src/controllers/index.spec.ts)

type Route = { id: string; path: string };

const getRoutes = (): Route[] => {
  const reflector = new Reflector();
  const seen = new Set<string>();
  return controllers.flatMap((Controller) => {
    const prefix = reflector.get<string>(PATH_METADATA, Controller);
    return Object.getOwnPropertyNames(Controller.prototype).flatMap((name) => {
      const handler = Object.getOwnPropertyDescriptor(Controller.prototype, name)?.value;
      if (typeof handler !== 'function') {
        return [];
      }
      const requestMethod = reflector.get<RequestMethod | undefined>(METHOD_METADATA, handler);
      if (requestMethod !== RequestMethod.GET || getAuthenticatedOptions(reflector, [handler]) === undefined) {
        return [];
      }
      const path = [prefix, reflector.get<string>(PATH_METADATA, handler)].filter((part) => part !== '/').join('/');
      const id = `GET ${path}`;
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
  'GET admin/face-repair/faces/:assetFaceId/preview':
    'the fixture has faces only on the canary, and a face in a private photo is served to no admin',
  'GET admin/face-repair/faces/:assetFaceId/thumbnail':
    'the fixture has faces only on the canary, and a face in a private photo is served to no admin',
  'GET admin/maintenance/detect-install': 'inspects the install on disk, which the test has not',
  'GET assets/:id/depth': 'the canary has no Spatial Scene depth map (others are refused by id first)',
  'GET assets/:id/trim': 'the canary is a photo, so it has no trim (others are refused by id first)',
  'GET assets/:id/video/data-saver': 'the canary is a photo (others are refused by id first)',
  'GET assets/:id/video/playback': 'the canary is a photo (others are refused by id first)',
  'GET assets/:id/video/stream/main.m3u8': 'the canary is a photo (others are refused by id first)',
  'GET faces/:id/frame': 'the canary is a photo, so its face has no video frame',
  'GET faces/:id/sightings/thumbnail': 'the canary is a photo, so its face has no video sightings',
  'GET map/reverse-geocode': 'reverse geocoding needs the geodata import, which the test database has not',
  'GET queues': 'job queues are mocked (no Redis)',
  'GET server/license': 'no license is installed',
  'GET server/ml-health': 'machine learning is mocked',
  'GET server/storage': 'reads disk usage of the media location, which the test has not',
  'GET shared-spaces/:id/people/:personId/thumbnail':
    "the Space person's only face is private, so it has no representative face: 404 for everyone",
  'GET users/:id/profile-image': 'the fixture sets no profile image',
  'GET users/me/license': 'no license is installed',
};

// ---------------------------------------------------------------------------------------------------------------
// The world

const seed = async (db: Kysely<DB>, files: string) => {
  const { ctx } = newMediumService(BaseService, { database: db, real: [], mock: [LoggingRepository] });
  const crypto = new CryptoRepository();

  const { user: owner } = await ctx.newUser({ name: 'owner' });
  const { user: partner } = await ctx.newUser({ name: 'partner' });
  const { user: spaceOwner } = await ctx.newUser({ name: 'space owner' });
  const { user: spaceEditor } = await ctx.newUser({ name: 'space editor' });
  const { user: spaceViewer } = await ctx.newUser({ name: 'space viewer' });
  const { user: albumEditor } = await ctx.newUser({ name: 'album editor' });
  const { user: albumViewer } = await ctx.newUser({ name: 'album viewer' });
  const { user: admin } = await ctx.newUser({ name: 'admin', isAdmin: true });
  const { user: stranger } = await ctx.newUser({ name: 'stranger' });
  await ctx.newPartner({ sharedById: owner.id, sharedWithId: partner.id, inTimeline: true });

  const writeFile = (name: string, content: string) => {
    const path = join(files, name);
    writeFileSync(path, content);
    return path;
  };

  // The canary and an ordinary photo beside it everywhere, which proves each actor reaches the shared places.
  const secretId = newUuid();
  await ctx.newAsset({
    id: secretId,
    ownerId: owner.id,
    originalFileName: markers.fileName,
    originalPath: writeFile(markers.fileName, markers.fileContent),
    fileCreatedAt: TAKEN,
    fileModifiedAt: TAKEN,
    localDateTime: TAKEN,
  });
  await ctx.newExif({
    assetId: secretId,
    city: markers.city,
    state: markers.city,
    country: markers.country,
    description: markers.description,
    latitude: 52.52,
    longitude: 13.405,
  });
  for (const type of [AssetFileType.Thumbnail, AssetFileType.Preview]) {
    await ctx.newAssetFile({
      assetId: secretId,
      type,
      path: writeFile(`${type}-${tag}.jpg`, markers.fileContent),
    });
  }
  await ctx.newAssetOcr([{ assetId: secretId, text: markers.ocrText, textScore: 0.9 }]);
  await ctx.newMetadata({ assetId: secretId, key: AssetMetadataKey.MobileApp, value: { iCloudId: markers.ocrText } });

  const publicId = newUuid();
  await ctx.newAsset({
    id: publicId,
    ownerId: owner.id,
    originalPath: writeFile(`public-${tag}.jpg`, 'public'),
    fileCreatedAt: TAKEN,
    fileModifiedAt: TAKEN,
    localDateTime: TAKEN,
  });
  await ctx.newExif({
    assetId: publicId,
    city: 'Public City',
    country: 'Public Land',
    latitude: 48.1,
    longitude: 11.5,
  });

  // Two more private photos, swept by their ids: one in the trash, and a Live Photo whose video half (Hidden, as Immich
  // stores it) carries a thumbhash, so the owner's phones must get the half as hidden with none, as the still.
  const trashedId = newUuid();
  const liveStillId = newUuid();
  const videoHalfId = newUuid();
  await ctx.newAsset({
    id: trashedId,
    ownerId: owner.id,
    originalPath: writeFile(`trashed-${tag}.jpg`, 'trashed'),
    fileCreatedAt: TAKEN,
    fileModifiedAt: TAKEN,
    localDateTime: TAKEN,
    deletedAt: new Date(),
    status: AssetStatus.Trashed,
  });
  await ctx.newAsset({
    id: videoHalfId,
    ownerId: owner.id,
    type: AssetType.Video,
    visibility: AssetVisibility.Hidden,
    thumbhash: Buffer.from('canary-video-half'),
    originalPath: writeFile(`video-half-${tag}.mov`, 'video half'),
    fileCreatedAt: TAKEN,
    fileModifiedAt: TAKEN,
    localDateTime: TAKEN,
  });
  await ctx.newAsset({
    id: liveStillId,
    ownerId: owner.id,
    livePhotoVideoId: videoHalfId,
    originalPath: writeFile(`live-still-${tag}.jpg`, 'live still'),
    fileCreatedAt: TAKEN,
    fileModifiedAt: TAKEN,
    localDateTime: TAKEN,
  });

  const { tag: canaryTag } = await ctx.newTag({ userId: owner.id, value: markers.tagName });
  await ctx.newTagAsset({ tagIds: [canaryTag.id], assetIds: [secretId] });

  // A person of the owner's whose only face is on the canary.
  const { person } = await ctx.newPerson({
    ownerId: owner.id,
    name: markers.personName,
    thumbnailPath: writeFile(`person-${tag}.jpg`, markers.fileContent),
  });
  const { assetFace: face } = await ctx.newAssetFace({ assetId: secretId, personGroupId: person.personGroupId });
  await db
    .updateTable('person')
    .set({ faceAssetId: face.id })
    .where('personGroupId', '=', person.personGroupId)
    .execute();

  const { stack } = await ctx.newStack({ ownerId: owner.id }, [publicId, secretId]);

  const { album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'Canary album' }, [
    secretId,
    publicId,
    trashedId,
    liveStillId,
  ]);
  await ctx.newAlbumUser({ albumId: album.id, userId: albumEditor.id, role: AlbumUserRole.Editor });
  await ctx.newAlbumUser({ albumId: album.id, userId: albumViewer.id, role: AlbumUserRole.Viewer });
  await ctx.get(ActivityRepository).create({
    albumId: album.id,
    assetId: secretId,
    userId: owner.id,
    comment: markers.comment,
    isLiked: false,
  });

  const { space } = await ctx.newSharedSpace({ createdById: spaceOwner.id, name: 'Canary space' });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: spaceOwner.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: spaceEditor.id, role: SharedSpaceRole.Editor });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: spaceViewer.id, role: SharedSpaceRole.Viewer });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Editor });
  for (const assetId of [secretId, publicId, trashedId, liveStillId]) {
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId, addedById: owner.id });
  }
  await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id, addedById: owner.id });
  const spacePerson = await db
    .insertInto('shared_space_person')
    .values({ spaceId: space.id, name: markers.spacePersonName, assetCount: 1, faceCount: 1 })
    .returningAll()
    .executeTakeFirstOrThrow();
  await db.insertInto('shared_space_person_face').values({ personId: spacePerson.id, assetFaceId: face.id }).execute();

  const { memory } = await ctx.newMemory({
    ownerId: owner.id,
    type: MemoryType.OnThisDay,
    data: { year: 2024 },
    memoryAt: TAKEN,
  });
  await ctx.newMemoryAsset({ memoryId: memory.id, assetId: secretId });
  await ctx.newMemoryAsset({ memoryId: memory.id, assetId: publicId });

  const newLink = async (dto: Omit<Parameters<typeof ctx.newSharedLink>[0], 'userId'> & { userId?: string }) => {
    const { sharedLink } = await ctx.newSharedLink({ userId: owner.id, ...dto });
    return sharedLink;
  };
  const individualLink = await newLink({ type: SharedLinkType.Individual, assetIds: [secretId, publicId] });
  const albumLink = await newLink({ type: SharedLinkType.Album, albumId: album.id });
  // A link created inside the Space over another member's photos: served through the Space tether.
  const spaceLink = await newLink({
    userId: spaceOwner.id,
    type: SharedLinkType.Individual,
    spaceId: space.id,
    assetIds: [secretId, publicId],
  });

  // Sessions: the token is the session id (mediumFactory.sessionInsert hashes the id).
  const session = async (userId: string) => {
    const { session } = await ctx.newSession({ userId });
    return session.id;
  };
  const ownerUnlockedSession = await session(owner.id);
  const ownerLockedSession = await session(owner.id);
  const apiKeySecret = randomBytes(24).toString('base64url');
  const apiKey = await ctx.get(ApiKeyRepository).create({
    userId: owner.id,
    name: 'canary',
    key: crypto.hashSha256(apiKeySecret),
    permissions: [Permission.All],
  });

  const auths: Record<Actor, { headers: Record<string, string>; query: Record<string, string> }> = {
    ownerUnlocked: { headers: bearer(ownerUnlockedSession), query: {} },
    ownerLocked: { headers: bearer(ownerLockedSession), query: {} },
    ownerApiKey: { headers: { 'x-api-key': apiKeySecret }, query: {} },
    partner: { headers: bearer(await session(partner.id)), query: {} },
    spaceOwner: { headers: bearer(await session(spaceOwner.id)), query: {} },
    spaceEditor: { headers: bearer(await session(spaceEditor.id)), query: {} },
    spaceViewer: { headers: bearer(await session(spaceViewer.id)), query: {} },
    albumEditor: { headers: bearer(await session(albumEditor.id)), query: {} },
    albumViewer: { headers: bearer(await session(albumViewer.id)), query: {} },
    admin: { headers: bearer(await session(admin.id)), query: {} },
    stranger: { headers: bearer(await session(stranger.id)), query: {} },
    individualLink: { headers: {}, query: linkKey(individualLink) },
    albumLink: { headers: {}, query: linkKey(albumLink) },
    spaceLink: { headers: {}, query: linkKey(spaceLink) },
  };

  const assetFiles = await db.selectFrom('asset_file').select('id').where('assetId', '=', secretId).execute();

  return {
    ctx,
    owner,
    ownerUnlockedSession,
    auths,
    ids: {
      secretId,
      publicId,
      trashedId,
      liveStillId,
      videoHalfId,
      albumId: album.id,
      spaceId: space.id,
      tagId: canaryTag.id,
      personId: person.personGroupId,
      spacePersonId: spacePerson.id,
      faceId: face.id,
      stackId: stack.id,
      memoryId: memory.id,
      apiKeyId: apiKey.id,
      assetFileIds: assetFiles.map(({ id }) => id),
      linkIds: [individualLink.id, albumLink.id, spaceLink.id],
      clusterGroupId: owner.clusterGroupId,
    },
  };
};

type World = Awaited<ReturnType<typeof seed>> & { filesDir: string };
type Query = Record<string, string>;

const bearer = (token: string) => ({ authorization: `Bearer ${token}` });
const linkKey = (link: { key: Buffer }) => ({ key: link.key.toString('base64url') });

// ---------------------------------------------------------------------------------------------------------------
// The app

const quietLogger = () =>
  automock(LoggingRepository, { args: [undefined, { getEnv: () => ({ noColor: false }) }], strict: false });

/** Image work is native code; a rendered crop holds the marker of the file it was cut from, so it is caught too. */
const mediaMock = () => {
  const media = automock(MediaRepository, { args: [{ setContext: () => {} }], strict: false });
  media.decodeImage.mockResolvedValue({ width: 10, height: 10, [Symbol.dispose]: () => {} } as never);
  media.generateThumbnail.mockImplementation((_image, _options, output: string) => {
    writeFileSync(output, markers.fileContent);
    return Promise.resolve();
  });
  return media;
};

/** External systems, mocked; everything else is the production class on the test database. */
const externalMocks = () =>
  new Map<unknown, unknown>([
    [LoggingRepository, quietLogger()],
    [AppRepository, automock(AppRepository, { strict: false })],
    [AppriseRepository, automock(AppriseRepository, { args: [{ setContext: () => {} }], strict: false })],
    [CronRepository, automock(CronRepository, { args: [undefined, { setContext: () => {} }], strict: false })],
    [EmailRepository, automock(EmailRepository, { args: [{ setContext: () => {} }], strict: false })],
    [
      EventRepository,
      automock(EventRepository, { args: [undefined, undefined, { setContext: () => {} }], strict: false }),
    ],
    [
      JobRepository,
      automock(JobRepository, { args: [undefined, undefined, undefined, { setContext: () => {} }], strict: false }),
    ],
    [
      LockRepository,
      automock(LockRepository, { args: [{ getEnv: () => ({ redis: {} }) }, { setContext: () => {} }], strict: false }),
    ],
    [
      MachineLearningRepository,
      automock(MachineLearningRepository, { args: [{ setContext: () => {} }], strict: false }),
    ],
    [MediaRepository, mediaMock()],
    [MetadataRepository, automock(MetadataRepository, { args: [{ setContext: () => {} }], strict: false })],
    [OAuthRepository, automock(OAuthRepository, { args: [{ setContext: () => {} }], strict: false })],
    [ProcessRepository, automock(ProcessRepository, { strict: false })],
    [ResourceRepository, automock(ResourceRepository, { strict: false })],
    [
      ServerInfoRepository,
      automock(ServerInfoRepository, { args: [undefined, { setContext: () => {} }], strict: false }),
    ],
    [TelemetryRepository, newTelemetryRepositoryMock()],
    [
      WebsocketRepository,
      automock(WebsocketRepository, { args: [undefined, { setContext: () => {} }], strict: false }),
    ],
  ]);

const newApp = async (db: Kysely<DB>) => {
  registerSchemas({ controllers });
  const mocks = externalMocks();
  let builder = Test.createTestingModule({
    controllers,
    providers: [
      ...repositories,
      ...galleryProviders,
      ...services,
      GlobalExceptionFilter,
      FileUploadInterceptor,
      { provide: KYSELY_MODULE_CONNECTION_TOKEN(), useValue: db },
      { provide: IWorker, useValue: ImmichWorker.Api },
      { provide: ClsService, useValue: { getId: () => 'canary' } },
      { provide: APP_FILTER, useClass: GlobalExceptionFilter },
      { provide: APP_PIPE, useClass: GlobalValidationPipe },
      { provide: APP_GUARD, useClass: AuthGuard },
    ],
  });
  for (const [token, value] of mocks) {
    builder = builder.overrideProvider(token).useValue(value);
  }
  const moduleRef = await builder.compile();
  const app: INestApplication = moduleRef.createNestApplication({
    bodyParser: false,
    routeConflictPolicy: { duplicate: 'error' },
    routeResolutionStrategy: 'specificity',
  });
  app.use(json());
  await app.listen(0, '127.0.0.1');
  return app;
};

// ---------------------------------------------------------------------------------------------------------------
// Calls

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
    assets: [ids.secretId],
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
    personId: first === 'shared-spaces' ? [ids.spacePersonId] : [ids.personId],
    faceId: [ids.faceId],
    assetFaceId: [ids.faceId],
    assetId: [ids.secretId],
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
  ];
  return {
    'GET timeline/buckets': scopes,
    'GET timeline/bucket': scopes.map((scope) => ({ ...scope, timeBucket: TIME_BUCKET })),
    'GET timeline/bucket-covers': scopes.map((scope) => ({ ...scope, timeBuckets: TIME_BUCKET })),
    'GET activities': [{ albumId: ids.albumId }, { albumId: ids.albumId, assetId: ids.secretId }],
    'GET activities/statistics': [{ albumId: ids.albumId }, { albumId: ids.albumId, assetId: ids.secretId }],
    'GET albums': [{}, { assetId: ids.secretId }, { isShared: 'true' }],
    'GET asset-files': [{ assetId: ids.secretId }],
    'GET faces': [{ id: ids.secretId }],
    'GET map/markers': [{}, { withPartners: 'true', withSharedAlbums: 'true', withSharedSpaces: 'true' }],
    'GET gallery/map/markers': [{}, { withPartners: 'true', withSharedAlbums: 'true', withSharedSpaces: 'true' }],
    'GET map/reverse-geocode': [{ lat: '52.52', lon: '13.405' }],
    'GET partners': [{ direction: 'shared-by' }, { direction: 'shared-with' }],
    'GET people': [{}, { withHidden: 'true' }, { withSharedSpaces: 'true' }],
    'GET search/person': [{ name: 'Canary' }],
    'GET search/places': [{ name: markers.city }],
    'GET search/suggestions': ['country', 'state', 'city', 'camera-make', 'camera-model'].flatMap((type): Query[] => [
      { type },
      { type, withSharedSpaces: 'true' },
      { type, spaceId: ids.spaceId },
    ]),
    'GET search/suggestions/filters': [{}, { withSharedSpaces: 'true' }, { spaceId: ids.spaceId }],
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
  'AssetMetadataV1',
  'AssetOcrV1',
  'AssetFaceV2',
  'AssetFaceV3',
  'MemoryToAssetV1',
  'MemoryToAssetV2',
  // The person they named, seen only on the private photo: kept like one seen only in the Locked Folder.
  'PersonV1',
]);

/**
Gaps another change is fixing (design, "What does not change": the two exceptions found in review). Each one is
matched by what it leaks, so its findings are expected until it is fixed; once fixed, the sweep fails here until
the entry is removed.
*/
const KNOWN_GAPS: Array<{ gap: string; matches: (finding: string) => boolean }> = [];

const isKnownGap = (finding: string) => KNOWN_GAPS.some(({ matches }) => matches(finding));

// ---------------------------------------------------------------------------------------------------------------

type ActorResult = {
  /** `<route> <marker>` for every marker found in a response, the allowances already taken out. */
  findings: Set<string>;
  /** Sync rows taken out as allowed, by entity type. */
  allowedSync: Set<string>;
  /** Markers per route, unfiltered (for the positive control). */
  seen: Map<string, Set<Marker>>;
  statuses: Map<string, number[]>;
  sawPublicPhoto: boolean;
};

describe('private mode canary sweep', () => {
  let world: World;
  let app: INestApplication;
  let files: string;
  const routes = getRoutes();
  const results = new Map<Actor, ActorResult>();

  const get = async (actor: Actor, url: string, query: Query): Promise<Answer> => {
    const auth = world.auths[actor];
    const res = await request(app.getHttpServer())
      .get(url)
      .query({ ...query, ...auth.query })
      .set(auth.headers)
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
      allowedSync: new Set(),
      seen: new Map(),
      statuses: new Map(),
      sawPublicPhoto: false,
    };
    const queries = queriesFor(world);
    for (const route of routes) {
      if (route.id in NOT_CALLED) {
        continue;
      }
      for (const url of fillPath(world, route.path) ?? []) {
        for (const query of queries[route.id] ?? [{}]) {
          const { status, text } = await get(actor, url, query);
          result.statuses.set(route.id, [...(result.statuses.get(route.id) ?? []), status]);
          result.sawPublicPhoto ||= status < 400 && text.includes(world.ids.publicId);
          for (const marker of findMarkers(world, text)) {
            result.seen.set(route.id, new Set([...(result.seen.get(route.id) ?? []), marker]));
            const finding = `${route.id} ${marker}`;
            const allowed =
              (OWNER_ACTORS.has(actor) && OWNER_ALLOWED.has(finding)) ||
              (actor === 'admin' && (ADMIN_TAKEOUT.includes(finding) || ADMIN_FACE_REPAIR.has(finding)));
            if (!allowed) {
              result.findings.add(finding);
            }
          }
        }
      }
    }

    for (const type of Object.values(SyncRequestType)) {
      for (const row of await syncRows(actor, type)) {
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
    await defaultDatabase
      .insertInto('session_private_unlock')
      .values({ sessionId: world.ownerUnlockedSession, expiresAt: null })
      .execute();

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
    const called = routes.filter(({ id }) => !(id in NOT_CALLED)).map(({ id }) => id);
    expect(called.filter((id) => !answered.has(id)).toSorted()).toEqual(Object.keys(NO_SUCCESS).toSorted());
  });

  it('finds every marker for the unlocked owner (the positive control)', () => {
    const { seen, allowedSync } = results.get('ownerUnlocked')!;
    const everywhere = new Set(seen.values().flatMap((found) => found.values()));
    expect([...everywhere].toSorted()).toEqual(Object.keys(markerValues(world)).toSorted());
    expect([...(seen.get('GET assets/:id') ?? [])].toSorted()).toEqual(
      expect.arrayContaining(['assetId', 'city', 'country', 'description', 'fileName', 'tagName']),
    );
    expect([...(seen.get('GET timeline/bucket') ?? [])]).toContain('assetId');
    expect([...(seen.get('GET assets/:id/original') ?? [])]).toEqual(expect.arrayContaining(['fileContent']));
    // The owner's phones get the row, as hidden (design, Sync).
    expect(allowedSync).toContain('AssetV2');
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
      { answered: true, sawPublicPhoto: noReach.has(actor) ? reach[actor].sawPublicPhoto : true },
    ]);
    expect(reach).toEqual(Object.fromEntries(expected));
  });

  it("lists the private photo in the admin's takeout, as it lists the Locked Folder", () => {
    const seen = results.get('admin')!.seen.get('GET admin/users/:id/library-manifest') ?? new Set();
    expect(ADMIN_TAKEOUT.filter((finding) => !seen.has(finding.split(' ').at(-1) as Marker))).toEqual([]);
  });

  it('matches a known gap with every entry in KNOWN_GAPS', () => {
    const all = actors
      .filter((actor) => actor !== 'ownerUnlocked')
      .flatMap((actor) => results.get(actor)!.findings.values().toArray());
    const stale = KNOWN_GAPS.filter(({ matches }) => all.every((finding) => !matches(finding)));
    expect(stale.map(({ gap }) => gap)).toEqual([]);
  });

  it.each(actors.filter((actor) => actor !== 'ownerUnlocked'))(
    'serves no trace of the private photo to %s',
    (actor) => {
      const leaks = results
        .get(actor)!
        .findings.values()
        .filter((finding) => !isKnownGap(finding))
        .toArray()
        .toSorted();
      expect(leaks).toEqual([]);
    },
  );
});
