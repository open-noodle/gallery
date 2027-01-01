/**
AI stars (specs/2026-12-27-ai-stars-design.md): a mark a model puts on a photo, one per photo, apart from everyone's
favorites. The matrix signs in through `AuthService.authenticate` with the route's own permission; its expectations are
the design's table, and the rows are read back after every request.
*/
import { Kysely } from 'kysely';
import { randomBytes } from 'node:crypto';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import {
  AlbumUserRole,
  AssetVisibility,
  Permission,
  SharedLinkType,
  SharedSpaceActivityType,
  TimeBucketSize,
} from 'src/enum.js';
import { SharedSpaceRole } from 'src/gallery/enum.js';
import { AiStarRepository } from 'src/gallery/repositories/ai-star.repository.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
import { GalleryAssetService } from 'src/gallery/services/gallery-asset.service.js';
import { GallerySearchService } from 'src/gallery/services/gallery-search.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { ApiKeyRepository } from 'src/repositories/api-key.repository.js';
import { AssetFavoriteRepository } from 'src/repositories/asset-favorite.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { SessionRepository } from 'src/repositories/session.repository.js';
import { SharedLinkRepository } from 'src/repositories/shared-link.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StackRepository } from 'src/repositories/stack.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { AuthService } from 'src/services/auth.service.js';
import { SearchService } from 'src/services/search.service.js';
import { StackService } from 'src/services/stack.service.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

const TAKEN = new Date('2024-03-15T12:00:00.000Z');

const setup = async () => {
  const { sut: authService, ctx } = newMediumService(AuthService, {
    database,
    real: [
      AccessRepository,
      AiStarRepository,
      AlbumRepository,
      ApiKeyRepository,
      AssetFavoriteRepository,
      AssetRepository,
      ConfigRepository,
      CryptoRepository,
      DatabaseRepository,
      FilterSuggestionRepository,
      PartnerRepository,
      PersonRepository,
      SearchRepository,
      SessionRepository,
      SharedLinkRepository,
      SharedSpaceRepository,
      SmartFacetRepository,
      StackRepository,
      SystemMetadataRepository,
      TagRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository],
  });
  ctx.getMock(EventRepository).emit.mockResolvedValue();

  const { user: owner } = await ctx.newUser();
  const photo = async (ownerId = owner.id) => {
    const { asset } = await ctx.newAsset({ ownerId, fileCreatedAt: TAKEN, localDateTime: TAKEN });
    await ctx.newExif({ assetId: asset.id, make: 'Camera' });
    return asset.id;
  };
  const enter = async (userId: string, permission: Permission = Permission.AssetUpdate) => {
    const secret = randomBytes(16).toString('hex');
    await ctx.get(ApiKeyRepository).create({
      userId,
      name: 'key',
      permissions: [Permission.All],
      key: ctx.get(CryptoRepository).hashSha256(secret),
    });
    return authService.authenticate({
      headers: { 'x-api-key': secret, 'x-gallery-app': '99.0.0' },
      queryParams: {},
      metadata: { adminRoute: false, sharedLinkRoute: false, permission, uri: '/test' },
    });
  };
  const stars = async (ids: string[]) => {
    const starred = await ctx.get(AiStarRepository).getStarred(ids);
    return ids.filter((id) => starred.has(id));
  };

  return { ctx, owner, photo, enter, stars, sut: ctx.getService(GalleryAssetService) };
};

const favorites = () =>
  database.selectFrom('asset_favorite').selectAll().orderBy('assetId').orderBy('userId').execute();

