/**
Shared favorites (specs/2026-12-05-shared-favorites-design.md): the edges of the read gate, on every endpoint that takes
`withSharedFavorites`. `shared-favorites-matrix.medium.spec.ts` holds the rule-7 grid; here the photos are placed so that
each condition of `sharingMembers` / `sharedFavoriteExistsFor` is the only thing that keeps a heart private. In
particular BOTH is visible to an actor who is not a member of S (it is also in S2), so the filter must not tell them that
the sharer favorited it.

Expectations come from the spec's truth table (`sharedWith` below), never from the production helper.
*/
import { BadRequestException } from '@nestjs/common';
import { Kysely } from 'kysely';
import { AssetVisibility, SharedLinkType, SharedSpaceRole, TimeBucketSize } from 'src/enum.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { GallerySearchService } from 'src/gallery/services/gallery-search.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MachineLearningRepository } from 'src/repositories/machine-learning.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { SearchService } from 'src/services/search.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { MediumTestContext, newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

const WHEN = new Date('2025-06-15T12:00:00.000Z');
const BUCKET = '2025-06-01';
const EMBEDDING = JSON.stringify(Array.from({ length: 512 }, (_, i) => (i === 0 ? 1 : 0)));

const ACTORS = [...Object.values(SharedSpaceRole), 'non-member', 'admin-non-member'] as const;
type Actor = (typeof ACTORS)[number];
const isMember = (actor: Actor): actor is SharedSpaceRole =>
  (Object.values(SharedSpaceRole) as string[]).includes(actor);

/** The sharer's hearts on S's photos: by each way into a space, and on photos other people own. */
const SHARED_IN_S = ['ARCHIVED', 'BOTH', 'CONTRIBUTED', 'IN_ALBUM', 'IN_LIBRARY', 'MINE_IN_S', 'P'];
/** Hearted by the sharer and in S, but the owner's private state: never visible to another member. */
const PRIVATE_IN_S = new Set(['HIDDEN', 'LOCKED', 'TRASHED']);

const sharedWith = (actor: Actor, shares: boolean) => (isMember(actor) && shares ? SHARED_IN_S : []);

const setup = () => {
  const { ctx } = newMediumService(BaseService, {
    database,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      FilterSuggestionRepository,
      GalleryAssetRepository,
      PartnerRepository,
      PersonRepository,
      SearchRepository,
      SharedSpaceRepository,
      SmartFacetRepository,
      SpaceAlbumRepository,
      UserRepository,
    ],
    mock: [
      EventRepository,
      JobRepository,
      LoggingRepository,
      MachineLearningRepository,
      StorageRepository,
      SystemMetadataRepository,
    ],
  });
  ctx.getMock(JobRepository).queue.mockResolvedValue(void 0);
  ctx.getMock(JobRepository).queueAll.mockResolvedValue(void 0);
  ctx.getMock(SystemMetadataRepository).get.mockResolvedValue({ machineLearning: { clip: { maxDistance: 0.5 } } });
  return {
    ctx,
    spaces: ctx.getService(SharedSpaceService),
    timeline: ctx.getService(TimelineService),
    search: ctx.getService(SearchService),
    searchOptions: ctx.getService(GallerySearchService),
  };
};
type Services = ReturnType<typeof setup>;

const authOf = (user: { id: string; email: string; isAdmin?: boolean }) =>
  factory.auth({ user: { id: user.id, email: user.email, isAdmin: user.isAdmin ?? false } });

