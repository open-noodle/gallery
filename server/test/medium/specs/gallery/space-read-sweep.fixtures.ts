import { Kysely, sql } from 'kysely';
import { Writable } from 'node:stream';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { SyncEntityType, SyncRequestType } from 'src/enum.js';
import { CleanupRepository } from 'src/gallery/repositories/cleanup.repository.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { ImageAdjustRepository } from 'src/gallery/repositories/image-adjust.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { ActivityRepository } from 'src/repositories/activity.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetEditRepository } from 'src/repositories/asset-edit.repository.js';
import { AssetFavoriteRepository } from 'src/repositories/asset-favorite.repository.js';
import { AssetFileRepository } from 'src/repositories/asset-file.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { DownloadRepository } from 'src/repositories/download.repository.js';
import { DuplicateRepository } from 'src/repositories/duplicate.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MapRepository } from 'src/repositories/map.repository.js';
import { MemoryRepository } from 'src/repositories/memory.repository.js';
import { NotificationRepository } from 'src/repositories/notification.repository.js';
import { OcrRepository } from 'src/repositories/ocr.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { SharedLinkAssetRepository } from 'src/repositories/shared-link-asset.repository.js';
import { SharedLinkRepository } from 'src/repositories/shared-link.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StackRepository } from 'src/repositories/stack.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { ViewRepository } from 'src/repositories/view-repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { SyncTestContext, newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';

// The server the Space read sweep measures: 127k assets or SPACE_SWEEP_ASSETS, and one viewer
// per way a Space can be expensive.

export const DEFAULT_ASSETS = 127_000;
export const SERVER_ASSETS = Number(process.env.SPACE_SWEEP_ASSETS || DEFAULT_ASSETS);
const OTHER_FAVORITES = 20_000;

type Path = 'album' | 'direct' | 'library' | 'contributed';
type WorldOptions = { assets: number; path: Path; otherSpaces?: number; otherFavorites?: boolean };

/** One viewer each, a member of one Space unless it says otherwise. `owner` is added in {@link seedSweep}. */
const WORLDS = {
  small: { assets: 98, path: 'album' },
  medium: { assets: 5000, path: 'album' },
  // Grows with the server: 60k of 127k.
  large: { assets: Math.round((SERVER_ASSETS * 60) / 127_000) * 1000, path: 'album' },
  // The other three ways an asset reaches a Space.
  direct: { assets: 5000, path: 'direct' },
  library: { assets: 5000, path: 'library' },
  contributed: { assets: 5000, path: 'contributed' },
  // A member of 30 Spaces.
  many: { assets: 5000, path: 'album', otherSpaces: 29 },
  // 20k favorites, none of them in the Space.
  favorites: { assets: 98, path: 'album', otherFavorites: true },
} satisfies Record<string, WorldOptions>;

type WorldName = keyof typeof WORLDS;
type SeedOptions = { worldNames?: WorldName[]; assets?: number };

export type World = {
  auth: AuthDto;
  /** A session that has synced nothing, and one that has synced everything. */
  newSession: AuthDto;
  syncedSession: AuthDto;
  ownerId: string;
  spaceId: string;
  albumId: string;
  personId: string;
  otherPersonId: string;
  tagId: string;
  /** Assets of the Space; the first one shows a person. */
  assetIds: string[];
  month: string;
  day: string;
};

export const newSweepContext = (database: Kysely<DB>) =>
  newMediumService(BaseService, {
    database,
    real: [
      AccessRepository,
      ActivityRepository,
      AlbumRepository,
      AlbumUserRepository,
      CleanupRepository,
      AssetEditRepository,
      AssetFavoriteRepository,
      AssetFileRepository,
      AssetRepository,
      GalleryAssetRepository,
      GalleryPersonRepository,
      ImageAdjustRepository,
      ConfigRepository,
      CryptoRepository,
      DatabaseRepository,
      DownloadRepository,
      DuplicateRepository,
      FaceIdentityRepository,
      FacePersonVerdictRepository,
      FilterSuggestionRepository,
      MapRepository,
      MemoryRepository,
      NotificationRepository,
      OcrRepository,
      PartnerRepository,
      PersonRepository,
      SearchRepository,
      SharedLinkAssetRepository,
      SharedLinkRepository,
      SharedSpaceRepository,
      SmartFacetRepository,
      SpaceAlbumRepository,
      StackRepository,
      SystemMetadataRepository,
      TagRepository,
      UserRepository,
      ViewRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository, StorageRepository],
  }).ctx;