describe('AI stars', () => {
  it('sets, sets again and clears in bulk, and leaves favorites alone', async () => {
    const { ctx, sut, owner, photo, enter, stars } = await setup();
    const [a, b, c] = [await photo(), await photo(), await photo()];
    const auth = await enter(owner.id);
    await ctx.get(AssetFavoriteRepository).addAll(owner.id, [b, c]);
    const before = await favorites();

    await sut.updateAiStars(auth, { ids: [a, b], isAiStarred: true });
    await sut.updateAiStars(auth, { ids: [a, b], isAiStarred: true });
    await expect(stars([a, b, c])).resolves.toEqual([a, b]);

    await sut.updateAiStars(auth, { ids: [b, c], isAiStarred: false });
    await expect(stars([a, b, c])).resolves.toEqual([a]);
    await expect(favorites()).resolves.toEqual(before);
  });

  // The edit rule of descriptions and ratings. A refused request changes nothing, not even the photos it could have.
  it.each([
    ['owner', true],
    ['space owner', true],
    ['space editor', true],
    ['space viewer', false],
    ['album editor', false],
    ['album viewer', false],
    ['partner', false],
    ['stranger', false],
    ['administrator', false],
  ] as const)('%s may set and clear: %s', async (actor, allowed) => {
    const { ctx, sut, owner, photo, enter, stars } = await setup();
    const { user: other } = await ctx.newUser({ isAdmin: actor === 'administrator' });
    const id = await photo();
    const userId = actor === 'owner' ? owner.id : other.id;
    const spaceRole = {
      'space owner': SharedSpaceRole.Owner,
      'space editor': SharedSpaceRole.Editor,
      'space viewer': SharedSpaceRole.Viewer,
    }[actor as string];
    if (spaceRole) {
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId, role: spaceRole });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: id });
    } else if (actor === 'album editor' || actor === 'album viewer') {
      const { album } = await ctx.newAlbum({ ownerId: owner.id }, [id]);
      const role = actor === 'album editor' ? AlbumUserRole.Editor : AlbumUserRole.Viewer;
      await ctx.newAlbumUser({ albumId: album.id, userId, role });
    } else if (actor === 'partner') {
      await ctx.newPartner({ sharedById: owner.id, sharedWithId: userId, inTimeline: true });
    }
    const own = await photo(userId);
    const auth = await enter(userId);
    const attempt = (isAiStarred: boolean) =>
      sut
        .updateAiStars(auth, { ids: [own, id], isAiStarred })
        .then(() => true)
        .catch(() => false);

    await expect(attempt(true)).resolves.toBe(allowed);
    await expect(stars([own, id])).resolves.toEqual(allowed ? [own, id] : []);
    // the space is told of a change to a member's photo, never of one's own or of a refused one
    const activity = await database
      .selectFrom('shared_space_activity')
      .select(['type', 'data'])
      .where('userId', '=', userId)
      .execute();
    expect(activity).toEqual(
      allowed && actor !== 'owner'
        ? [{ type: SharedSpaceActivityType.AssetEdit, data: { count: 1, assetIds: [id] } }]
        : [],
    );
    await ctx.get(AiStarRepository).addAll([own, id]);
    await expect(attempt(false)).resolves.toBe(allowed);
    await expect(stars([own, id])).resolves.toEqual(allowed ? [] : [own, id]);
  });

  it('filters the timeline, an album and the panel, alone and with other filters', async () => {
    const { ctx, owner, photo, enter } = await setup();
    const [star, starFavorite, plain] = [await photo(), await photo(), await photo()];
    const { album } = await ctx.newAlbum({ ownerId: owner.id }, [star, plain]);
    await ctx.get(AiStarRepository).addAll([star, starFavorite]);
    const auth = await enter(owner.id, Permission.AssetRead);
    await ctx.get(AssetFavoriteRepository).addAll(owner.id, [starFavorite]);
    const timeline = ctx.getService(TimelineService);
    const bucket = async (as: AuthDto, dto: object) => {
      const text = await timeline.getTimeBucket(as, {
        timeBucket: '2024-03-01',
        bucketSize: TimeBucketSize.Month,
        ...dto,
      });
      const { id, isAiStarred } = JSON.parse(text as unknown as string);
      return Object.fromEntries(id.map((value: string, index: number) => [value, isAiStarred[index]]));
    };
    const main = { visibility: AssetVisibility.Timeline };

    await expect(bucket(auth, main)).resolves.toEqual({ [star]: true, [starFavorite]: true, [plain]: false });
    await expect(bucket(auth, { ...main, isAiStarred: true })).resolves.toEqual({ [star]: true, [starFavorite]: true });
    await expect(bucket(auth, { ...main, isAiStarred: false })).resolves.toEqual({ [plain]: false });
    await expect(bucket(auth, { ...main, isAiStarred: true, isFavorite: true })).resolves.toEqual({
      [starFavorite]: true,
    });
    await expect(bucket(auth, { albumId: album.id, isAiStarred: true })).resolves.toEqual({ [star]: true });

    const search = ctx.getService(SearchService);
    const { assets } = await search.searchMetadata(auth, { isAiStarred: true, albumIds: [album.id], size: 10 });
    expect(assets.items.map(({ id }) => id)).toEqual([star]);
    await expect(search.getFilterSuggestions(auth, {})).resolves.toMatchObject({ hasAiStars: true });
    await expect(search.getFilterSuggestions(auth, { isFavorite: true, isAiStarred: false })).resolves.toMatchObject({
      hasAiStars: true,
    });

    // what the search of the phone apps asks: the filter is offered while a star is in the scope, whatever it is set to
    const options = ctx.getService(GallerySearchService);
    const ask = (isAiStarred?: boolean, albumIds?: string[]) =>
      options.getSearchOptions(auth, { isAiStarred, albumIds, dimensions: ['availability', 'total'] });
    await expect(ask()).resolves.toMatchObject({ total: 3, availability: { hasAiStars: true } });
    await expect(ask(true)).resolves.toMatchObject({ total: 2, availability: { hasAiStars: true } });
    await expect(ask(false)).resolves.toMatchObject({ total: 1, availability: { hasAiStars: true } });
    await expect(ask(true, [album.id])).resolves.toMatchObject({ total: 1, availability: { hasAiStars: true } });

    // a visitor of a shared link neither sees the stars nor can ask for them
    const { sharedLink } = await ctx.newSharedLink({
      userId: owner.id,
      type: SharedLinkType.Album,
      albumId: album.id,
    });
    const visitor = { ...factory.auth({ user: { id: owner.id } }), sharedLink } as unknown as AuthDto;
    await expect(bucket(visitor, { albumId: album.id })).resolves.toEqual({ [star]: false, [plain]: false });
    await expect(bucket(visitor, { albumId: album.id, isAiStarred: true })).rejects.toThrow('AI star');
  });

  it('narrows together with the unidentified people filter, on Photos, in a space and in the panel', async () => {
    const { ctx, owner, photo, enter } = await setup();
    const [both, star, face, plain] = [await photo(), await photo(), await photo(), await photo()];
    const { space } = await ctx.newSharedSpace({ createdById: owner.id });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
    for (const assetId of [both, star, face, plain]) {
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId });
    }
    for (const assetId of [both, face]) {
      await ctx.newAssetFace({ assetId });
    }
    await ctx.get(AiStarRepository).addAll([both, star]);
    const auth = await enter(owner.id, Permission.AssetRead);
    const timeline = ctx.getService(TimelineService);
    const search = ctx.getService(SearchService);
    const starred = { isAiStarred: true };
    const unidentified = { hasUnidentifiedPeople: true };

    for (const scope of [{ visibility: AssetVisibility.Timeline }, { spaceId: space.id }]) {
      const ask = async (dto: object) => {
        const options = { timeBucket: '2024-03-01', bucketSize: TimeBucketSize.Month, ...scope, ...dto };
        const { id } = JSON.parse((await timeline.getTimeBucket(auth, options)) as unknown as string);
        return id.toSorted();
      };
      await expect(ask({})).resolves.toEqual([both, star, face, plain].toSorted());
      await expect(ask(starred)).resolves.toEqual([both, star].toSorted());
      await expect(ask(unidentified)).resolves.toEqual([both, face].toSorted());
      await expect(ask({ ...starred, ...unidentified })).resolves.toEqual([both]);
    }

    const found = async (dto: object) => {
      const { assets } = await search.searchMetadata(auth, { ...dto, size: 10 });
      return assets.items.map(({ id }) => id).toSorted();
    };
    await expect(found({ ...starred, ...unidentified })).resolves.toEqual([both]);

    // each choice is offered for what the other one leaves
    const offered = (dto: object) => search.getFilterSuggestions(auth, dto);
    await expect(offered(starred)).resolves.toMatchObject({ hasAiStars: true, hasUnidentifiedPeople: true });
    await expect(offered(unidentified)).resolves.toMatchObject({ hasAiStars: true, hasUnidentifiedPeople: true });
    await ctx.get(AiStarRepository).removeAll([both]);
    await expect(offered(starred)).resolves.toMatchObject({ hasAiStars: true, hasUnidentifiedPeople: false });
    await expect(offered(unidentified)).resolves.toMatchObject({ hasAiStars: false, hasUnidentifiedPeople: true });
  });

  // A model often picks another photo of a burst than its top one: the filter lists it by itself, as it does a favorite.
  it('finds a star below the top photo of a stack, on Photos and in a space, and tells the stack of it', async () => {
    const { ctx, owner, photo, enter } = await setup();
    const [top, star, rest] = [await photo(), await photo(), await photo()];
    const { stack } = await ctx.newStack({ ownerId: owner.id }, [top, star, rest]);
    const { space } = await ctx.newSharedSpace({ createdById: owner.id });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
    for (const assetId of [top, star, rest]) {
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId });
    }
    await ctx.get(AiStarRepository).addAll([star]);
    const auth = await enter(owner.id, Permission.AssetRead);
    const timeline = ctx.getService(TimelineService);

    for (const scope of [{ visibility: AssetVisibility.Timeline }, { spaceId: space.id }]) {
      const ask = async (dto: object) => {
        const options = { bucketSize: TimeBucketSize.Month, withStacked: true, ...scope, ...dto };
        const buckets = await timeline.getTimeBuckets(auth, options);
        const text = await timeline.getTimeBucket(auth, { timeBucket: '2024-03-01', ...options });
        return { counts: buckets.map(({ count }) => count), ids: JSON.parse(text as unknown as string).id };
      };
      await expect(ask({})).resolves.toEqual({ counts: [1], ids: [top] });
      await expect(ask({ isAiStarred: true })).resolves.toEqual({ counts: [1], ids: [star] });
      await expect(ask({ isAiStarred: false })).resolves.toEqual({ counts: [1], ids: [top] });
    }

    const { assets } = await ctx.getService(StackService).get(auth, stack.id);
    expect(Object.fromEntries(assets.map(({ id, isAiStarred }) => [id, isAiStarred]))).toEqual({
      [top]: false,
      [star]: true,
      [rest]: false,
    });
  });
});