const buildWorld = async (ctx: MediumTestContext, actor: Actor) => {
  const { user: host } = await ctx.newUser();
  const { user: sharer } = await ctx.newUser();
  const { user: me } = await ctx.newUser(actor === 'admin-non-member' ? { isAdmin: true } : {});

  const { space: s } = await ctx.newSharedSpace({ createdById: host.id, faceRecognitionEnabled: false });
  await ctx.newSharedSpaceMember({ spaceId: s.id, userId: host.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: s.id, userId: sharer.id, role: SharedSpaceRole.Editor });
  if (isMember(actor)) {
    await ctx.newSharedSpaceMember({ spaceId: s.id, userId: me.id, role: actor });
  }
  // Every actor shares S2 with the sharer, who shares no favorites there.
  const { space: s2 } = await ctx.newSharedSpace({ createdById: sharer.id, faceRecognitionEnabled: false });
  await ctx.newSharedSpaceMember({ spaceId: s2.id, userId: sharer.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: s2.id, userId: me.id, role: SharedSpaceRole.Viewer });

  const ids: Record<string, string> = {};
  const labels = new Map<string, string>();
  const photo = async (
    label: string,
    ownerId: string,
    spaceIds: string[],
    dto: { visibility?: AssetVisibility; deletedAt?: Date; libraryId?: string } = {},
  ) => {
    const { asset } = await ctx.newAsset({ ownerId, fileCreatedAt: WHEN, localDateTime: WHEN, ...dto });
    await ctx.newExif({ assetId: asset.id, timeZone: 'UTC', fileSizeInByte: 1000 });
    await ctx.get(SearchRepository).upsert(asset.id, EMBEDDING);
    for (const spaceId of spaceIds) {
      await ctx.newSharedSpaceAsset({ spaceId, assetId: asset.id, addedById: ownerId });
    }
    ids[label] = asset.id;
    labels.set(asset.id, label);
    return asset.id;
  };

  await photo('P', sharer.id, [s.id]);
  await photo('BOTH', sharer.id, [s.id, s2.id]);
  await photo('ONLY_S2', sharer.id, [s2.id]);
  await photo('NO_SPACE', sharer.id, []);
  await photo('ARCHIVED', sharer.id, [s.id], { visibility: AssetVisibility.Archive });
  await photo('HIDDEN', sharer.id, [s.id], { visibility: AssetVisibility.Hidden });
  await photo('LOCKED', sharer.id, [s.id], { visibility: AssetVisibility.Locked });
  await photo('TRASHED', sharer.id, [s.id], { deletedAt: WHEN });
  await photo('MINE_IN_S', me.id, [s.id]);
  // The actor sees it, the sharer favorited it, and it is in no space: that heart stays private.
  await photo('MINE_NO_SPACE', me.id, []);

  const inAlbum = await photo('IN_ALBUM', sharer.id, []);
  const { album } = await ctx.newAlbum({ ownerId: sharer.id }, [inAlbum]);
  await ctx.newSharedSpaceAlbum({ spaceId: s.id, albumId: album.id, addedById: sharer.id });
  const contributed = await photo('CONTRIBUTED', host.id, []);
  await ctx.newAlbumSpaceAsset({ albumId: album.id, assetId: contributed, spaceId: s.id, addedById: host.id });
  const { library } = await ctx.newLibrary({ ownerId: host.id });
  await photo('IN_LIBRARY', host.id, [], { libraryId: library.id });
  await ctx.newSharedSpaceLibrary({ spaceId: s.id, libraryId: library.id, addedById: host.id });

  await ctx.database
    .insertInto('asset_favorite')
    .values(Object.values(ids).map((assetId) => ({ userId: sharer.id, assetId })))
    .execute();

  // Never the sharer's favorites.
  await photo('NOT_HEARTED', host.id, [s.id]);
  await photo('OWN', me.id, []);
  await ctx.database.insertInto('asset_favorite').values({ userId: me.id, assetId: ids.OWN }).execute();

  return { host, sharer, me, s, s2, album, ids, labels };
};
type World = Awaited<ReturnType<typeof buildWorld>>;

type Favorites = { isFavorite?: boolean; withSharedFavorites?: boolean };
const SHARED: Favorites = { isFavorite: true, withSharedFavorites: true };

