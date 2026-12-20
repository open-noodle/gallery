/**
Space read sweep (#1466), opt-in: runs every Space-scoped read through its service on a server of realistic size and
writes how long each takes, so a read whose cost follows the server instead of the Space stands out before a user
reports it. `small` is a member of one 98-asset Space, so any of its rows that is not fast is suspect.

  SPACE_SWEEP=/tmp/sweep.txt pnpm exec vitest --config test/vitest.config.medium.mjs run \
    test/medium/specs/gallery/space-read-sweep.medium.spec.ts

Each read runs twice with the plan Postgres makes for its parameters (`custom`) and twice with the one it can settle on
once a long-running server has cached it (`generic`); the second run counts. Run nothing else meanwhile. Timings
depend on the machine, so the only one it asserts is a limit no read should come near: it fails when a statement runs
into LIMIT_MS, or when a read throws.
*/
import { Kysely, KyselyPlugin, sql } from 'kysely';
import { appendFileSync, writeFileSync } from 'node:fs';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { SearchSuggestionType } from 'src/dtos/search.dto.js';
import { AssetVisibility, LibraryView, TimeBucketSize } from 'src/enum.js';
import { SearchOptionsRequestDto, searchOptionsDimensions } from 'src/gallery/dtos/search.dto.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { GalleryPeopleService } from 'src/gallery/services/gallery-people.service.js';
import { GallerySearchService } from 'src/gallery/services/gallery-search.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetEditRepository } from 'src/repositories/asset-edit.repository.js';
import { AssetFavoriteRepository } from 'src/repositories/asset-favorite.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { DownloadRepository } from 'src/repositories/download.repository.js';
import { DuplicateRepository } from 'src/repositories/duplicate.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MapRepository } from 'src/repositories/map.repository.js';
import { MemoryRepository } from 'src/repositories/memory.repository.js';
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
import { AlbumService } from 'src/services/album.service.js';
import { BaseService } from 'src/services/base.service.js';
import { DownloadService } from 'src/services/download.service.js';
import { MapService } from 'src/services/map.service.js';
import { MemoryService } from 'src/services/memory.service.js';
import { PersonService } from 'src/services/person.service.js';
import { SearchService } from 'src/services/search.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { TagService } from 'src/services/tag.service.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { ViewService } from 'src/services/view.service.js';
import { getKyselyConfig } from 'src/utils/database.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

const REPORT = process.env.SPACE_SWEEP;
const SERVER_ASSETS = 127_000;
const SPACE_SIZES = { small: 98, medium: 5000, large: 60_000 };
type Size = keyof typeof SPACE_SIZES;
const SIZES = Object.keys(SPACE_SIZES) as Size[];
const LIMIT_MS = 10_000;
const PLANS = { custom: 'force_custom_plan', generic: 'force_generic_plan' };

/** Times each statement by its query id; `slowest` is reset per read. */
class StatementTimer implements KyselyPlugin {
  private started = new WeakMap<object, number>();
  slowest = 0;

  transformQuery({ node, queryId }: Parameters<KyselyPlugin['transformQuery']>[0]) {
    this.started.set(queryId, performance.now());
    return node;
  }

  transformResult({ result, queryId }: Parameters<KyselyPlugin['transformResult']>[0]) {
    this.slowest = Math.max(this.slowest, performance.now() - (this.started.get(queryId) ?? performance.now()));
    return Promise.resolve(result);
  }
}

