/**
Shared favorites (specs/2026-12-05-shared-favorites-design.md), the rule-7 matrix.

Two gates, every actor:
  - the write gate: who may switch `shareFavorites` on a member row (only the member, on their own row);
  - the read gate: which favorites the "Shared favorites" filter shows, on every surface that offers it.

Expectations come from the spec's truth table (`expected` below), never from the production helper. The grid is
snapshotted. Mutation-checked: with the `shareFavorites = true` join condition removed from
`sharedFavoriteExistsFor`, the "off" rows fail; with the `spaceAssetPathBranches` condition removed, R appears and the
grid fails.
*/
import { BadRequestException, ForbiddenException } from '@nestjs/common';
import { Kysely } from 'kysely';
import { SearchSuggestionRequestDto } from 'src/dtos/search.dto.js';
import { AssetVisibility, SharedSpaceRole, TimeBucketSize } from 'src/enum.js';
import { SearchOptionsRequestDto } from 'src/gallery/dtos/search.dto.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { GallerySearchService } from 'src/gallery/services/gallery-search.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetFavoriteRepository } from 'src/repositories/asset-favorite.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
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

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const WHEN = new Date('2025-06-15T12:00:00.000Z');
const BUCKET = '2025-06-01';

/** Every actor rule 7 asks for: each role from the enum, a non-member, a server admin who is not a member. */
const ACTORS = [...Object.values(SharedSpaceRole), 'non-member', 'admin-non-member'] as const;
type Actor = (typeof ACTORS)[number];
const isMember = (actor: Actor): actor is SharedSpaceRole =>
  (Object.values(SharedSpaceRole) as string[]).includes(actor);

type Labels = string[] | 'denied';
type Probe = boolean | 'denied';
interface Reads {
  spaceTabShared: Labels;
  spaceTabPlain: Labels;
  photosShared: Labels;
  photosPlain: Labels;
  searchShared: Labels;
  suggestionsPhotos: Probe;
  suggestionsSpace: Probe;
  /** The web filter panel's second-level lists (`GET /search/suggestions`): the cities under a country. */
  citiesPhotos: Labels;
  citiesSpace: Labels;
  /** `POST /search/options` (the mobile app's filters): the Shared favorites total and the chip's probe. */
  optionsPhotos: 'denied' | { total: number; hasSharedFavorites: boolean };
  optionsSpace: 'denied' | { total: number; hasSharedFavorites: boolean };
}

/**
The spec's truth table. P and PA are the sharer's favorites on S (direct and through a linked album); R is their
favorite on S2, where they do not share; Q their favorite on a photo in no space; N an S photo nobody favorited; OWN the
actor's own favorite. Q, R and N are never a shared favorite; OWN always shows where the actor's own photos do.
*/
const expected = (actor: Actor, shares: boolean): Reads => {
  const shared = isMember(actor) && shares ? ['P', 'PA'] : [];
  return {
    spaceTabShared: isMember(actor) ? shared : 'denied',
    // The plain Favorites filter keeps #763's meaning: the actor's own favorites only (none of them is in S).
    spaceTabPlain: isMember(actor) ? [] : 'denied',
    photosShared: ['OWN', ...shared].toSorted(),
    photosPlain: ['OWN'],
    searchShared: ['OWN', ...shared].toSorted(),
    suggestionsPhotos: shared.length > 0,
    suggestionsSpace: isMember(actor) ? shared.length > 0 : 'denied',
    citiesPhotos: ['OWN', ...shared].toSorted(),
    citiesSpace: isMember(actor) ? shared : 'denied',
    optionsPhotos: { total: 1 + shared.length, hasSharedFavorites: shared.length > 0 },
    optionsSpace: isMember(actor) ? { total: shared.length, hasSharedFavorites: shared.length > 0 } : 'denied',
  };
};

const setup = () => {
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetFavoriteRepository,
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
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, StorageRepository],
  });
  ctx.getMock(JobRepository).queue.mockResolvedValue(void 0);
  return {
    ctx,
    spaces: ctx.getService(SharedSpaceService),
    timeline: ctx.getService(TimelineService),
    search: ctx.getService(SearchService),
    searchOptions: ctx.getService(GallerySearchService),
  };
};

const mkAsset = async (ctx: MediumTestContext, ownerId: string) => {
  const { asset } = await ctx.newAsset({
    ownerId,
    fileCreatedAt: WHEN,
    localDateTime: WHEN,
    width: 400,
    height: 300,
    thumbhash: Buffer.from('t'),
  });
  await ctx.newExif({ assetId: asset.id, timeZone: 'UTC' });
  return asset.id;
};

