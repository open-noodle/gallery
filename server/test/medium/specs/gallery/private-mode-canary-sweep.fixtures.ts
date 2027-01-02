import { registerSchemas } from '@immich/nestjs-standard-schema';
import { INestApplication } from '@nestjs/common';
import { APP_FILTER, APP_GUARD, APP_PIPE } from '@nestjs/core';
import { Test } from '@nestjs/testing';
import { json } from 'express';
import { Kysely } from 'kysely';
import { ClsService } from 'nestjs-cls';
import { KYSELY_MODULE_CONNECTION_TOKEN } from 'nestjs-kysely';
import { randomBytes } from 'node:crypto';
import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { IWorker } from 'src/constants.js';
import { controllers } from 'src/controllers/index.js';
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
} from 'src/enum.js';
import { SharedSpaceRole } from 'src/gallery/enum.js';
import { galleryProviders } from 'src/gallery/index.js';
import { AuthGuard } from 'src/middleware/auth.guard.js';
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
import { automock } from 'test/utils.js';

const TAKEN = new Date('2024-03-15T12:00:00.000Z');
export const TIME_BUCKET = '2024-03-01T00:00:00.000Z';
const tag = randomBytes(6).toString('hex');

/** Unique strings only the private photo carries. Alphanumeric and dashes, so JSON leaves them as they are. */
export const markers = {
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
export const ID_MARKERS = ['assetId', 'trashedId', 'liveStillId', 'videoHalfId'] as const;
export type Marker = keyof typeof markers | (typeof ID_MARKERS)[number];

export const actors = [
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
export type Actor = (typeof actors)[number];

// ---------------------------------------------------------------------------------------------------------------
// The world

export const seed = async (db: Kysely<DB>, files: string) => {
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
  for (const type of [AssetFileType.Thumbnail, AssetFileType.Preview]) {
    await ctx.newAssetFile({ assetId: publicId, type, path: writeFile(`${type}-public-${tag}.jpg`, 'public') });
  }

  // Two more private photos, swept by their ids: one in the trash, and a Live Photo whose video half (Hidden, as Immich
  // stores it) carries a thumbhash, so the owner's phones must get the half as hidden with none, as the still.
  const trashedId = newUuid();
  const liveStillId = newUuid();
  const videoHalfId = newUuid();
  await ctx.newAsset({
    id: trashedId,
    ownerId: owner.id,
    originalPath: writeFile(`trashed-${tag}.jpg`, markers.fileContent),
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
    originalPath: writeFile(`video-half-${tag}.mov`, markers.fileContent),
    fileCreatedAt: TAKEN,
    fileModifiedAt: TAKEN,
    localDateTime: TAKEN,
  });
  await ctx.newAsset({
    id: liveStillId,
    ownerId: owner.id,
    livePhotoVideoId: videoHalfId,
    originalPath: writeFile(`live-still-${tag}.jpg`, markers.fileContent),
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

  // A person on the ordinary photo, so the face routes answer someone and the canary's face is refused for privacy.
  const { person: publicPerson } = await ctx.newPerson({ ownerId: owner.id, name: 'Public person' });
  const { assetFace: publicFace } = await ctx.newAssetFace({
    assetId: publicId,
    personGroupId: publicPerson.personGroupId,
  });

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
  // The owner shares their hearts with the Space, the canary's among them: only the check keeps it out of the others'
  // Favorites.
  await db
    .updateTable('shared_space_member')
    .set({ shareFavorites: true })
    .where('spaceId', '=', space.id)
    .where('userId', '=', owner.id)
    .execute();
  await db
    .insertInto('asset_favorite')
    .values([secretId, publicId].map((assetId) => ({ assetId, userId: owner.id })))
    .execute();
  for (const assetId of [secretId, publicId, trashedId, liveStillId]) {
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId, addedById: owner.id });
  }
  await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id, addedById: owner.id });
  const spacePerson = await db
    .insertInto('shared_space_person')
    .values({
      spaceId: space.id,
      name: markers.spacePersonName,
      assetCount: 1,
      faceCount: 1,
      representativeFaceId: face.id,
    })
    .returningAll()
    .executeTakeFirstOrThrow();
  await db.insertInto('shared_space_person_face').values({ personId: spacePerson.id, assetFaceId: face.id }).execute();
  const publicSpacePerson = await db
    .insertInto('shared_space_person')
    .values({
      spaceId: space.id,
      name: 'Public space person',
      assetCount: 1,
      faceCount: 1,
      representativeFaceId: publicFace.id,
    })
    .returningAll()
    .executeTakeFirstOrThrow();
  await db
    .insertInto('shared_space_person_face')
    .values({ personId: publicSpacePerson.id, assetFaceId: publicFace.id })
    .execute();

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
      publicSpacePersonId: publicSpacePerson.id,
      faceId: face.id,
      publicFaceId: publicFace.id,
      stackId: stack.id,
      memoryId: memory.id,
      apiKeyId: apiKey.id,
      assetFileIds: assetFiles.map(({ id }) => id),
      linkIds: [individualLink.id, albumLink.id, spaceLink.id],
      clusterGroupId: owner.clusterGroupId,
    },
  };
};

export type World = Awaited<ReturnType<typeof seed>> & { filesDir: string };

const bearer = (token: string) => ({ authorization: `Bearer ${token}` });
const linkKey = (link: { key: Buffer }) => ({ key: link.key.toString('base64url') });

// ---------------------------------------------------------------------------------------------------------------
// The app

const quietLogger = () =>
  automock(LoggingRepository, { args: [undefined, { getEnv: () => ({ noColor: false }) }], strict: false });

/** Image work is native code; a rendered crop holds what the file it was cut from holds, so a marker is caught too. */
const mediaMock = () => {
  const media = automock(MediaRepository, { args: [{ setContext: () => {} }], strict: false });
  media.decodeImage.mockImplementation((input) =>
    Promise.resolve({
      width: 10,
      height: 10,
      source: typeof input === 'string' ? readFileSync(input) : input,
      [Symbol.dispose]: () => {},
    } as never),
  );
  media.generateThumbnail.mockImplementation((image, _options, output: string) => {
    writeFileSync(output, (image as unknown as { source: Buffer }).source);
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

export const newApp = async (db: Kysely<DB>) => {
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
