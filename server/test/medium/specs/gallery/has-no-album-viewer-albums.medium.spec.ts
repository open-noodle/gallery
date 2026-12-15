/**
#1162: "Has no album" (`isNotInAlbum`) means no album the VIEWER can see, and "In an album" (`isInAlbum`) is its exact
complement, on every surface that offers the two filters and on their availability flags.

The reported case: A owns an album linked to a space; B, a space Editor, adds B's own photo to it (an `album_asset`
row); A then unlinks the album. The photo stays in A's album, which B can no longer open, so for B it is in no album.
Every surface still counted A's album and left B's photo out of "Has no album".

The albums a viewer can see (written from the rule, not from the SQL):
- albums the viewer owns or that are shared with them (`album_user`, any role);
- albums linked to a space the viewer is a member of.

World: B shares their photos with A as a timeline partner, so A's surfaces also carry B's photos.
- `aAsset` (A) and `contributed` (B) sit in A's album X, unlinked from the space after B added `contributed`;
- `stillLinked` (B) sits in A's album W, which stays linked to the space;
- `ownAlbum` (B) sits in B's own album Y, which A cannot see;
- `loose` (B) is in no album.

Each surface is run unfiltered, with "Has no album" and with "In an album": the two filtered sets must split the
unfiltered one exactly as the table below says. Upstream's structured search (V3) keeps Immich's `hasAlbums`, any album
at all (specs/2026-10-10-gallery-on-immich-layering-design.md); the last case pins that.

Mutation-checked: with `inViewerAlbum` returning upstream's any-album predicate, every surface fails except A's map,
whose universe is A's own photos; without its space arm, every surface fails for B.
*/
import { Kysely } from 'kysely';
import { AssetVisibility, TimeBucketSize } from 'src/enum.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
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
import { EventRepository } from 'src/repositories/event.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MapRepository } from 'src/repositories/map.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { AlbumService } from 'src/services/album.service.js';
import { BaseService } from 'src/services/base.service.js';
import { SearchService } from 'src/services/search.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory, newUuid } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

const TAKEN = new Date('2024-03-15T12:00:00.000Z');
const embedding = `[${Array.from({ length: 512 }, () => '0.01').join(',')}]`;

type Label = 'aAsset' | 'contributed' | 'stillLinked' | 'ownAlbum' | 'loose';
type Actor = 'A' | 'B';

/** The truth table: the photos each viewer finds "In an album". Everything else a surface returns is "Has no album". */
const IN_ALBUM: Record<Actor, Label[]> = {
  // X and W are A's own albums. Y is B's private album, which A cannot see.
  A: ['aAsset', 'contributed', 'stillLinked'],
  // Y is B's own; W is linked to B's space. X left the space, so `contributed` is in no album B can see.
  B: ['ownAlbum', 'stillLinked'],
};

const auth = (id: string) => factory.auth({ user: { id } });

const seed = async ({ unlink }: { unlink: boolean }) => {
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetEditRepository,
      AssetFavoriteRepository,
      AssetRepository,
      ConfigRepository,
      CryptoRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      FilterSuggestionRepository,
      GalleryAssetRepository,
      GalleryPersonRepository,
      MapRepository,
      PartnerRepository,
      PersonRepository,
      SearchRepository,
      SharedSpaceRepository,
      SmartFacetRepository,
      SpaceAlbumRepository,
      SystemMetadataRepository,
      TagRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository, StorageRepository],
  });
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();

  const { user: a } = await ctx.newUser();
  const { user: b } = await ctx.newUser();
  await ctx.newPartner({ sharedById: b.id, sharedWithId: a.id, inTimeline: true });
  const { space } = await ctx.newSharedSpace({ createdById: a.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: a.id, role: 'owner' });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: b.id, role: 'editor' });

  const labels = new Map<string, Label>();
  const ids = {} as Record<Label, string>;
  const newAsset = async (label: Label, ownerId: string) => {
    const id = newUuid();
    await ctx.newAsset({ id, ownerId, fileCreatedAt: TAKEN, fileModifiedAt: TAKEN, localDateTime: TAKEN });
    // Fixture values carry the label, so facet lists map back to photos.
    await ctx.newExif({ assetId: id, country: `country-${label}`, latitude: 10, longitude: 10 });
    await ctx.database.insertInto('smart_search').values({ assetId: id, embedding }).execute();
    labels.set(id, label);
    ids[label] = id;
    return id;
  };

  const aAsset = await newAsset('aAsset', a.id);
  const contributed = await newAsset('contributed', b.id);
  const stillLinked = await newAsset('stillLinked', b.id);
  const ownAlbum = await newAsset('ownAlbum', b.id);
  await newAsset('loose', b.id);

  const { album: albumX } = await ctx.newAlbum({ ownerId: a.id, albumName: 'X' }, [aAsset]);
  const { album: albumW } = await ctx.newAlbum({ ownerId: a.id, albumName: 'W' }, []);
  await ctx.newAlbum({ ownerId: b.id, albumName: 'Y' }, [ownAlbum]);

  const authA = auth(a.id);
  const authB = auth(b.id);
  const spaces = ctx.getService(SharedSpaceService);
  await spaces.linkAlbum(authA, space.id, albumX.id);
  await spaces.linkAlbum(authA, space.id, albumW.id);

  // B adds B's own photos through the space, as the album page does: they become `album_asset` rows of A's albums.
  const albums = ctx.getService(AlbumService);
  for (const [albumId, assetId] of [
    [albumX.id, contributed],
    [albumW.id, stillLinked],
  ]) {
    const [result] = await albums.addAssets(authB, albumId, { ids: [assetId] });
    expect(result).toMatchObject({ id: assetId, success: true });
  }
  const rows = await ctx.database
    .selectFrom('album_asset')
    .select('albumId')
    .where('assetId', 'in', [contributed, stillLinked])
    .orderBy('albumId')
    .execute();
  expect(rows.map(({ albumId }) => albumId).toSorted()).toEqual([albumX.id, albumW.id].toSorted());

  if (unlink) {
    await spaces.unlinkAlbum(authA, space.id, albumX.id);
  }

  return { ctx, labels, ids, actors: { A: authA, B: authB } satisfies Record<Actor, unknown> };
};