type User = { id: string; email: string; isAdmin?: boolean };
const authOf = (user: User) =>
  factory.auth({ user: { id: user.id, email: user.email, isAdmin: user.isAdmin ?? false } });

const favorite = (ctx: MediumTestContext, userId: string, assetId: string) =>
  ctx.database.insertInto('asset_favorite').values({ userId, assetId }).execute();

/**
Space S: host (owner), the sharer M (editor) and, when a member, the actor. Space S2: M (owner) and the actor (viewer),
so R is visible to the actor and only the per-space setting keeps it out.
*/
const buildWorld = async (ctx: MediumTestContext, actor: Actor) => {
  const { user: host } = await ctx.newUser();
  const { user: sharer } = await ctx.newUser();
  const { user: actorUser } = await ctx.newUser(actor === 'admin-non-member' ? { isAdmin: true } : {});

  const { space } = await ctx.newSharedSpace({ createdById: host.id, faceRecognitionEnabled: false });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: host.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: sharer.id, role: SharedSpaceRole.Editor });
  if (isMember(actor)) {
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: actorUser.id, role: actor });
  }

  const { space: space2 } = await ctx.newSharedSpace({ createdById: sharer.id, faceRecognitionEnabled: false });
  await ctx.newSharedSpaceMember({ spaceId: space2.id, userId: sharer.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space2.id, userId: actorUser.id, role: SharedSpaceRole.Viewer });

  const labels = new Map<string, string>();
  const P = await mkAsset(ctx, sharer.id);
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: P, addedById: sharer.id });
  const PA = await mkAsset(ctx, sharer.id);
  const { result: album } = await ctx.newAlbum({ ownerId: sharer.id, albumName: `shared-favorites-${actor}` });
  await ctx.newAlbumAsset({ albumId: album.id, assetId: PA });
  await ctx.get(SharedSpaceRepository).addAlbum({ spaceId: space.id, albumId: album.id, addedById: sharer.id });
  const Q = await mkAsset(ctx, sharer.id);
  const R = await mkAsset(ctx, sharer.id);
  await ctx.newSharedSpaceAsset({ spaceId: space2.id, assetId: R, addedById: sharer.id });
  const N = await mkAsset(ctx, host.id);
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: N, addedById: host.id });
  const OWN = await mkAsset(ctx, actorUser.id);

  for (const id of [P, PA, Q, R]) {
    await favorite(ctx, sharer.id, id);
  }
  await favorite(ctx, actorUser.id, OWN);
  for (const [name, id] of Object.entries({ P, PA, Q, R, N, OWN })) {
    labels.set(id, name);
    await ctx.database
      .updateTable('asset_exif')
      .set({ country: 'Atlantis', city: name })
      .where('assetId', '=', id)
      .execute();
  }

  return { host, sharer, actor: actorUser as User, space, space2, labels };
};

type World = Awaited<ReturnType<typeof buildWorld>>;

const attempt = async <T>(fn: () => Promise<T>): Promise<T | 'denied'> => {
  try {
    return await fn();
  } catch (error) {
    // A non-member is refused with 403 by the space service and with 400 by requireAccess (no read access).
    if (
      error instanceof ForbiddenException ||
      (error instanceof BadRequestException && error.message.startsWith('Not found or no'))
    ) {
      return 'denied';
    }
    throw error;
  }
};

const labelsOf = (world: World, ids: Iterable<string>) => [...ids].map((id) => world.labels.get(id) ?? id).toSorted();