export type SweepContext = ReturnType<typeof newSweepContext>;

/** Request types an app sends; the Space ones are what a member's phone downloads. */
export const SYNC_TYPES = Object.values(SyncRequestType).filter((type) => type !== SyncRequestType.PendingResetV1);

/**
Streams a sync without keeping it: an owner's is larger than a string can be. `withAcks` returns what the app would
acknowledge, the last position of each type.
*/
export const streamSync = async (sync: SyncTestContext, auth: AuthDto, types: SyncRequestType[], withAcks = false) => {
  const last = new Map<string, string>();
  const backfilled: string[] = [];
  const response = new Writable({
    write(chunk: Buffer, _encoding, callback) {
      if (withAcks) {
        for (const line of chunk.toString().trimEnd().split('\n')) {
          const { type, ack } = JSON.parse(line) as { type: string; ack: string };
          if (type === SyncEntityType.SyncAckV1) {
            backfilled.push(ack);
          } else {
            last.set(type, ack);
          }
        }
      }
      callback();
    },
  });
  await sync.sut.stream(auth, response, { types });
  return [...last.values(), ...backfilled];
};

const spaceAssetIds = (spaceId: string) => sql`
  SELECT "assetId" FROM shared_space_asset WHERE "spaceId" = ${spaceId}::uuid
  UNION SELECT asset.id FROM shared_space_library INNER JOIN asset USING ("libraryId")
    WHERE shared_space_library."spaceId" = ${spaceId}::uuid
  UNION SELECT album_asset."assetId" FROM shared_space_album INNER JOIN album_asset USING ("albumId")
    WHERE shared_space_album."spaceId" = ${spaceId}::uuid
  UNION SELECT "assetId" FROM album_space_asset WHERE "spaceId" = ${spaceId}::uuid
`;