type World = Awaited<ReturnType<typeof seed>>;
type Auth = ReturnType<typeof auth>;
type AlbumFilter = 'none' | 'notIn' | 'in';

const fromCountries = (countries: string[]) => countries.map((country) => country.replace(/^country-/, '')).toSorted();
const flat = (filter: AlbumFilter) => ({
  ...(filter === 'notIn' && { isNotInAlbum: true }),
  ...(filter === 'in' && { isInAlbum: true }),
});

/** Each surface, by the photo labels it returns for one album filter. */
const surfaces = (world: World) => {
  const { ctx, labels, ids } = world;
  const toLabels = (assetIds: string[]) => assetIds.map((id) => labels.get(id) ?? `unknown:${id}`).toSorted();
  // The photo a smart search ranks by: one the viewer owns.
  const queryAssetId = (auth: Auth) => (auth.user.id === world.actors.B.user.id ? ids.loose : ids.aAsset);
  const timeline = ctx.getService(TimelineService);
  const search = ctx.getService(SearchService);
  const options = ctx.getService(GallerySearchService);
  const map = ctx.getService(SharedSpaceService);

  return {
    timeline: async (auth: Auth, filter: AlbumFilter) => {
      const dto = {
        userId: auth.user.id,
        withPartners: true,
        visibility: AssetVisibility.Timeline,
        bucketSize: TimeBucketSize.Month,
        ...flat(filter),
      };
      const found: string[] = [];
      for (const { timeBucket } of await timeline.getTimeBuckets(auth, dto)) {
        const bucket = JSON.parse(await timeline.getTimeBucket(auth, { ...dto, timeBucket })) as { id: string[] };
        found.push(...bucket.id);
      }
      return toLabels(found);
    },
    searchMetadata: async (auth: Auth, filter: AlbumFilter) => {
      const { assets } = await search.searchMetadata(auth, { size: 1000, ...flat(filter) });
      return toLabels(assets.items.map(({ id }) => id));
    },
    searchV3: async (auth: Auth, filter: AlbumFilter) => {
      // Not in the matrix: V3 keeps upstream's rule. See the last case.
      const { assets } = await search.searchMetadata(auth, {
        size: 1000,
        filter: filter === 'none' ? {} : { hasAlbums: { eq: filter === 'in' } },
      });
      return toLabels(assets.items.map(({ id }) => id));
    },
    searchSmart: async (auth: Auth, filter: AlbumFilter) => {
      const { assets } = await search.searchSmart(auth, {
        queryAssetId: queryAssetId(auth),
        size: 1000,
        ...flat(filter),
      });
      return toLabels(assets.items.map(({ id }) => id));
    },
    filterSuggestions: async (auth: Auth, filter: AlbumFilter) => {
      const { countries } = await search.getFilterSuggestions(auth, flat(filter));
      return fromCountries(countries);
    },
    smartFacets: async (auth: Auth, filter: AlbumFilter) => {
      const { countries } = await search.searchSmartFacets(auth, { queryAssetId: queryAssetId(auth), ...flat(filter) });
      return fromCountries(countries);
    },
    searchOptions: async (auth: Auth, filter: AlbumFilter) => {
      const { countries } = await options.getSearchOptions(auth, {
        withPartners: true,
        visibility: AssetVisibility.Timeline,
        dimensions: ['places'],
        ...flat(filter),
      });
      return fromCountries(countries!.map(({ country }) => country));
    },
    map: async (auth: Auth, filter: AlbumFilter) => {
      const markers = await map.getFilteredMapMarkers(auth, flat(filter));
      return toLabels(markers.map(({ id }) => id));
    },
  };
};

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