const newContext = (database: Kysely<DB>) =>
  newMediumService(BaseService, {
    database,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetEditRepository,
      AssetFavoriteRepository,
      AssetRepository,
      GalleryAssetRepository,
      GalleryPersonRepository,
      ConfigRepository,
      CryptoRepository,
      DatabaseRepository,
      DownloadRepository,
      DuplicateRepository,
      FaceIdentityRepository,
      FilterSuggestionRepository,
      MapRepository,
      MemoryRepository,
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

type Context = ReturnType<typeof newContext>;
type World = {
  auth: AuthDto;
  spaceId: string;
  albumId: string;
  personId: string;
  tagId: string;
  month: string;
  day: string;
};

const seed = async (db: Kysely<DB>) => {
  const ctx = newContext(db);
  const { user: owner } = await ctx.newUser();
  const { user: small } = await ctx.newUser();
  const { user: medium } = await ctx.newUser();
  const { user: large } = await ctx.newUser();
  const viewers = { small, medium, large };

  // The viewers own 1 asset in 100 each, the owner the rest, one an hour back from now.
  await sql`
    INSERT INTO asset ("ownerId", type, "originalPath", "fileCreatedAt", "fileModifiedAt", "localDateTime", checksum,
      "checksumAlgorithm", "originalFileName", visibility, width, height)
    SELECT CASE i % 100 WHEN 1 THEN ${viewers.small.id}::uuid WHEN 2 THEN ${viewers.large.id}::uuid
      WHEN 3 THEN ${viewers.medium.id}::uuid
      ELSE ${owner.id}::uuid END, CASE WHEN i % 10 = 0 THEN 'VIDEO' ELSE 'IMAGE' END,
      '/sweep/' || i / 1000 || '/' || i || '.jpg', taken, taken, taken, decode(md5(i::text), 'hex'), 'sha1',
      i || '.jpg', 'timeline', 400, 300
    FROM (
      SELECT i, now() - i * interval '1 hour' AS taken FROM generate_series(1, ${SERVER_ASSETS}::int) AS i
    ) AS series
  `.execute(db);
  await sql`
    INSERT INTO asset_exif ("assetId", country, state, city, make, model, latitude, longitude, rating, "fileSizeInByte")
    SELECT id, 'country ' || n % 20, 'state ' || n % 100, 'city ' || n % 400, 'make ' || n % 10, 'model ' || n % 50,
      n % 80, n % 170, n % 5 + 1, 1000
    FROM (SELECT id, row_number() OVER (ORDER BY checksum) AS n FROM asset) AS numbered
  `.execute(db);

  // 300 people with a face on every third asset, each joined to an identity.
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
    FROM (SELECT id, row_number() OVER (ORDER BY checksum) AS n FROM asset WHERE "ownerId" = ${owner.id}::uuid) AS assets
    INNER JOIN (SELECT "personGroupId", row_number() OVER () AS n FROM person_identity) AS people
      ON people.n = assets.n / 3 % 300 + 1
    WHERE assets.n % 3 = 0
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

  const taken = new Date(Date.now() - 2 * 365 * 86_400_000).toISOString();
  const bucket = { month: `${taken.slice(0, 7)}-01`, day: taken.slice(0, 10) };
  const worlds = {} as Record<Size, World>;
  for (const size of SIZES) {
    const viewer = viewers[size];
    const { space } = await ctx.newSharedSpace({ createdById: owner.id, name: size });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewer.id, role: 'editor' });
    // Three linked albums, as in the report, of the owner's photos from all over the timeline.
    let albumId = '';
    for (let k = 0; k < 3; k++) {
      const { album } = await ctx.newAlbum({ ownerId: owner.id, albumName: `${size} ${k}` });
      await sql`
        INSERT INTO album_asset ("albumId", "assetId")
        SELECT ${album.id}::uuid, id
        FROM (SELECT id, row_number() OVER (ORDER BY checksum) AS n FROM asset WHERE "ownerId" = ${owner.id}::uuid) AS own
        WHERE n <= ${SPACE_SIZES[size]}::int AND n % 3 = ${k}::int
      `.execute(db);
      await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });
      albumId = album.id;
    }
    await sql`
      INSERT INTO shared_space_person ("spaceId", "identityId", name)
      SELECT ${space.id}::uuid, identity.id, 'Space person ' || row_number() OVER ()
      FROM (
        SELECT DISTINCT face_identity_face."identityId" AS id
        FROM shared_space_album
        INNER JOIN album_asset USING ("albumId")
        INNER JOIN asset_face ON asset_face."assetId" = album_asset."assetId"
        INNER JOIN face_identity_face ON face_identity_face."assetFaceId" = asset_face.id
        WHERE shared_space_album."spaceId" = ${space.id}::uuid
      ) AS identity
    `.execute(db);
    await sql`
      INSERT INTO shared_space_person_face ("personId", "assetFaceId")
      SELECT shared_space_person.id, asset_face.id
      FROM shared_space_album
      INNER JOIN album_asset USING ("albumId")
      INNER JOIN asset_face ON asset_face."assetId" = album_asset."assetId"
      INNER JOIN face_identity_face ON face_identity_face."assetFaceId" = asset_face.id
      INNER JOIN shared_space_person ON shared_space_person."identityId" = face_identity_face."identityId"
        AND shared_space_person."spaceId" = shared_space_album."spaceId"
      WHERE shared_space_album."spaceId" = ${space.id}::uuid
    `.execute(db);
    const { id: personId } = await db
      .selectFrom('shared_space_person')
      .select('id')
      .where('spaceId', '=', space.id)
      .executeTakeFirstOrThrow();
    await sql`
      INSERT INTO asset_favorite ("userId", "assetId")
      SELECT ${viewer.id}::uuid, "assetId" FROM album_asset WHERE "albumId" = ${albumId}::uuid LIMIT 20
    `.execute(db);
    worlds[size] = {
      auth: factory.auth({ user: { id: viewer.id }, session: { hasElevatedPermission: false } }),
      spaceId: space.id,
      albumId,
      personId,
      tagId,
      ...bucket,
    };
  }
  // The rest of the server's albums: the planner's guess for the Space's albums depends on them.
  for (let n = 0; n < 200; n++) {
    const { album } = await ctx.newAlbum({ ownerId: owner.id, albumName: `other ${n}` });
    await sql`
      INSERT INTO album_asset ("albumId", "assetId")
      SELECT ${album.id}::uuid, id FROM asset WHERE abs(hashtext(id::text)) % 200 = ${n}::int
    `.execute(db);
  }
  await sql`ANALYZE`.execute(db);

  return worlds;
};