const read = async (services: ReturnType<typeof setup>, world: World): Promise<Reads> => {
  const auth = authOf(world.actor);
  const bucket = async (dto: Record<string, unknown>) =>
    attempt(async () => {
      const json = await services.timeline.getTimeBucket(auth, {
        bucketSize: TimeBucketSize.Month,
        timeBucket: BUCKET,
        ...dto,
      });
      return labelsOf(world, (JSON.parse(json) as { id?: string[] }).id ?? []);
    });
  const photos = { userId: world.actor.id, visibility: AssetVisibility.Timeline, withSharedSpaces: true };
  // The total under Shared favorites, and the probe on the same screen with no filter (it ignores the favourite one).
  const options = (scope: SearchOptionsRequestDto) =>
    attempt(async () => {
      const filtered = await services.searchOptions.getSearchOptions(auth, {
        ...scope,
        isFavorite: true,
        withSharedFavorites: true,
        dimensions: ['total'],
      });
      const { availability } = await services.searchOptions.getSearchOptions(auth, scope);
      return { total: filtered.total!, hasSharedFavorites: availability!.hasSharedFavorites! };
    });

  // Through the request's schema, which drops a field it does not know.
  const cities = (scope: Record<string, unknown>) =>
    attempt(async () => {
      const dto = SearchSuggestionRequestDto.schema.parse({
        type: 'city',
        country: 'Atlantis',
        isFavorite: 'true',
        withSharedFavorites: 'true',
        ...scope,
      });
      return ((await services.search.getSearchSuggestions(auth, dto)) as string[]).toSorted();
    });

  return {
    spaceTabShared: await bucket({ spaceId: world.space.id, isFavorite: true, withSharedFavorites: true }),
    spaceTabPlain: await bucket({ spaceId: world.space.id, isFavorite: true }),
    photosShared: await bucket({ ...photos, isFavorite: true, withSharedFavorites: true }),
    photosPlain: await bucket({ ...photos, isFavorite: true }),
    searchShared: await attempt(async () => {
      const { assets } = await services.search.searchMetadata(auth, {
        withSharedSpaces: true,
        isFavorite: true,
        withSharedFavorites: true,
        size: 1000,
      });
      return labelsOf(
        world,
        assets.items.map(({ id }) => id),
      );
    }),
    suggestionsPhotos: await attempt(async () => {
      const facets = await services.search.getFilterSuggestions(auth, { withSharedSpaces: true });
      return facets.hasSharedFavorites ?? false;
    }),
    suggestionsSpace: await attempt(async () => {
      const facets = await services.search.getFilterSuggestions(auth, { spaceId: world.space.id });
      return facets.hasSharedFavorites ?? false;
    }),
    citiesPhotos: await cities({ withSharedSpaces: 'true' }),
    citiesSpace: await cities({ spaceId: world.space.id }),
    optionsPhotos: await options({ withSharedSpaces: true, visibility: AssetVisibility.Timeline }),
    optionsSpace: await options({ spaceId: world.space.id }),
  };
};

const shareFavoritesRows = async (ctx: MediumTestContext, spaceIds: string[]) =>
  ctx.database
    .selectFrom('shared_space_member')
    .select(['spaceId', 'userId', 'shareFavorites'])
    .where('spaceId', 'in', spaceIds)
    .orderBy('spaceId')
    .orderBy('userId')
    .execute();

describe('shared favorites: read gate (spec truth table)', () => {
  const grid: Record<string, Reads> = {};

  describe.each(ACTORS)('actor %s', (actor) => {
    it.each([true, false])('sharer shares in S: %s', async (shares) => {
      const services = setup();
      const world = await buildWorld(services.ctx, actor);
      if (shares) {
        // Through the real write path, as the sharer.
        await services.spaces.updateMemberPreferences(authOf(world.sharer), world.space.id, { shareFavorites: true });
      }

      const reads = await read(services, world);
      grid[`${actor} / ${shares ? 'on' : 'off'}`] = reads;
      expect(reads).toEqual(expected(actor, shares));
    });
  });

  // Runs last in this describe: the whole outcome grid, one entry per actor and setting.
  it('outcome grid', () => {
    expect(Object.keys(grid)).toHaveLength(ACTORS.length * 2);
    expect(grid).toMatchSnapshot();
  });
});

describe('shared favorites: write gate', () => {
  it.each(ACTORS)('%s switching shareFavorites on S', async (actor) => {
    const services = setup();
    const world = await buildWorld(services.ctx, actor);
    const before = await shareFavoritesRows(services.ctx, [world.space.id, world.space2.id]);

    const result = await attempt(() =>
      services.spaces.updateMemberPreferences(authOf(world.actor), world.space.id, { shareFavorites: true }),
    );
    const after = await shareFavoritesRows(services.ctx, [world.space.id, world.space2.id]);

    if (isMember(actor)) {
      expect(result).toMatchObject({ userId: world.actor.id, shareFavorites: true });
      // Exactly one row changed, the actor's own on S.
      const changed = after.filter((row, i) => row.shareFavorites !== before[i].shareFavorites);
      expect(changed).toEqual([{ spaceId: world.space.id, userId: world.actor.id, shareFavorites: true }]);
    } else {
      expect(result).toBe('denied');
      expect(after).toEqual(before);
    }
  });

  it("no role can switch another member's setting: an owner's member update leaves it alone", async () => {
    const services = setup();
    const world = await buildWorld(services.ctx, SharedSpaceRole.Owner);
    const before = await shareFavoritesRows(services.ctx, [world.space.id]);

    await services.spaces.updateMember(authOf(world.host), world.space.id, world.sharer.id, {
      role: SharedSpaceRole.Viewer,
      // Not part of the DTO (the validation pipe strips it); passed straight to the service to prove it is ignored.
      shareFavorites: true,
    } as never);

    const after = await shareFavoritesRows(services.ctx, [world.space.id]);
    expect(after).toEqual(before);
  });
});