describe('#1162 "Has no album" counts only the albums the viewer can see', () => {
  let world: World;

  beforeAll(async () => {
    world = await seed({ unlink: true });
  });

  const surfaceNames = [
    'timeline',
    'searchMetadata',
    'searchSmart',
    'filterSuggestions',
    'smartFacets',
    'searchOptions',
    'map',
  ] as const;

  describe.each(surfaceNames)('%s', (surface) => {
    it.each(['A', 'B'] as const)('splits what %s sees by the albums they can see', async (actor) => {
      const run = surfaces(world)[surface];
      const auth = world.actors[actor];
      const all = await run(auth, 'none');
      const inAlbum = all.filter((label) => (IN_ALBUM[actor] as string[]).includes(label));
      const notInAlbum = all.filter((label) => !(IN_ALBUM[actor] as string[]).includes(label));

      expect({ notIn: await run(auth, 'notIn'), in: await run(auth, 'in') }).toEqual({
        notIn: notInAlbum,
        in: inAlbum,
      });
      if (actor === 'B') {
        // Not vacuous: B's surfaces all carry B's four photos, the reported one included.
        expect(all).toEqual(expect.arrayContaining(['contributed', 'loose', 'ownAlbum', 'stillLinked']));
      }
    });
  });

  it('reports both album chips as available to B when only the unlinked photo matches', async () => {
    const auth = world.actors.B;
    const search = world.ctx.getService(SearchService);
    const options = world.ctx.getService(GallerySearchService);
    const country = 'country-contributed';

    const suggestions = await search.getFilterSuggestions(auth, { country });
    const facets = await search.searchSmartFacets(auth, { queryAssetId: world.ids.loose, country });
    const browse = await options.getSearchOptions(auth, {
      withPartners: true,
      visibility: AssetVisibility.Timeline,
      country,
      dimensions: ['availability'],
    });
    const query = await options.getSearchOptions(auth, {
      queryAssetId: world.ids.loose,
      country,
      dimensions: ['availability'],
    });

    const expected = { hasAssetsInAlbum: false, hasAssetsNotInAlbum: true };
    expect({
      suggestions: {
        hasAssetsInAlbum: suggestions.hasAssetsInAlbum,
        hasAssetsNotInAlbum: suggestions.hasAssetsNotInAlbum,
      },
      facets: { hasAssetsInAlbum: facets.hasAssetsInAlbum, hasAssetsNotInAlbum: facets.hasAssetsNotInAlbum },
      browse: {
        hasAssetsInAlbum: browse.availability!.hasAssetsInAlbum,
        hasAssetsNotInAlbum: browse.availability!.hasAssetsNotInAlbum,
      },
      query: {
        hasAssetsInAlbum: query.availability!.hasAssetsInAlbum,
        hasAssetsNotInAlbum: query.availability!.hasAssetsNotInAlbum,
      },
    }).toEqual({ suggestions: expected, facets: expected, browse: expected, query: expected });
  });
});

describe('#1162 while the album is still linked to the space', () => {
  it('counts the space album as one B can see', async () => {
    const world = await seed({ unlink: false });
    const run = surfaces(world);
    const auth = world.actors.B;
    for (const surface of ['timeline', 'searchMetadata', 'searchV3'] as const) {
      expect({ surface, notIn: await run[surface](auth, 'notIn') }).toEqual({ surface, notIn: ['loose'] });
      expect({ surface, in: await run[surface](auth, 'in') }).toEqual({
        surface,
        in: ['contributed', 'ownAlbum', 'stillLinked'],
      });
    }
  });
});

describe('#1162 search V3', () => {
  it("keeps upstream's hasAlbums: any album at all", async () => {
    const world = await seed({ unlink: true });
    const run = surfaces(world);
    expect(await run.searchV3(world.actors.B, 'notIn')).toEqual(['loose']);
    expect(await run.searchV3(world.actors.B, 'in')).toEqual(['contributed', 'ownAlbum', 'stillLinked']);
  });
});