const reads = (ctx: Context, { auth, spaceId, albumId, personId, tagId, month, day }: World) => {
  const timeline = ctx.getService(TimelineService);
  const search = ctx.getService(SearchService);
  // A new service per call: it caches unfiltered results, and the cost to measure is the one behind that cache.
  const searchOptions = (dto: SearchOptionsRequestDto) =>
    ctx.getService(GallerySearchService).getSearchOptions(auth, dto);
  const spaces = ctx.getService(SharedSpaceService);
  const albums = ctx.getService(AlbumService);
  const map = ctx.getService(MapService);
  const view = ctx.getService(ViewService);
  const download = ctx.getService(DownloadService);
  const people = ctx.getService(PersonService);
  const galleryPeople = ctx.getService(GalleryPeopleService);

  const Month = TimeBucketSize.Month;
  const Day = TimeBucketSize.Day;
  const both = { userId: auth.user.id, withSharedSpaces: true, visibility: AssetVisibility.Timeline };
  const dimensions = [...searchOptionsDimensions];
  const shared = { withSharedSpaces: true };
  const make = SearchSuggestionType.CAMERA_MAKE;

  return {
    'space: buckets by month': () => timeline.getTimeBuckets(auth, { spaceId, bucketSize: Month }),
    'space: buckets by day': () => timeline.getTimeBuckets(auth, { spaceId, bucketSize: Day }),
    'space: one month': () => timeline.getTimeBucket(auth, { spaceId, bucketSize: Month, timeBucket: month }),
    'space: one day': () => timeline.getTimeBucket(auth, { spaceId, bucketSize: Day, timeBucket: day }),
    'space: covers': () => timeline.getTimeBucketCovers(auth, { spaceId, bucketSize: Month, timeBuckets: [month] }),
    'space: buckets of a person': () => timeline.getTimeBuckets(auth, { spaceId, spacePersonIds: [personId] }),
    'space: buckets of favorites': () => timeline.getTimeBuckets(auth, { spaceId, isFavorite: true }),
    'space: buckets of a tag': () => timeline.getTimeBuckets(auth, { spaceId, tagIds: [tagId] }),
    'space: buckets of a country': () => timeline.getTimeBuckets(auth, { spaceId, country: 'country 3' }),
    'space: filter suggestions of a person': () =>
      search.getFilterSuggestions(auth, { spaceId, personIds: [personId] }),
    'space: filter suggestions of favorites': () => search.getFilterSuggestions(auth, { spaceId, isFavorite: true }),
    'space: filter suggestions of a tag': () => search.getFilterSuggestions(auth, { spaceId, tagIds: [tagId] }),
    'space: filter suggestions': () => search.getFilterSuggestions(auth, { spaceId }),
    'space: make suggestions': () => search.getSearchSuggestions(auth, { spaceId, type: make }),
    'space: tag suggestions': () => search.getTagSuggestions(auth, { spaceId }),
    'space: search options': () => searchOptions({ spaceId, dimensions }),
    'space: search options availability': () => searchOptions({ spaceId }),
    'space: search': () => search.searchMetadata(auth, { spaceId, size: 100 }),
    'space: search statistics': () => search.searchStatistics(auth, { spaceId }),
    'space: search random': () => search.searchRandom(auth, { spaceId, size: 100 }),
    'space: search large files': () => search.searchLargeAssets(auth, { spaceId, size: 100, minFileSize: 0 }),
    'space: map': () => spaces.getMapMarkers(auth, spaceId),
    'space: filtered map': () => spaces.getFilteredMapMarkers(auth, { spaceId }),
    'space: download info': () => download.getDownloadInfo(auth, { spaceId }),
    'space: detail': () => spaces.get(auth, spaceId),
    'space: list': () => spaces.getAll(auth),
    'space: members': () => spaces.getMembers(auth, spaceId),
    'space: linked albums': () => spaces.getLinkedAlbums(auth, spaceId),
    'space: people': () => spaces.getSpacePeople(auth, spaceId),
    'space: people statistics': () => spaces.getSpacePeopleStatistics(auth, spaceId),
    'space: people face statistics': () => spaces.getSpacePeopleFaceStatistics(auth, spaceId),
    'space: person assets': () => spaces.getSpacePersonAssets(auth, spaceId, personId),
    'space: person statistics': () => spaces.getSpacePersonStatistics(auth, spaceId, personId),
    'space: hide preview': () => spaces.getTimelineHidePreview(auth, spaceId),
    'space: album hide preview': () => spaces.getAlbumTimelineHidePreview(auth, spaceId, albumId),
    'album: buckets': () => timeline.getTimeBuckets(auth, { albumId, withStacked: true }),
    'album: filter suggestions': () => search.getFilterSuggestions(auth, { albumId }),
    'album: search options': () => searchOptions({ albumIds: [albumId], dimensions }),
    'album: list': () => albums.getAll(auth, {}),
    'album: map': () => albums.getMapMarkers(auth, albumId),
    'both: buckets by month': () => timeline.getTimeBuckets(auth, { ...both, bucketSize: Month }),
    'both: one month': () => timeline.getTimeBucket(auth, { ...both, bucketSize: Month, timeBucket: month }),
    'both: one day': () => timeline.getTimeBucket(auth, { ...both, bucketSize: Day, timeBucket: day }),
    'both: buckets of favorites': () => timeline.getTimeBuckets(auth, { ...both, isFavorite: true }),
    'both: buckets of a person': () =>
      timeline.getTimeBuckets(auth, { ...both, personIds: [`space-person:${personId}`] }),
    'both: buckets of a tag': () => timeline.getTimeBuckets(auth, { ...both, tagIds: [tagId] }),
    'both: filter suggestions of favorites': () => search.getFilterSuggestions(auth, { ...shared, isFavorite: true }),
    'both: filter suggestions of a tag': () => search.getFilterSuggestions(auth, { ...shared, tagIds: [tagId] }),
    'spaces view: buckets': () => timeline.getTimeBuckets(auth, { ...both, libraryView: LibraryView.Spaces }),
    'personal view: buckets': () => timeline.getTimeBuckets(auth, { ...both, libraryView: LibraryView.Personal }),
    'both: filter suggestions': () => search.getFilterSuggestions(auth, shared),
    'both: make suggestions': () => search.getSearchSuggestions(auth, { ...shared, type: make }),
    'both: tag suggestions': () => search.getTagSuggestions(auth, shared),
    'both: search options': () => searchOptions({ ...shared, visibility: AssetVisibility.Timeline, dimensions }),
    'both: search options availability': () => searchOptions({ ...shared, visibility: AssetVisibility.Timeline }),
    'both: search': () => search.searchMetadata(auth, { ...shared, size: 100 }),
    'both: search V3': () => search.searchMetadata(auth, { ...shared, size: 100, filter: {} }),
    'both: search statistics': () => search.searchStatistics(auth, shared),
    'both: search statistics V3': () => search.searchStatistics(auth, { ...shared, filter: {} }),
    'both: search random': () => search.searchRandom(auth, { ...shared, size: 100 }),
    'both: map': () => map.getMapMarkers(auth, shared),
    'both: filtered map': () => spaces.getFilteredMapMarkers(auth, shared),
    'both: explore': () => search.getExploreData(auth),
    'both: places': () => search.getAssetsByCity(auth),
    'both: folders': () => view.getUniqueOriginalPaths(auth),
    'both: one folder': () => view.getAssetsByOriginalPath(auth, '/sweep/50'),
    'both: tags': () => ctx.getService(TagService).getAll(auth),
    'both: memories': () => ctx.getService(MemoryService).search(auth, {}),
    'both: people': () => people.getAll(auth, { ...shared, page: 1, size: 500 }),
    'both: people statistics': () => galleryPeople.getPeopleStatistics(auth, { ...shared, page: 1, size: 500 }),
    'both: people face statistics': () =>
      galleryPeople.getPeopleFaceStatistics(auth, { ...shared, page: 1, size: 500 }),
  };
};