/** What each list endpoint returns to `user`, as sorted labels; the counting endpoints are checked against them. */
const readAll = async (
  { timeline, search, searchOptions }: Services,
  world: World,
  user: World['me'],
  spaceId: string | undefined,
  favorites: Favorites,
) => {
  const auth = authOf(user);
  const label = (ids: Iterable<string>) => [...ids].map((id) => world.labels.get(id) ?? id).toSorted();
  const scope = spaceId ? { spaceId } : { withSharedSpaces: true };
  const request = { ...scope, ...favorites };
  const browse = { ...request, ...(!spaceId && { userId: user.id, visibility: AssetVisibility.Timeline }) };
  const query = { ...request, queryAssetId: world.ids.OWN };

  const bucket = JSON.parse(
    await timeline.getTimeBucket(auth, { ...browse, bucketSize: TimeBucketSize.Month, timeBucket: BUCKET }),
  ) as { id: string[] };
  const buckets = await timeline.getTimeBuckets(auth, { ...browse, bucketSize: TimeBucketSize.Month });
  const covers = await timeline.getTimeBucketCovers(auth, {
    ...browse,
    bucketSize: TimeBucketSize.Month,
    timeBuckets: [BUCKET],
  } as never);
  const highlights = await timeline.getTimeBucketHighlights(auth, {
    ...browse,
    bucketSize: TimeBucketSize.Month,
    timeBuckets: [BUCKET],
    limit: 100,
  } as never);
  const metadata = await search.searchMetadata(auth, { ...request, size: 1000 });
  const random = await search.searchRandom(auth, { ...request, size: 1000 });
  const large = await search.searchLargeAssets(auth, { ...request, size: 1000, minFileSize: 0 });
  const statistics = await search.searchStatistics(auth, request);
  const smart = await search.searchSmart(auth, { ...query, size: 1000 });
  const { userId: _, ...browseOptions } = browse as typeof browse & { userId?: string };
  const options = await searchOptions.getSearchOptions(auth, { ...browseOptions, dimensions: ['total'] });
  const queryOptions = await searchOptions.getSearchOptions(auth, { ...query, dimensions: ['total'] });

  return {
    lists: {
      bucket: label(bucket.id),
      highlights: label(highlights.flatMap(({ assets }) => assets.map(({ id }) => id))),
      metadata: label(metadata.assets.items.map(({ id }) => id)),
      random: label(random.map(({ id }) => id)),
      large: label(large.map(({ id }) => id)),
      smart: label(smart.assets.items.map(({ id }) => id)),
    },
    counts: {
      buckets: buckets.reduce((sum, { count }) => sum + count, 0),
      statistics: statistics.total,
      options: options.total,
      queryOptions: queryOptions.total,
    },
    covers: JSON.stringify(covers),
  };
};

/** Every surface's Shared favorites answer is: what it shows with no favorite filter, kept to `hearts`. */
const expectOnly = async (
  services: Services,
  world: World,
  user: World['me'],
  spaceId: string | undefined,
  hearts: string[],
) => {
  const all = await readAll(services, world, user, spaceId, {});
  const shared = await readAll(services, world, user, spaceId, SHARED);

  const expected = Object.fromEntries(
    Object.entries(all.lists).map(([surface, list]) => [surface, list.filter((label) => hearts.includes(label))]),
  ) as typeof all.lists;
  expect(shared.lists).toEqual(expected);
  expect(shared.counts).toEqual({
    buckets: expected.bucket.length,
    statistics: expected.metadata.length,
    options: expected.bucket.length,
    queryOptions: expected.smart.length,
  });
  for (const [id, label] of world.labels) {
    if (!expected.bucket.includes(label)) {
      expect(shared.covers, `cover shows ${label}`).not.toContain(id);
    }
  }
  return { all: all.lists, shared: shared.lists };
};