/** Seeds the server and `worldNames`; the `owner` world comes with `large`, whose Space it shares. */
export const seedSweep = async (
  db: Kysely<DB>,
  { worldNames = Object.keys(WORLDS) as WorldName[], assets: serverAssets = SERVER_ASSETS }: SeedOptions = {},
): Promise<Record<string, World>> => {
  const ctx = newSweepContext(db);
  const sync = new SyncTestContext(db);
  const { user: owner } = await ctx.newUser();
  const viewers = new Map<string, string>();
  for (const name of worldNames) {
    const { user } = await ctx.newUser();
    viewers.set(name, user.id);
  }
  const viewerIds = viewers.values().toArray();

  // The viewers own 1 asset in 100 each, the owner the rest, spread over the last 14.5 years (one an hour for 127k). Of the owner's, 8 in 100 are
  // hidden (the video half of a live photo), 3 archived and 1 locked: with one visibility for all, Postgres misjudges
  // any condition on it, and the sweep would measure that instead.
  await sql`
    INSERT INTO asset ("ownerId", type, "originalPath", "fileCreatedAt", "fileModifiedAt", "localDateTime", checksum,
      "checksumAlgorithm", "originalFileName", visibility, width, height)
    SELECT coalesce((${sql.val(viewerIds)}::uuid[])[i % 100], ${owner.id}::uuid),
      CASE WHEN i % 10 = 0 OR i % 100 IN (11, 22, 33, 44, 55, 66, 77, 88) THEN 'VIDEO' ELSE 'IMAGE' END,
      '/sweep/' || i / 1000 || '/' || i || '.jpg', taken, taken, taken, decode(md5(i::text), 'hex'), 'sha1',
      'IMG_' || i || '.jpg',
      (CASE WHEN i % 100 IN (11, 22, 33, 44, 55, 66, 77, 88) THEN 'hidden' WHEN i % 100 IN (25, 50, 75) THEN 'archive'
        WHEN i % 100 = 99 THEN 'locked' ELSE 'timeline' END)::asset_visibility_enum,
      CASE WHEN i % 50 = 0 THEN 1200 WHEN i % 3 = 0 THEN 225 ELSE 400 END, 300
    FROM (
      SELECT i, now() - i * ${DEFAULT_ASSETS / serverAssets}::float8 * interval '1 hour' AS taken FROM generate_series(1, ${serverAssets}::int) AS i
    ) AS series
  `.execute(db);
  await sql`
    INSERT INTO asset_exif ("assetId", country, state, city, make, model, "lensModel", latitude, longitude, rating,
      "fileSizeInByte", description)
    SELECT id, 'country ' || n % 20, 'state ' || n % 100, 'city ' || n % 400, 'make ' || n % 10, 'model ' || n % 50,
      'lens ' || n % 30, n % 80, n % 170, n % 5 + 1, 1000 + n, CASE WHEN n % 40 = 0 THEN 'a day at the beach' ELSE '' END
    FROM (SELECT id, row_number() OVER (ORDER BY checksum) AS n FROM asset) AS numbered
  `.execute(db);

  // The owner's photos in a fixed random order, so any range of it is spread over the timeline. Not the hidden and locked
  // ones, which no album or Space pool holds.
  await sql`
    CREATE TABLE sweep_owned AS
    SELECT id, row_number() OVER (ORDER BY checksum) AS n FROM asset
    WHERE "ownerId" = ${owner.id}::uuid AND visibility IN ('timeline', 'archive')
  `.execute(db);
  await sql`CREATE INDEX ON sweep_owned (n)`.execute(db);
  await sql`ANALYZE sweep_owned`.execute(db);
  const owned = (from: number, count: number) =>
    sql`(SELECT id, n FROM sweep_owned WHERE n > ${from}::int AND n <= ${from + count}::int)`;

  // 300 people with a face on every third asset, a second one on every ninth, each joined to an identity.
  await sql`INSERT INTO face_identity SELECT FROM generate_series(1, 300)`.execute(db);
  const identities = await db.selectFrom('face_identity').select('id').execute();
  for (const [index, identity] of identities.entries()) {
    const { person } = await ctx.newPerson({ ownerId: owner.id, name: `Person ${index}` });
    await sql`
      INSERT INTO person_identity ("personGroupId", "ownerId", "identityId")
      VALUES (${person.personGroupId}::uuid, ${owner.id}::uuid, ${identity.id}::uuid)
      ON CONFLICT ("personGroupId") DO UPDATE SET "identityId" = excluded."identityId"
    `.execute(db);
  }
  await sql`
    INSERT INTO asset_face ("assetId", "personGroupId")
    SELECT assets.id, people."personGroupId"
    FROM sweep_owned AS assets
    INNER JOIN (SELECT "personGroupId", row_number() OVER () AS n FROM person_identity) AS people
      ON people.n = assets.n / 3 % 300 + 1
    WHERE assets.n % 3 = 0
    UNION ALL
    SELECT assets.id, people."personGroupId"
    FROM sweep_owned AS assets
    INNER JOIN (SELECT "personGroupId", row_number() OVER () AS n FROM person_identity) AS people
      ON people.n = (assets.n / 3 + 1) % 300 + 1
    WHERE assets.n % 9 = 0
  `.execute(db);
  await sql`
    INSERT INTO face_identity_face ("assetFaceId", "identityId")
    SELECT asset_face.id, person_identity."identityId"
    FROM asset_face INNER JOIN person_identity USING ("personGroupId")
    ON CONFLICT DO NOTHING
  `.execute(db);

  let tagId = '';
  for (let n = 0; n < 20; n++) {
    const { tag } = await ctx.newTag({ userId: owner.id, value: `tag ${n}` });
    await sql`
      INSERT INTO tag_asset ("tagId", "assetId")
      SELECT ${tag.id}::uuid, id FROM asset WHERE abs(hashtext(id::text)) % 40 = ${n}::int
    `.execute(db);
    tagId = tag.id;
  }

  // Pairs of duplicates and stacks, on photos the Spaces hold too.
  await sql`
    UPDATE asset SET "duplicateId" = md5((sweep_owned.n / 2)::text)::uuid
    FROM sweep_owned WHERE sweep_owned.id = asset.id AND sweep_owned.n BETWEEN 100 AND 1100
  `.execute(db);
  const { rows: stacked } = await sql<{ ids: string[] }>`
    SELECT array_agg(id ORDER BY n) AS ids FROM sweep_owned WHERE n <= 900 GROUP BY n / 3 HAVING count(*) = 3
  `.execute(db);
  for (const { ids } of stacked) {
    await ctx.newStack({ ownerId: owner.id }, ids);
  }

  const taken = new Date(Date.now() - 2 * 365 * 86_400_000).toISOString();
  const bucket = { month: `${taken.slice(0, 7)}-01`, day: taken.slice(0, 10) };
  const newSpace = async (name: string, viewerId: string) => {
    const { space } = await ctx.newSharedSpace({ createdById: owner.id, name });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewerId, role: 'editor' });
    return space.id;
  };
  const linkAlbum = async (spaceId: string, name: string, assets: ReturnType<typeof owned>) => {
    const { album } = await ctx.newAlbum({ ownerId: owner.id, albumName: name });
    await sql`
      INSERT INTO album_asset ("albumId", "assetId") SELECT ${album.id}::uuid, id FROM ${assets} AS assets
    `.execute(db);
    await ctx.newSharedSpaceAlbum({ spaceId, albumId: album.id });
    return album.id;
  };

  const worlds: Record<string, World> = {};
  for (const name of worldNames) {
    const { assets, path, otherSpaces = 0, otherFavorites = false }: WorldOptions = WORLDS[name];
    const viewerId = viewers.get(name)!;
    const spaceId = await newSpace(name, viewerId);
    let albumId = '';
    if (path === 'album') {
      // Three linked albums, as in the report.
      const part = Math.ceil(assets / 3);
      for (let k = 0; k < 3; k++) {
        albumId = await linkAlbum(spaceId, `${name} ${k}`, owned(k * part, Math.min(part, assets - k * part)));
      }
    } else if (path === 'contributed') {
      // The viewer's own album, filled by another member.
      const { album } = await ctx.newAlbum({ ownerId: viewerId, albumName: name });
      await ctx.newSharedSpaceAlbum({ spaceId, albumId: album.id });
      await sql`
        INSERT INTO album_space_asset ("albumId", "assetId", "spaceId", "addedById")
        SELECT ${album.id}::uuid, id, ${spaceId}::uuid, ${owner.id}::uuid FROM ${owned(0, assets)} AS assets
      `.execute(db);
      albumId = album.id;
    } else {
      albumId = await linkAlbum(spaceId, name, owned(0, 98));
      if (path === 'direct') {
        await sql`
          INSERT INTO shared_space_asset ("spaceId", "assetId", "addedById")
          SELECT ${spaceId}::uuid, id, ${owner.id}::uuid FROM ${owned(0, assets)} AS assets
        `.execute(db);
      } else {
        const { library } = await ctx.newLibrary({ ownerId: owner.id });
        await sql`
          UPDATE asset SET "libraryId" = ${library.id}::uuid
          FROM ${owned(90_000, assets)} AS assets WHERE assets.id = asset.id
        `.execute(db);
        // A library brings its hidden assets along; the Space must not show them.
        await sql`
          UPDATE asset SET "libraryId" = ${library.id}::uuid
          WHERE id IN (SELECT id FROM asset WHERE visibility = 'hidden' ORDER BY checksum LIMIT 500)
        `.execute(db);
        await ctx.newSharedSpaceLibrary({ spaceId, libraryId: library.id });
      }
    }
    for (let k = 1; k <= otherSpaces; k++) {
      await linkAlbum(await newSpace(`${name} ${k}`, viewerId), `${name} other ${k}`, owned(k * 500, 500));
    }

    await sql`
      INSERT INTO shared_space_person ("spaceId", "identityId", name)
      SELECT ${spaceId}::uuid, identity.id, 'Space person ' || row_number() OVER ()
      FROM (
        SELECT DISTINCT face_identity_face."identityId" AS id
        FROM (${spaceAssetIds(spaceId)}) AS space_assets
        INNER JOIN asset_face USING ("assetId")
        INNER JOIN face_identity_face ON face_identity_face."assetFaceId" = asset_face.id
      ) AS identity
    `.execute(db);
    await sql`
      INSERT INTO shared_space_person_face ("personId", "assetFaceId")
      SELECT shared_space_person.id, asset_face.id
      FROM (${spaceAssetIds(spaceId)}) AS space_assets
      INNER JOIN asset_face USING ("assetId")
      INNER JOIN face_identity_face ON face_identity_face."assetFaceId" = asset_face.id
      INNER JOIN shared_space_person ON shared_space_person."identityId" = face_identity_face."identityId"
      WHERE shared_space_person."spaceId" = ${spaceId}::uuid
    `.execute(db);
    const favorites = otherFavorites
      ? sql`SELECT id AS "assetId" FROM ${owned(60_000, OTHER_FAVORITES)} AS assets`
      : sql`SELECT "assetId" FROM (${spaceAssetIds(spaceId)}) AS assets LIMIT 20`;
    await sql`
      INSERT INTO asset_favorite ("userId", "assetId")
      SELECT ${viewerId}::uuid, favorites."assetId" FROM (${favorites}) AS favorites
    `.execute(db);

    // Two people who share a photo of the Space.
    const { rows: people } = await sql<{ id: string; otherId: string }>`
      SELECT one.id, other.id AS "otherId"
      FROM shared_space_person AS one
      INNER JOIN shared_space_person_face AS one_face ON one_face."personId" = one.id
      INNER JOIN asset_face AS face ON face.id = one_face."assetFaceId"
      INNER JOIN asset ON asset.id = face."assetId" AND asset.visibility = 'timeline'
      INNER JOIN asset_face AS beside ON beside."assetId" = face."assetId"
      INNER JOIN shared_space_person_face AS other_face ON other_face."assetFaceId" = beside.id
      INNER JOIN shared_space_person AS other ON other.id = other_face."personId" AND other."spaceId" = one."spaceId"
      WHERE one."spaceId" = ${spaceId}::uuid AND one.id < other.id
      GROUP BY one.id, other.id ORDER BY count(*) DESC, one.id, other.id LIMIT 1
    `.execute(db);
    const { rows: spaceAssets } = await sql<{ id: string }>`
      SELECT "assetId" AS id FROM (${spaceAssetIds(spaceId)}) AS assets
      ORDER BY EXISTS (SELECT FROM asset_face WHERE asset_face."assetId" = assets."assetId") DESC, "assetId" LIMIT 1000
    `.execute(db);
    worlds[name] = {
      ...(await newSessions(sync, viewerId)),
      ownerId: owner.id,
      spaceId,
      albumId,
      personId: people[0].id,
      otherPersonId: people[0].otherId,
      tagId,
      assetIds: spaceAssets.map(({ id }) => id),
      ...bucket,
    };
  }
  // The member who owns nearly every photo on the server, in the largest Space.
  if (worlds.large) {
    worlds.owner = { ...worlds.large, ...(await newSessions(sync, owner.id)) };
    await sql`
      INSERT INTO asset_favorite ("userId", "assetId")
      SELECT ${owner.id}::uuid, "assetId" FROM (${spaceAssetIds(worlds.large.spaceId)}) AS assets LIMIT 20
    `.execute(db);
  }

  // The rest of the server's albums: the planner's guess for the Space's albums depends on them.
  for (let n = 0; n < 200; n++) {
    const { album } = await ctx.newAlbum({ ownerId: owner.id, albumName: `other ${n}` });
    await sql`
      INSERT INTO album_asset ("albumId", "assetId")
      SELECT ${album.id}::uuid, id FROM asset WHERE visibility IN ('timeline', 'archive') AND abs(hashtext(id::text)) % 200 = ${n}::int
    `.execute(db);
  }
  await sql`DROP TABLE sweep_owned`.execute(db);
  await sql`ANALYZE`.execute(db);

  for (const { syncedSession } of Object.values(worlds)) {
    await sync.sut.setAcks(syncedSession, { acks: await streamSync(sync, syncedSession, SYNC_TYPES, true) });
  }
  return worlds;
};

export const newSessions = async (sync: SyncTestContext, userId: string) => {
  const user = { id: userId };
  const { session: unsynced } = await sync.newSession({ userId });
  const { session: synced } = await sync.newSession({ userId });
  return {
    auth: factory.auth({ user, session: { hasElevatedPermission: false } }),
    newSession: factory.auth({ user, session: unsynced }),
    syncedSession: factory.auth({ user, session: synced }),
  };
};