describe.skipIf(!REPORT)('space read sweep', () => {
  it('times every Space-scoped read', async () => {
    const db = await getKyselyDB();
    const seeding = performance.now();
    const worlds = await seed(db);
    const seeded = Math.round(performance.now() - seeding);
    const { rows } = await sql<{ name: string }>`SELECT current_database() AS name`.execute(db);
    const url = new URL(process.env.IMMICH_TEST_POSTGRES_URL!);
    url.pathname = `/${rows[0].name}`;

    const line = (cells: unknown[]) => appendFileSync(REPORT!, cells.join('\t') + '\n');
    writeFileSync(REPORT!, '');
    line(['space', 'plan', 'read', 'ms', 'slowest statement ms']);
    line(['all', '-', 'seeding', seeded, '']);

    const broken: string[] = [];
    for (const [plan, mode] of Object.entries(PLANS)) {
      // Session defaults of this throwaway database; JIT is off on every Gallery server.
      await sql`ALTER DATABASE ${sql.id(rows[0].name)} SET jit = off`.execute(db);
      await sql`ALTER DATABASE ${sql.id(rows[0].name)} SET statement_timeout = ${sql.lit(LIMIT_MS)}`.execute(db);
      await sql`ALTER DATABASE ${sql.id(rows[0].name)} SET plan_cache_mode = ${sql.lit(mode)}`.execute(db);
      const measured = new Kysely<DB>(getKyselyConfig({ connectionType: 'url', url: url.href }));
      const timer = new StatementTimer();
      const ctx = newContext(measured.withPlugin(timer));
      for (const [size, world] of Object.entries(worlds)) {
        for (const [label, read] of Object.entries(reads(ctx, world))) {
          let cell: string | number = 0;
          for (let run = 0; run < 2; run++) {
            timer.slowest = 0;
            const start = performance.now();
            try {
              await read();
              cell = Math.round(performance.now() - start);
            } catch (error) {
              const { message } = error as Error;
              const limited = message.includes('statement timeout');
              cell = limited ? `>${LIMIT_MS}` : `error: ${message}`;
              broken.push(`${size} ${plan} ${label}: ${limited ? `over ${LIMIT_MS} ms` : message}`);
              break;
            }
          }
          line([size, plan, label, cell, Math.round(timer.slowest)]);
        }
      }
      await measured.destroy();
    }
    expect(broken).toEqual([]);
  }, 3_600_000);
});