const share = ({ spaces }: Services, user: World['me'], spaceId: string, shareFavorites = true) =>
  spaces.updateMemberPreferences(authOf(user), spaceId, { shareFavorites });

const hasSharedFavorites = async ({ search, searchOptions }: Services, user: World['me'], spaceId?: string) => {
  const scope = spaceId ? { spaceId } : { withSharedSpaces: true };
  const suggestions = await search.getFilterSuggestions(authOf(user), scope);
  // A filtered request, so the answer never comes from the per-user cache of the unfiltered one.
  const { availability } = await searchOptions.getSearchOptions(authOf(user), {
    ...scope,
    ...(!spaceId && { visibility: AssetVisibility.Timeline }),
    isFavorite: true,
  });
  return { suggestions: suggestions.hasSharedFavorites, options: availability!.hasSharedFavorites };
};

describe('shared favorites: boundaries on every endpoint', () => {
  describe.each(ACTORS)('actor %s', (actor) => {
    it.each([true, false])('sharer shares in S: %s', async (shares) => {
      const services = setup();
      const world = await buildWorld(services.ctx, actor);
      if (shares) {
        await share(services, world.sharer, world.s.id);
      }
      const hearts = sharedWith(actor, shares);

      const photos = await expectOnly(services, world, world.me, undefined, ['OWN', ...hearts]);
      // The premise: a non-member does see BOTH, so only the membership condition keeps the heart from them.
      expect(photos.all.bucket).toContain('BOTH');
      expect(photos.shared.bucket).toEqual(['OWN', ...hearts.filter((label) => label !== 'ARCHIVED')].toSorted());

      // S2, where the sharer does not share: BOTH is there, and sharing in S must not show through.
      const other = await expectOnly(services, world, world.me, world.s2.id, []);
      expect(other.all.bucket).toEqual(['BOTH', 'ONLY_S2']);

      const any = hearts.length > 0;
      expect(await hasSharedFavorites(services, world.me)).toEqual({ suggestions: any, options: any });
      expect(await hasSharedFavorites(services, world.me, world.s2.id)).toEqual({ suggestions: false, options: false });

      if (isMember(actor)) {
        const inSpace = await expectOnly(services, world, world.me, world.s.id, hearts);
        for (const list of [...Object.values(inSpace.shared), ...Object.values(photos.shared)]) {
          expect(list.filter((label) => PRIVATE_IN_S.has(label))).toEqual([]);
        }
        expect(await hasSharedFavorites(services, world.me, world.s.id)).toEqual({ suggestions: any, options: any });
      } else {
        await expect(readAll(services, world, world.me, world.s.id, SHARED)).rejects.toThrow(BadRequestException);
      }
    });
  });

  it('goes one way: a member who does not share keeps their hearts from the one who does', async () => {
    const services = setup();
    const world = await buildWorld(services.ctx, SharedSpaceRole.Editor);
    await share(services, world.sharer, world.s.id);
    await services.ctx.database
      .insertInto('asset_favorite')
      .values({ userId: world.me.id, assetId: world.ids.NOT_HEARTED })
      .execute();

    const readSpace = async (user: World['me']) => {
      const request = { spaceId: world.s.id, ...SHARED, timeBucket: BUCKET };
      const { id } = JSON.parse(await services.timeline.getTimeBucket(authOf(user), request)) as { id: string[] };
      return id.map((assetId) => world.labels.get(assetId));
    };
    expect(await readSpace(world.sharer)).not.toContain('NOT_HEARTED');
    // The host sees the sharer's hearts and not mine.
    const forHost = await readSpace(world.host);
    expect(forHost).toContain('P');
    expect(forHost).not.toContain('NOT_HEARTED');
  });

  it("never reports another member's heart as mine", async () => {
    const services = setup();
    const world = await buildWorld(services.ctx, SharedSpaceRole.Viewer);
    await share(services, world.sharer, world.s.id);
    const auth = authOf(world.me);

    const bucket = JSON.parse(
      await services.timeline.getTimeBucket(auth, { spaceId: world.s.id, ...SHARED, timeBucket: BUCKET }),
    ) as { id: string[]; isFavorite: boolean[] };
    expect(bucket.id.length).toBeGreaterThan(0);
    expect(new Set(bucket.isFavorite)).toEqual(new Set([false]));
    const { assets } = await services.search.searchMetadata(auth, { spaceId: world.s.id, ...SHARED, size: 1000 });
    expect(assets.items.length).toBeGreaterThan(0);
    expect(new Set(assets.items.map(({ isFavorite }) => isFavorite))).toEqual(new Set([false]));
  });

  describe('sharing ends at once', () => {
    const cases: Array<[string, (services: Services, world: World) => Promise<unknown>, string[]]> = [
      ['the sharer switches it off', (services, { sharer, s }) => share(services, sharer, s.id, false), []],
      ['the sharer leaves', ({ spaces }, { sharer, s }) => spaces.removeMember(authOf(sharer), s.id, sharer.id), []],
      [
        'the owner removes the sharer',
        ({ spaces }, { host, sharer, s }) => spaces.removeMember(authOf(host), s.id, sharer.id),
        [],
      ],
      ['the actor leaves', ({ spaces }, { me, s }) => spaces.removeMember(authOf(me), s.id, me.id), []],
      [
        'the sharer leaves and is added again',
        async ({ spaces, ctx }, { sharer, s }) => {
          await spaces.removeMember(authOf(sharer), s.id, sharer.id);
          await ctx.newSharedSpaceMember({ spaceId: s.id, userId: sharer.id, role: SharedSpaceRole.Editor });
        },
        [],
      ],
      [
        'the photo leaves the space',
        ({ spaces }, { host, s, ids }) =>
          spaces.removeAssets(authOf(host), s.id, { assetIds: [ids.BOTH, ids.MINE_IN_S] }),
        ['ARCHIVED', 'CONTRIBUTED', 'IN_ALBUM', 'IN_LIBRARY', 'P'],
      ],
      [
        'the album is unlinked',
        ({ spaces }, { sharer, s, album }) => spaces.unlinkAlbum(authOf(sharer), s.id, album.id),
        ['ARCHIVED', 'BOTH', 'IN_LIBRARY', 'MINE_IN_S', 'P'],
      ],
    ];

    it.each(cases)('%s', async (_, change, left) => {
      const services = setup();
      const world = await buildWorld(services.ctx, SharedSpaceRole.Editor);
      await share(services, world.sharer, world.s.id);
      const before = await expectOnly(services, world, world.me, undefined, ['OWN', ...SHARED_IN_S]);
      expect(before.shared.bucket).toContain('BOTH');

      await change(services, world);

      await expectOnly(services, world, world.me, undefined, ['OWN', ...left]);
      const any = left.length > 0;
      expect(await hasSharedFavorites(services, world.me)).toEqual({ suggestions: any, options: any });
    });
  });

  it('refuses a shared link, which has no favorites of its own', async () => {
    const services = setup();
    const world = await buildWorld(services.ctx, SharedSpaceRole.Editor);
    await share(services, world.sharer, world.s.id);
    const { sharedLink } = await services.ctx.newSharedLink({
      userId: world.sharer.id,
      type: SharedLinkType.Album,
      albumId: world.album.id,
    });
    const auth = factory.auth({ user: { id: world.sharer.id, email: world.sharer.email }, sharedLink });

    const albumId = world.album.id;
    await expect(services.timeline.getTimeBucket(auth, { albumId, ...SHARED, timeBucket: BUCKET })).rejects.toThrow(
      BadRequestException,
    );
    await expect(services.search.searchMetadata(auth, { albumIds: [albumId], ...SHARED, size: 10 })).rejects.toThrow(
      BadRequestException,
    );
  });
});
