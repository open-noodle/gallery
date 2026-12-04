import { Kysely } from 'kysely';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { SearchSuggestionType } from 'src/dtos/search.dto.js';
import { AlbumUserRole, AssetOrder, AssetVisibility, SearchOrderField, SharedSpaceRole } from 'src/enum.js';
import { FilterSuggestionsResponseDto } from 'src/gallery/dtos/search.dto.js';
import { FaceSearchRepository } from 'src/gallery/repositories/face-search.repository.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { DB } from 'src/schema/index.js';
import { SearchService } from 'src/services/search.service.js';
import { SmartCursor } from 'src/utils/search-cursor.js';
import { upsertTags } from 'src/utils/tag.js';
import { newMediumService } from 'test/medium.factory.js';
import { createTwoOwnerSpace } from 'test/medium/fixtures/two-owner-space.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

const unitVector = (index: number) => JSON.stringify(Array.from({ length: 512 }, (_, i) => (i === index ? 1 : 0)));

// unit vectors at increasing angles from unitVector(0), so every asset has a distinct distance to it
const angledVector = (step: number) =>
  JSON.stringify(
    Array.from({ length: 512 }, (_, i) => (i === 0 ? Math.cos(step * 0.3) : i === 1 ? Math.sin(step * 0.3) : 0)),
  );

// eslint-disable-next-line unicorn/no-unnecessary-parameters
const setup = (db?: Kysely<DB>) => {
  return newMediumService(SearchService, {
    database: db || defaultDatabase,
    real: [
      AccessRepository,
      AssetRepository,
      DatabaseRepository,
      // Slice 1: the albumIds+personIds edge-case test exercises searchMetadata's person path, which calls
      // faceIdentityRepository.resolveScopedPersonTokens — wire it real so the resolver runs (returns no
      // scoped tokens for a plain personId) instead of throwing on an undefined repo.
      FaceIdentityRepository,
      FilterSuggestionRepository,
      SearchRepository,
      FaceSearchRepository,
      SmartFacetRepository,
      SharedSpaceRepository,
      PartnerRepository,
      PersonRepository,
      TagRepository,
    ],
    mock: [LoggingRepository],
  });
};

const collectIds = async <C>(page: (cursor?: C) => Promise<{ ids: string[]; next?: C }>) => {
  const ids: string[] = [];
  let cursor: C | undefined;
  do {
    const { ids: pageIds, next } = await page(cursor);
    ids.push(...pageIds);
    cursor = next;
  } while (cursor);
  return ids;
};

const collectPages = (
  search: (cursor?: string) => Promise<{ assets: { items: { id: string }[]; nextCursor: string | null } }>,
) =>
  collectIds(async (cursor?: string) => {
    const { assets } = await search(cursor);
    return { ids: assets.items.map(({ id }) => id), next: assets.nextCursor ?? undefined };
  });

const collectSmartPages = (
  search: (cursor?: SmartCursor) => Promise<{ items: (SmartCursor & { id: string })[]; hasNextPage: boolean }>,
) =>
  collectIds(async (cursor?: SmartCursor) => {
    const { items, hasNextPage } = await search(cursor);
    return { ids: items.map(({ id }) => id), next: hasNextPage ? items.at(-1) : undefined };
  });

const seedSmartSearch = async ({ ctx }: ReturnType<typeof setup>, steps: number[]) => {
  const { user } = await ctx.newUser();
  const searchRepository = ctx.get(SearchRepository);
  const assetIds: string[] = [];
  for (const step of steps) {
    const { asset } = await ctx.newAsset({ ownerId: user.id });
    await searchRepository.upsert(asset.id, angledVector(step));
    assetIds.push(asset.id);
  }

  const options = { filter: {}, embedding: unitVector(0) };
  const scope = { userIds: [user.id], lockedOwnerId: user.id };
  return { searchRepository, assetIds, options, scope };
};

type SearchCtx = ReturnType<typeof setup>['ctx'];

// Seed one asset, owned by `ownerId`, carrying a distinct value for every facet type so
// presence/absence of `${marker}-...` strings in a suggestions response is unambiguous.
const seedFacetAsset = async (ctx: SearchCtx, ownerId: string, marker: string) => {
  const { asset } = await ctx.newAsset({ ownerId, visibility: AssetVisibility.Timeline });
  await ctx.newExif({
    assetId: asset.id,
    country: `${marker}-Country`,
    city: `${marker}-City`,
    make: `${marker}-Make`,
    model: `${marker}-Model`,
    rating: 5,
  });
  const [tag] = await upsertTags(ctx.get(TagRepository), { userId: ownerId, tags: [`${marker}-Tag`] });
  await ctx.newTagAsset({ tagIds: [tag.id], assetIds: [asset.id] });
  const { person } = await ctx.newPerson({ ownerId, name: `${marker}-Person` });
  await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });
  return asset;
};

const expectFacetsPresent = (result: FilterSuggestionsResponseDto, marker: string) => {
  expect(result.countries).toContain(`${marker}-Country`);
  expect(result.cameraMakes).toContain(`${marker}-Make`);
  expect(result.tags.map((tag) => tag.value)).toContain(`${marker}-Tag`);
  expect(result.people.map((person) => person.name)).toContain(`${marker}-Person`);
};

const expectFacetsAbsent = (result: FilterSuggestionsResponseDto, marker: string) => {
  expect(result.countries).not.toContain(`${marker}-Country`);
  expect(result.cameraMakes).not.toContain(`${marker}-Make`);
  expect(result.tags.map((tag) => tag.value)).not.toContain(`${marker}-Tag`);
  expect(result.people.map((person) => person.name)).not.toContain(`${marker}-Person`);
  // Catch-all: no facet category (city/model/etc.) may surface the marker either.
  expect(JSON.stringify(result)).not.toContain(`${marker}-`);
};

// Like expectFacetsPresent but omits the people check — used for space-scoped suggestions
// where people come from shared_space_person / face_identity_face (not plain person rows)
// and seeding those requires additional setup outside the scope of the visibility leak tests.
const expectNonPersonFacetsPresent = (result: FilterSuggestionsResponseDto, marker: string) => {
  expect(result.countries).toContain(`${marker}-Country`);
  expect(result.cameraMakes).toContain(`${marker}-Make`);
  expect(result.tags.map((tag) => tag.value)).toContain(`${marker}-Tag`);
};

// Mirror: assert absence of non-person facets for space-scoped tests.
const expectNonPersonFacetsAbsent = (result: FilterSuggestionsResponseDto, marker: string) => {
  expect(result.countries).not.toContain(`${marker}-Country`);
  expect(result.cameraMakes).not.toContain(`${marker}-Make`);
  expect(result.tags.map((tag) => tag.value)).not.toContain(`${marker}-Tag`);
  expect(JSON.stringify(result)).not.toContain(`${marker}-Country`);
  expect(JSON.stringify(result)).not.toContain(`${marker}-Make`);
  expect(JSON.stringify(result)).not.toContain(`${marker}-Tag`);
};

// M3: elevation only unlocks the CALLER'S OWN locked/archived folder. Other shared-space
// members' assets must always be Timeline-only in space-scoped search — the v3
// `undefined`-for-elevated visibility default must not leak their Archived/Hidden/Locked assets.
const setupSpace = async (ctx: SearchCtx) => {
  const { user: owner } = await ctx.newUser();
  const { user: member } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: 'viewer' });
  return { owner, member, space };
};

const shareAsset = async (ctx: SearchCtx, spaceId: string, ownerId: string, visibility: AssetVisibility) => {
  const { asset } = await ctx.newAsset({ ownerId, visibility });
  await ctx.newSharedSpaceAsset({ spaceId, assetId: asset.id, addedById: ownerId });
  return asset;
};

const elevated = (userId: string) => factory.auth({ user: { id: userId }, session: { hasElevatedPermission: true } });

// #869 follow-up: seed one person carrying a visible face on an asset of each given visibility.
const seedPersonWithFaceOn = async (
  ctx: SearchCtx,
  ownerId: string,
  name: string,
  ...visibilities: AssetVisibility[]
) => {
  const { person } = await ctx.newPerson({ ownerId, name });
  for (const visibility of visibilities) {
    const { asset } = await ctx.newAsset({ ownerId, visibility });
    await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });
  }
  return person;
};

// Slice 5: seed a directly-shared space asset with distinct facet values for each type.
// `visibility` controls whether this asset is Hidden/Locked/etc. Returns the asset.
const seedSpaceAssetWithFacets = async (
  ctx: SearchCtx,
  spaceId: string,
  ownerId: string,
  marker: string,
  visibility: AssetVisibility,
) => {
  const { asset } = await ctx.newAsset({ ownerId, visibility });
  await ctx.newSharedSpaceAsset({ spaceId, assetId: asset.id, addedById: ownerId });
  await ctx.newExif({
    assetId: asset.id,
    country: `${marker}-Country`,
    city: `${marker}-City`,
    make: `${marker}-Make`,
    model: `${marker}-Model`,
  });
  const [tag] = await upsertTags(ctx.get(TagRepository), { userId: ownerId, tags: [`${marker}-Tag`] });
  await ctx.newTagAsset({ tagIds: [tag.id], assetIds: [asset.id] });
  const { person } = await ctx.newPerson({ ownerId, name: `${marker}-Person` });
  await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });
  return asset;
};

/** Asset ids returned by searchMetadata for the given filter. */
const searchIds = async (
  sut: ReturnType<typeof setup>['sut'],
  auth: AuthDto,
  // immich-30179 gave `size` a zod .default, which surfaces as REQUIRED on the DTO's output type.
  // Default it here so these cases stay about the filter under test rather than pagination.
  dto: Omit<Parameters<SearchService['searchMetadata']>[1], 'size'> & { size?: number },
) => {
  const response = await sut.searchMetadata(auth, { size: 250, ...dto });
  return response.assets.items.map((asset) => asset.id);
};

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

// Owner's album carrying one asset per visibility, linked into a space with a Viewer member.
const seedAlbumWithVisibilities = async (ctx: SearchCtx) => {
  const { user: owner } = await ctx.newUser();
  const { user: member } = await ctx.newUser();
  const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'VisAlbum' });

  const { asset: timelineAsset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
  const { asset: archiveAsset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Archive });
  const { asset: hiddenAsset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Hidden });
  const { asset: lockedAsset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Locked });
  for (const asset of [timelineAsset, archiveAsset, hiddenAsset, lockedAsset]) {
    await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
  }

  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: 'viewer' });
  await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });

  return { owner, member, album, space, timelineAsset, archiveAsset, hiddenAsset, lockedAsset };
};

// Owner's album carrying a trashed asset (still linked via album_asset) alongside a live
// sibling, linked into a space with a Viewer member. H1: the album-granted search scope had
// no `deletedAt` gate, so a Viewer could read the owner's TRASHED asset metadata (ids, EXIF,
// people, thumbhash) via `withDeleted` / `trashedBefore` / `trashedAfter`.
const seedAlbumWithTrashedAsset = async (ctx: SearchCtx) => {
  const { user: owner } = await ctx.newUser();
  const { user: member } = await ctx.newUser();
  const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'TrashAlbum' });

  const { asset: trashedAsset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
  const { asset: liveAsset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
  await ctx.newAlbumAsset({ albumId: album.id, assetId: trashedAsset.id });
  await ctx.newAlbumAsset({ albumId: album.id, assetId: liveAsset.id });
  await ctx.softDeleteAsset(trashedAsset.id);

  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: 'viewer' });
  await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });

  return { owner, member, album, space, trashedAsset, liveAsset };
};

const itemIds = (response: Awaited<ReturnType<SearchService['searchMetadata']>>) =>
  response.assets.items.map((item) => item.id);

describe(SearchService.name, () => {
  it('should work', () => {
    const { sut } = setup();
    expect(sut).toBeDefined();
  });

  it('should return assets', async () => {
    const { sut, ctx } = setup();
    const { user } = await ctx.newUser();

    const assets = [];
    const sizes = [12_334, 599, 123_456];

    for (let i = 0; i < sizes.length; i++) {
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newExif({ assetId: asset.id, fileSizeInByte: sizes[i] });
      assets.push(asset);
    }

    const auth = factory.auth({ user: { id: user.id } });

    await expect(sut.searchLargeAssets(auth, { size: 250 })).resolves.toEqual([
      expect.objectContaining({ id: assets[2].id }),
      expect.objectContaining({ id: assets[0].id }),
      expect.objectContaining({ id: assets[1].id }),
    ]);
  });

  it('should match a path in another script regardless of case', async () => {
    const { sut, ctx } = setup();
    const { user } = await ctx.newUser();
    const { asset } = await ctx.newAsset({ ownerId: user.id, originalPath: '/photos/Москва/IMG.jpg' });
    const auth = factory.auth({ user: { id: user.id } });

    const response = await sut.searchMetadata(auth, { size: 250, originalPath: 'москва' });

    expect(response.assets.items).toEqual([expect.objectContaining({ id: asset.id })]);
  });

  it('should not return hidden assets', async () => {
    const { sut, ctx } = setup();
    const { user } = await ctx.newUser();

    const { asset: visibleAsset } = await ctx.newAsset({ ownerId: user.id });
    await ctx.newExif({ assetId: visibleAsset.id, fileSizeInByte: 1000 });
    const { asset: hiddenAsset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Hidden });
    await ctx.newExif({ assetId: hiddenAsset.id, fileSizeInByte: 2000 });

    const auth = factory.auth({ user: { id: user.id } });

    await expect(sut.searchLargeAssets(auth, { size: 250 })).resolves.toEqual([
      expect.objectContaining({ id: visibleAsset.id }),
    ]);
  });

  describe('searchStatistics', () => {
    it('should return statistics when filtering by personIds', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      const { person } = await ctx.newPerson({ ownerId: user.id });
      await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });

      const auth = factory.auth({ user: { id: user.id } });

      const result = await sut.searchStatistics(auth, { personIds: [person.personGroupId] });

      expect(result).toEqual({ total: 1 });
    });

    it('should return zero when no assets match the personIds filter', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({ ownerId: user.id });

      const auth = factory.auth({ user: { id: user.id } });

      const result = await sut.searchStatistics(auth, { personIds: [person.personGroupId] });

      expect(result).toEqual({ total: 0 });
    });

    it('should not return locked assets of partner in elevated session', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { user: partner } = await ctx.newUser();

      await ctx.newPartner({ sharedById: partner.id, sharedWithId: user.id });

      await ctx.newAsset({ ownerId: partner.id, visibility: AssetVisibility.Locked });

      const auth = factory.auth({ user: { id: user.id }, session: { hasElevatedPermission: true } });

      const result = await sut.searchStatistics(auth, { visibility: AssetVisibility.Locked });

      expect(result).toEqual({ total: 0 });
    });

    it('should not return locked assets of partner in elevated session without a visibility filter', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { user: partner } = await ctx.newUser();

      await ctx.newPartner({ sharedById: partner.id, sharedWithId: user.id });

      await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Locked });
      await ctx.newAsset({ ownerId: partner.id, visibility: AssetVisibility.Locked });
      await ctx.newAsset({ ownerId: partner.id });

      const auth = factory.auth({ user: { id: user.id }, session: { hasElevatedPermission: true } });

      await expect(sut.searchStatistics(auth, {})).resolves.toEqual({ total: 2 });

      const response = await sut.searchMetadata(auth, { size: 250, withStacked: false });
      expect(response.assets.items.map(({ ownerId, visibility }) => ({ ownerId, visibility }))).toEqual(
        expect.arrayContaining([
          { ownerId: user.id, visibility: AssetVisibility.Locked },
          { ownerId: partner.id, visibility: AssetVisibility.Timeline },
        ]),
      );
      expect(response.assets.items).toHaveLength(2);
    });
  });

  // #869 follow-up: the legacy (withSharedSpaces=false) person lookup read `person` rows straight off
  // `ownerId` with no asset-visibility gate, so a named person whose faces only ever appear inside the
  // Locked Folder was returned — and named — to a session that had never entered a PIN. The
  // withSharedSpaces path already gates on asset visibility; these pin the same rule on the legacy path.
  describe('searchPerson locked-folder visibility', () => {
    it('omits a person whose faces exist only in locked assets from a non-elevated session', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      await seedPersonWithFaceOn(ctx, user.id, 'Vaulted Vera', AssetVisibility.Locked);

      const result = await sut.searchPerson(factory.auth({ user: { id: user.id } }), { name: 'Vera' });

      expect(result.map((person) => person.name)).toEqual([]);
    });

    it('returns a locked-only person once the session is elevated', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      await seedPersonWithFaceOn(ctx, user.id, 'Vaulted Vera', AssetVisibility.Locked);

      const result = await sut.searchPerson(elevated(user.id), { name: 'Vera' });

      expect(result.map((person) => person.name)).toEqual(['Vaulted Vera']);
    });

    it('keeps a person who also has a face on a timeline asset', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      await seedPersonWithFaceOn(ctx, user.id, 'Mixed Mira', AssetVisibility.Locked, AssetVisibility.Timeline);

      const result = await sut.searchPerson(factory.auth({ user: { id: user.id } }), { name: 'Mira' });

      expect(result.map((person) => person.name)).toEqual(['Mixed Mira']);
    });

    it('keeps a person who has no faces at all', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      await ctx.newPerson({ ownerId: user.id, name: 'Faceless Fay' });

      const result = await sut.searchPerson(factory.auth({ user: { id: user.id } }), { name: 'Fay' });

      expect(result.map((person) => person.name)).toEqual(['Faceless Fay']);
    });

    it('keeps a person backed only by an archived asset', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      await seedPersonWithFaceOn(ctx, user.id, 'Archived Ada', AssetVisibility.Archive);

      const result = await sut.searchPerson(factory.auth({ user: { id: user.id } }), { name: 'Ada' });

      expect(result.map((person) => person.name)).toEqual(['Archived Ada']);
    });

    // A face row that is soft-deleted or marked not-visible is not something the person is "backed by",
    // so it must not rescue an otherwise locked-only person from the gate.
    it('does not let a soft-deleted timeline face rescue a locked-only person', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Deleted Dana' });
      const { asset: lockedAsset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Locked });
      const { asset: timelineAsset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newAssetFace({ assetId: lockedAsset.id, personGroupId: person.personGroupId });
      await ctx.newAssetFace({ assetId: timelineAsset.id, personGroupId: person.personGroupId, deletedAt: new Date() });

      const result = await sut.searchPerson(factory.auth({ user: { id: user.id } }), { name: 'Dana' });

      expect(result.map((person) => person.name)).toEqual([]);
    });

    it('does not let a hidden timeline face rescue a locked-only person', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Invisible Iris' });
      const { asset: lockedAsset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Locked });
      const { asset: timelineAsset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newAssetFace({ assetId: lockedAsset.id, personGroupId: person.personGroupId });
      await ctx.newAssetFace({ assetId: timelineAsset.id, personGroupId: person.personGroupId, isVisible: false });

      const result = await sut.searchPerson(factory.auth({ user: { id: user.id } }), { name: 'Iris' });

      expect(result.map((person) => person.name)).toEqual([]);
    });

    // The locked gate and the isHidden gate are separate `$if` clauses; asking for hidden people must not
    // hand back the locked-only ones.
    it('still omits a locked-only person when hidden people are requested', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Hidden Hana', isHidden: true });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Locked });
      await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });

      const result = await sut.searchPerson(factory.auth({ user: { id: user.id } }), {
        name: 'Hana',
        withHidden: true,
      });

      expect(result.map((person) => person.name)).toEqual([]);
    });
  });

  // #763 slice 1b Task 2 — mapAsset now reads `isFavoriteForUser` exclusively; searchMetadata must
  // project the per-user overlay for the CALLER, not the asset owner.
  describe('isFavoriteForUser projection (#763)', () => {
    it('E1 — a space member sees their own favorite in searchMetadata, independent of the owner', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: 'viewer' });

      await ctx.database.insertInto('asset_favorite').values({ userId: member.id, assetId: asset.id }).execute();

      const memberAuth = factory.auth({ user: { id: member.id } });
      const memberResult = await sut.searchMetadata(memberAuth, { size: 250, spaceId: space.id });
      expect(memberResult.assets.items).toEqual([expect.objectContaining({ id: asset.id, isFavorite: true })]);

      const ownerAuth = factory.auth({ user: { id: owner.id } });
      const ownerResult = await sut.searchMetadata(ownerAuth, { size: 250, spaceId: space.id });
      expect(ownerResult.assets.items).toEqual([expect.objectContaining({ id: asset.id, isFavorite: false })]);
    });
  });

  describe('library-linked space assets', () => {
    it('should include library-linked assets in searchMetadata when filtering by spaceId', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();

      // Create a library and an asset belonging to that library
      const { library } = await ctx.newLibrary({ ownerId: owner.id });
      const { asset: libraryAsset } = await ctx.newAsset({ ownerId: owner.id, libraryId: library.id });

      // Create a space, add member, link the library
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: 'viewer' });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: owner.id });

      const auth = factory.auth({ user: { id: member.id } });

      const result = await sut.searchMetadata(auth, { size: 250, spaceId: space.id });

      expect(result.assets.items).toEqual([expect.objectContaining({ id: libraryAsset.id })]);
    });

    it('should include library-linked assets in searchLargeAssets when filtering by spaceId', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();

      const { library } = await ctx.newLibrary({ ownerId: owner.id });
      const { asset: libraryAsset } = await ctx.newAsset({ ownerId: owner.id, libraryId: library.id });
      await ctx.newExif({ assetId: libraryAsset.id, fileSizeInByte: 999_999 });

      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: 'viewer' });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: owner.id });

      const auth = factory.auth({ user: { id: member.id } });

      const result = await sut.searchLargeAssets(auth, { size: 250, spaceId: space.id });

      expect(result).toEqual([expect.objectContaining({ id: libraryAsset.id })]);
    });

    it('should include library-linked assets in getSearchSuggestions for countries', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();

      const { library } = await ctx.newLibrary({ ownerId: owner.id });
      const { asset: libraryAsset } = await ctx.newAsset({ ownerId: owner.id, libraryId: library.id });
      await ctx.newExif({ assetId: libraryAsset.id, country: 'Germany' });

      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: 'viewer' });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: owner.id });

      const auth = factory.auth({ user: { id: member.id } });

      const result = await sut.getSearchSuggestions(auth, {
        type: SearchSuggestionType.COUNTRY,
        spaceId: space.id,
        includeNull: false,
      });

      expect(result).toContain('Germany');
    });

    it('should include library-linked assets in getSearchSuggestions for cities', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();

      const { library } = await ctx.newLibrary({ ownerId: owner.id });
      const { asset: libraryAsset } = await ctx.newAsset({ ownerId: owner.id, libraryId: library.id });
      await ctx.newExif({ assetId: libraryAsset.id, city: 'Berlin', country: 'Germany' });

      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: 'viewer' });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: owner.id });

      const auth = factory.auth({ user: { id: member.id } });

      const result = await sut.getSearchSuggestions(auth, {
        type: SearchSuggestionType.CITY,
        spaceId: space.id,
        includeNull: false,
      });

      expect(result).toContain('Berlin');
    });

    it('should include library-linked assets in getSearchSuggestions for camera makes', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();

      const { library } = await ctx.newLibrary({ ownerId: owner.id });
      const { asset: libraryAsset } = await ctx.newAsset({ ownerId: owner.id, libraryId: library.id });
      await ctx.newExif({ assetId: libraryAsset.id, make: 'Sony' });

      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: 'viewer' });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: owner.id });

      const auth = factory.auth({ user: { id: member.id } });

      const result = await sut.getSearchSuggestions(auth, {
        type: SearchSuggestionType.CAMERA_MAKE,
        spaceId: space.id,
        includeNull: false,
      });

      expect(result).toContain('Sony');
    });
  });

  describe('album-linked space assets', () => {
    it('should include album-linked assets in getSearchSuggestions for countries', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();

      // Create an album and an asset belonging to that album
      const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'SearchAlbumCountry' });
      const { asset: albumAsset } = await ctx.newAsset({ ownerId: owner.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: albumAsset.id });
      await ctx.newExif({ assetId: albumAsset.id, country: 'France' });

      // Create a space, add member, link the album
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: 'viewer' });
      await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });

      const auth = factory.auth({ user: { id: member.id } });

      const result = await sut.getSearchSuggestions(auth, {
        type: SearchSuggestionType.COUNTRY,
        spaceId: space.id,
        includeNull: false,
      });

      expect(result).toContain('France');
    });

    it('should include album-linked assets in getSearchSuggestions for cities', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();

      const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'SearchAlbumCity' });
      const { asset: albumAsset } = await ctx.newAsset({ ownerId: owner.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: albumAsset.id });
      await ctx.newExif({ assetId: albumAsset.id, city: 'Paris', country: 'France' });

      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: 'viewer' });
      await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });

      const auth = factory.auth({ user: { id: member.id } });

      const result = await sut.getSearchSuggestions(auth, {
        type: SearchSuggestionType.CITY,
        spaceId: space.id,
        includeNull: false,
      });

      expect(result).toContain('Paris');
    });

    it('should include album-linked assets in getSearchSuggestions for camera makes', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();

      const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'SearchAlbumMake' });
      const { asset: albumAsset } = await ctx.newAsset({ ownerId: owner.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: albumAsset.id });
      await ctx.newExif({ assetId: albumAsset.id, make: 'Nikon' });

      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: 'viewer' });
      await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });

      const auth = factory.auth({ user: { id: member.id } });

      const result = await sut.getSearchSuggestions(auth, {
        type: SearchSuggestionType.CAMERA_MAKE,
        spaceId: space.id,
        includeNull: false,
      });

      expect(result).toContain('Nikon');
    });
  });

  describe('withStacked option', () => {
    it('should exclude stacked assets when withStacked is false', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();

      const { asset: primaryAsset } = await ctx.newAsset({ ownerId: user.id });
      const { asset: stackedAsset } = await ctx.newAsset({ ownerId: user.id });
      const { asset: unstackedAsset } = await ctx.newAsset({ ownerId: user.id });

      await ctx.newStack({ ownerId: user.id }, [primaryAsset.id, stackedAsset.id]);

      const auth = factory.auth({ user: { id: user.id } });

      const response = await sut.searchMetadata(auth, { size: 250, withStacked: false });

      expect(response.assets.items.length).toBe(1);
      expect(response.assets.items[0].id).toBe(unstackedAsset.id);
    });

    describe('visibility', () => {
      it('should filter out locked assets in a default session', async () => {
        const { sut, ctx } = setup();
        const { user } = await ctx.newUser();

        await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Locked });

        const auth = factory.auth({ user: { id: user.id } });

        const response = await sut.searchMetadata(auth, { size: 250, withStacked: false });

        expect(response.assets.items.length).toBe(0);
      });

      it('should return locked assets in an elevated session', async () => {
        const { sut, ctx } = setup();
        const { user } = await ctx.newUser();

        await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Locked });

        const auth = factory.auth({ user: { id: user.id }, session: { hasElevatedPermission: true } });

        const response = await sut.searchMetadata(auth, { size: 250, withStacked: false });

        expect(response.assets.items.length).toBe(1);
      });
    });
  });

  describe('albumIds option', () => {
    it('should return assets from shared album', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { user: otherUser } = await ctx.newUser();

      const { asset } = await ctx.newAsset({ ownerId: otherUser.id });
      const { album } = await ctx.newAlbum({ ownerId: otherUser.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await ctx.newAlbumUser({ albumId: album.id, userId: user.id, role: AlbumUserRole.Editor });

      const auth = factory.auth({ user: { id: user.id } });

      const response = await sut.searchMetadata(auth, { size: 250, albumIds: [album.id] });

      expect(response.assets.items.length).toBe(1);
    });

    it('should not return assets for album, a user is not in, when partner sharing is enabled', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { user: otherUser } = await ctx.newUser();

      await ctx.newPartner({ sharedById: otherUser.id, sharedWithId: user.id });

      const { asset } = await ctx.newAsset({ ownerId: otherUser.id });
      const { album } = await ctx.newAlbum({ ownerId: otherUser.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });

      const auth = factory.auth({ user: { id: user.id } });

      await expect(sut.searchMetadata(auth, { size: 250, albumIds: [album.id] })).rejects.toThrow(
        'Not found or no album.read access',
      );
    });
  });

  describe('albumIds option — visibility gate (Slice 1 / security-1)', () => {
    it('hides a Hidden album asset from a Viewer member (default visibility); Timeline+Archive present, Locked absent', async () => {
      const { sut, ctx } = setup();
      const s = await seedAlbumWithVisibilities(ctx);
      const auth = factory.auth({ user: { id: s.member.id } });

      const response = await sut.searchMetadata(auth, { size: 250, albumIds: [s.album.id] });
      const ids = itemIds(response);

      expect(ids).toContain(s.timelineAsset.id);
      expect(ids).toContain(s.archiveAsset.id); // Archive is shareable — not stripped
      expect(ids).not.toContain(s.hiddenAsset.id); // security-1: Hidden gated on the album path
      expect(ids).not.toContain(s.lockedAsset.id); // Locked never present
    });

    it('hides a Hidden album asset even when the member explicitly requests visibility=hidden', async () => {
      const { sut, ctx } = setup();
      const s = await seedAlbumWithVisibilities(ctx);
      const auth = factory.auth({ user: { id: s.member.id } });

      const response = await sut.searchMetadata(auth, {
        size: 250,
        albumIds: [s.album.id],
        visibility: AssetVisibility.Hidden,
      });

      expect(itemIds(response)).not.toContain(s.hiddenAsset.id);
    });

    it("hides the OWNER's own Hidden album asset via the album path (flat gate, matches the grid)", async () => {
      const { sut, ctx } = setup();
      const s = await seedAlbumWithVisibilities(ctx);
      const ownerAuth = factory.auth({ user: { id: s.owner.id } });

      const response = await sut.searchMetadata(ownerAuth, {
        size: 250,
        albumIds: [s.album.id],
        visibility: AssetVisibility.Hidden,
      });

      expect(itemIds(response)).not.toContain(s.hiddenAsset.id);
    });

    it('OWNER still finds their Hidden asset via the non-album userIds search path (untouched)', async () => {
      const { sut, ctx } = setup();
      const s = await seedAlbumWithVisibilities(ctx);
      const ownerAuth = factory.auth({ user: { id: s.owner.id } });

      // No albumIds -> userIds = [owner], scoped to ownerId + explicit Hidden. This path keeps its
      // own `own OR gate` and is untouched by the fix.
      const response = await sut.searchMetadata(ownerAuth, { size: 250, visibility: AssetVisibility.Hidden });

      expect(itemIds(response)).toContain(s.hiddenAsset.id);
    });

    it('gates a Hidden asset reachable via an album linked into TWO spaces (member of one)', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'TwoSpaceAlbum' });

      const { asset: timelineAsset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
      const { asset: hiddenAsset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Hidden });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: timelineAsset.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: hiddenAsset.id });

      const { space: spaceA } = await ctx.newSharedSpace({ createdById: owner.id });
      const { space: spaceB } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: spaceA.id, userId: owner.id, role: 'owner' });
      await ctx.newSharedSpaceMember({ spaceId: spaceB.id, userId: owner.id, role: 'owner' });
      // member belongs ONLY to spaceA
      await ctx.newSharedSpaceMember({ spaceId: spaceA.id, userId: member.id, role: 'viewer' });
      await ctx.newSharedSpaceAlbum({ spaceId: spaceA.id, albumId: album.id });
      await ctx.newSharedSpaceAlbum({ spaceId: spaceB.id, albumId: album.id });

      const auth = factory.auth({ user: { id: member.id } });
      const response = await sut.searchMetadata(auth, { size: 250, albumIds: [album.id] });
      const ids = itemIds(response);

      expect(ids).toContain(timelineAsset.id);
      expect(ids).not.toContain(hiddenAsset.id);
    });

    it('a member of NEITHER space has no album.read access (403-empty)', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: stranger } = await ctx.newUser();
      const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'NoAccessAlbum' });
      const { asset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });

      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
      await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });

      const strangerAuth = factory.auth({ user: { id: stranger.id } });

      await expect(sut.searchMetadata(strangerAuth, { size: 250, albumIds: [album.id] })).rejects.toThrow(
        'Not found or no album.read access',
      );
    });

    it('gate still applies when albumIds is combined with a personIds filter', async () => {
      const { sut, ctx } = setup();
      const s = await seedAlbumWithVisibilities(ctx);

      // A person whose face sits on BOTH the Timeline and the Hidden album asset. The OWNER searches
      // (they hold PersonRead on their own person — a member could not filter by it). Combining the album
      // scope with the person scope must not open a bypass: the flat album gate still hides the Hidden
      // asset from the owner too (matches the album grid), while the Timeline asset comes through.
      const { person } = await ctx.newPerson({ ownerId: s.owner.id, name: 'ComboPerson' });
      await ctx.newAssetFace({ assetId: s.timelineAsset.id, personGroupId: person.personGroupId });
      await ctx.newAssetFace({ assetId: s.hiddenAsset.id, personGroupId: person.personGroupId });

      const auth = factory.auth({ user: { id: s.owner.id } });
      const response = await sut.searchMetadata(auth, {
        size: 250,
        albumIds: [s.album.id],
        personIds: [person.personGroupId],
      });
      const ids = itemIds(response);

      expect(ids).toContain(s.timelineAsset.id);
      expect(ids).not.toContain(s.hiddenAsset.id);
    });
  });

  describe('albumIds option — trash gate (Slice 1 / H1)', () => {
    it('excludes a trashed album asset from a Viewer member when withDeleted is requested', async () => {
      const { sut, ctx } = setup();
      const s = await seedAlbumWithTrashedAsset(ctx);
      const auth = factory.auth({ user: { id: s.member.id } });

      const response = await sut.searchMetadata(auth, { size: 250, albumIds: [s.album.id], withDeleted: true });
      const ids = itemIds(response);

      expect(ids).toContain(s.liveAsset.id);
      expect(ids).not.toContain(s.trashedAsset.id); // H1: trashed album asset must never leak via withDeleted
    });

    it('excludes the trashed album asset with no trash params too (regression)', async () => {
      const { sut, ctx } = setup();
      const s = await seedAlbumWithTrashedAsset(ctx);
      const auth = factory.auth({ user: { id: s.member.id } });

      const response = await sut.searchMetadata(auth, { size: 250, albumIds: [s.album.id] });
      const ids = itemIds(response);

      expect(ids).toContain(s.liveAsset.id);
      expect(ids).not.toContain(s.trashedAsset.id);
    });

    it('excludes the trashed album asset when queried via a matching trashedBefore/trashedAfter range', async () => {
      const { sut, ctx } = setup();
      const s = await seedAlbumWithTrashedAsset(ctx);
      const auth = factory.auth({ user: { id: s.member.id } });

      const response = await sut.searchMetadata(auth, {
        size: 250,
        albumIds: [s.album.id],
        trashedAfter: new Date('2000-01-01T00:00:00.000Z'),
        trashedBefore: new Date('2999-01-01T00:00:00.000Z'),
      });
      const ids = itemIds(response);

      // Note: liveAsset (deletedAt IS NULL) never matches a trashedBefore/After range on its
      // own — that's plain SQL null-comparison semantics, not the fix under test here. The
      // assertion that matters is that the flat `deletedAt IS NULL` album gate wins over a
      // trashedAfter/trashedBefore range that WOULD otherwise match the trashed asset.
      expect(ids).not.toContain(s.trashedAsset.id);
    });

    it("excludes the OWNER's own trashed album asset via the album path too (flat gate, no owner exception)", async () => {
      const { sut, ctx } = setup();
      const s = await seedAlbumWithTrashedAsset(ctx);
      const ownerAuth = factory.auth({ user: { id: s.owner.id } });

      const response = await sut.searchMetadata(ownerAuth, { size: 250, albumIds: [s.album.id], withDeleted: true });

      expect(itemIds(response)).not.toContain(s.trashedAsset.id);
    });

    it('OWNER still finds their trashed asset via the non-album userIds search path (untouched)', async () => {
      const { sut, ctx } = setup();
      const s = await seedAlbumWithTrashedAsset(ctx);
      const ownerAuth = factory.auth({ user: { id: s.owner.id } });

      // No albumIds -> userIds = [owner]; this path keeps its own withDeleted handling and is
      // untouched by the fix.
      const response = await sut.searchMetadata(ownerAuth, { size: 250, withDeleted: true });

      expect(itemIds(response)).toContain(s.trashedAsset.id);
    });

    it('gates a trashed asset reachable via an album linked into TWO spaces (member of one)', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'TwoSpaceTrashAlbum' });

      const { asset: liveAsset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
      const { asset: trashedAsset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: liveAsset.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: trashedAsset.id });
      await ctx.softDeleteAsset(trashedAsset.id);

      const { space: spaceA } = await ctx.newSharedSpace({ createdById: owner.id });
      const { space: spaceB } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: spaceA.id, userId: owner.id, role: 'owner' });
      await ctx.newSharedSpaceMember({ spaceId: spaceB.id, userId: owner.id, role: 'owner' });
      // member belongs ONLY to spaceA
      await ctx.newSharedSpaceMember({ spaceId: spaceA.id, userId: member.id, role: 'viewer' });
      await ctx.newSharedSpaceAlbum({ spaceId: spaceA.id, albumId: album.id });
      await ctx.newSharedSpaceAlbum({ spaceId: spaceB.id, albumId: album.id });

      const auth = factory.auth({ user: { id: member.id } });
      const response = await sut.searchMetadata(auth, { size: 250, albumIds: [album.id], withDeleted: true });
      const ids = itemIds(response);

      expect(ids).toContain(liveAsset.id);
      expect(ids).not.toContain(trashedAsset.id);
    });

    it('gate still applies when albumIds is combined with a personIds filter', async () => {
      const { sut, ctx } = setup();
      const s = await seedAlbumWithTrashedAsset(ctx);

      // A person whose face sits on BOTH the live and the trashed album asset. Combining the
      // album scope with the person scope must not open a bypass: the trash gate still hides
      // the trashed asset even for the owner, while the live asset comes through.
      const { person } = await ctx.newPerson({ ownerId: s.owner.id, name: 'TrashComboPerson' });
      await ctx.newAssetFace({ assetId: s.liveAsset.id, personGroupId: person.personGroupId });
      await ctx.newAssetFace({ assetId: s.trashedAsset.id, personGroupId: person.personGroupId });

      const auth = factory.auth({ user: { id: s.owner.id } });
      const response = await sut.searchMetadata(auth, {
        size: 250,
        albumIds: [s.album.id],
        personIds: [person.personGroupId],
        withDeleted: true,
      });
      const ids = itemIds(response);

      expect(ids).toContain(s.liveAsset.id);
      expect(ids).not.toContain(s.trashedAsset.id);
    });

    it('a Hidden album asset stays excluded alongside the new trash gate (both gates hold)', async () => {
      const { sut, ctx } = setup();
      const s = await seedAlbumWithVisibilities(ctx);
      await ctx.softDeleteAsset(s.timelineAsset.id);
      const auth = factory.auth({ user: { id: s.member.id } });

      const response = await sut.searchMetadata(auth, { size: 250, albumIds: [s.album.id], withDeleted: true });
      const ids = itemIds(response);

      expect(ids).not.toContain(s.hiddenAsset.id); // visibility gate still holds
      expect(ids).not.toContain(s.lockedAsset.id);
      expect(ids).not.toContain(s.timelineAsset.id); // now trashed -> excluded by the new gate
      expect(ids).toContain(s.archiveAsset.id); // untouched, live Archive asset still present
    });
  });

  describe('getSearchSuggestions', () => {
    it('should filter out empty search suggestions', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();

      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newExif({ assetId: asset.id, make: 'Canon' });

      const { asset: assetWithEmptyMake } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newExif({ assetId: assetWithEmptyMake.id, make: '' });

      const auth = factory.auth({ user: { id: user.id } });
      const suggestions = await sut.getSearchSuggestions(auth, {
        type: SearchSuggestionType.CAMERA_MAKE,
        includeNull: true,
      });

      expect(suggestions).toEqual(['Canon', null]);
    });
  });

  describe('searchRandom', () => {
    it('should filter out locked assets in a default session', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();

      await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Locked });

      const auth = factory.auth({ user: { id: user.id } });

      const response = await sut.searchRandom(auth, { size: 250 });

      expect(response.length).toBe(0);
    });
  });

  describe('new search shape', () => {
    it('should filter by an exif field and return a cursor-less single page', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newExif({ assetId: asset.id, city: 'Oslo' });
      const { asset: other } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newExif({ assetId: other.id, city: 'Bergen' });

      const auth = factory.auth({ user: { id: user.id } });
      const response = await sut.searchMetadata(auth, { size: 250, filter: { city: { eq: 'Oslo' } } });

      expect(response.assets.items).toEqual([expect.objectContaining({ id: asset.id })]);
      expect(response.assets.nextPage).toBeNull();
      expect(response.assets.nextCursor).toBeNull();
    });

    it('should combine OR branches', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { asset: oslo } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newExif({ assetId: oslo.id, city: 'Oslo' });
      const { asset: favorite } = await ctx.newAsset({ ownerId: user.id, isFavorite: true });
      await ctx.newAsset({ ownerId: user.id });

      const auth = factory.auth({ user: { id: user.id } });
      const response = await sut.searchMetadata(auth, {
        size: 250,
        filter: { or: [{ city: { eq: 'Oslo' } }, { isFavorite: { eq: true } }] },
      });

      expect(response.assets.items.map(({ id }) => id).toSorted()).toEqual([oslo.id, favorite.id].toSorted());
    });

    it('should scope a top-level album constraint to the album', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { user: otherUser } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: otherUser.id });
      const { album } = await ctx.newAlbum({ ownerId: user.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });

      const auth = factory.auth({ user: { id: user.id } });
      const response = await sut.searchMetadata(auth, { size: 250, filter: { albumIds: { any: [album.id] } } });

      expect(response.assets.items).toEqual([expect.objectContaining({ id: asset.id })]);
    });

    it('should scope an album-constrained branch to the album', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { user: otherUser } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: otherUser.id });
      const { album } = await ctx.newAlbum({ ownerId: user.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });

      const auth = factory.auth({ user: { id: user.id } });
      const response = await sut.searchMetadata(auth, {
        size: 250,
        filter: { or: [{ albumIds: { any: [album.id] } }] },
      });

      expect(response.assets.items).toEqual([expect.objectContaining({ id: asset.id })]);
    });

    it('should keep the ownership scope for branches without an album constraint', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { user: otherUser } = await ctx.newUser();
      const { asset: ownOslo } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newExif({ assetId: ownOslo.id, city: 'Oslo' });
      const { asset: foreignOslo } = await ctx.newAsset({ ownerId: otherUser.id });
      await ctx.newExif({ assetId: foreignOslo.id, city: 'Oslo' });
      const { asset: albumAsset } = await ctx.newAsset({ ownerId: otherUser.id });
      const { album } = await ctx.newAlbum({ ownerId: user.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: albumAsset.id });

      const auth = factory.auth({ user: { id: user.id } });
      const response = await sut.searchMetadata(auth, {
        size: 250,
        filter: { or: [{ albumIds: { any: [album.id] } }, { city: { eq: 'Oslo' } }] },
      });

      // the album branch searches the album, the city branch stays confined to the caller's own assets
      expect(response.assets.items.map(({ id }) => id).toSorted()).toEqual([ownOslo.id, albumAsset.id].toSorted());
    });

    it('should reject an inaccessible album anywhere in the filter', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { user: otherUser } = await ctx.newUser();
      const { album } = await ctx.newAlbum({ ownerId: otherUser.id });

      const auth = factory.auth({ user: { id: user.id } });

      await expect(
        sut.searchMetadata(auth, { size: 250, filter: { or: [{ albumIds: { none: [album.id] } }] } }),
      ).rejects.toThrow('Not found or no album.read access');
    });

    it('should return locked assets only to an elevated session that asks for them', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { asset: timeline } = await ctx.newAsset({ ownerId: user.id });
      const { asset: locked } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Locked });

      const unelevated = await sut.searchMetadata(factory.auth({ user: { id: user.id } }), { size: 250, filter: {} });
      expect(unelevated.assets.items).toEqual([expect.objectContaining({ id: timeline.id })]);

      const elevatedAuth = factory.auth({ user: { id: user.id }, session: { hasElevatedPermission: true } });
      const elevated = await sut.searchMetadata(elevatedAuth, {
        size: 250,
        filter: { visibility: { eq: AssetVisibility.Locked } },
      });
      expect(elevated.assets.items).toEqual([expect.objectContaining({ id: locked.id })]);
    });

    it('should exclude partner assets from a locked-only search', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { user: partner } = await ctx.newUser();
      await ctx.newPartner({ sharedById: partner.id, sharedWithId: user.id });
      const { asset: ownLocked } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Locked });
      await ctx.newAsset({ ownerId: partner.id, visibility: AssetVisibility.Locked });

      const auth = factory.auth({ user: { id: user.id }, session: { hasElevatedPermission: true } });
      const response = await sut.searchMetadata(auth, {
        size: 250,
        filter: { visibility: { eq: AssetVisibility.Locked } },
      });

      expect(response.assets.items).toEqual([expect.objectContaining({ id: ownLocked.id })]);
    });

    it('should never return partner locked assets, even for locked-matching mixed filters', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { user: partner } = await ctx.newUser();
      await ctx.newPartner({ sharedById: partner.id, sharedWithId: user.id });
      const { asset: ownLocked } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Locked });
      const { asset: partnerTimeline } = await ctx.newAsset({ ownerId: partner.id });
      await ctx.newAsset({ ownerId: partner.id, visibility: AssetVisibility.Locked });

      const auth = factory.auth({ user: { id: user.id }, session: { hasElevatedPermission: true } });
      const response = await sut.searchMetadata(auth, {
        size: 250,
        filter: { visibility: { in: [AssetVisibility.Locked, AssetVisibility.Timeline] } },
      });

      const ids = response.assets.items.map(({ id }) => id);
      expect(ids.toSorted()).toEqual([ownLocked.id, partnerTimeline.id].toSorted());
    });

    it('should paginate with an opaque cursor', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      for (let i = 0; i < 3; i++) {
        await ctx.newAsset({ ownerId: user.id });
      }

      const auth = factory.auth({ user: { id: user.id } });

      const firstPage = await sut.searchMetadata(auth, { filter: {}, size: 2 });
      expect(firstPage.assets.items.length).toBe(2);
      expect(firstPage.assets.nextPage).toBeNull();
      expect(firstPage.assets.nextCursor).toEqual(expect.any(String));

      const secondPage = await sut.searchMetadata(auth, { cursor: firstPage.assets.nextCursor!, size: 2 });
      expect(secondPage.assets.items.length).toBe(1);
      expect(secondPage.assets.nextCursor).toBeNull();

      const ids = [...firstPage.assets.items, ...secondPage.assets.items].map(({ id }) => id);
      expect(new Set(ids).size).toBe(3);
    });

    it('should not repeat rows when an asset is added between pages', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const assetIds: string[] = [];
      for (const day of ['01', '02', '03']) {
        const { asset } = await ctx.newAsset({ ownerId: user.id, fileCreatedAt: new Date(`2024-05-${day}T10:00:00Z`) });
        assetIds.push(asset.id);
      }

      const auth = factory.auth({ user: { id: user.id } });

      const firstPage = await sut.searchMetadata(auth, { filter: {}, size: 2 });
      expect(firstPage.assets.items.map(({ id }) => id)).toEqual([assetIds[2], assetIds[1]]);

      await ctx.newAsset({ ownerId: user.id, fileCreatedAt: new Date('2024-05-04T10:00:00Z') });

      const secondPage = await sut.searchMetadata(auth, { cursor: firstPage.assets.nextCursor!, size: 2 });
      expect(secondPage.assets.items.map(({ id }) => id)).toEqual([assetIds[0]]);
      expect(secondPage.assets.nextCursor).toBeNull();
    });

    it('should page into the null tail of a nullable order field', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const assetIds: string[] = [];
      for (const rating of [5, 3, null, null]) {
        const { asset } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newExif({ assetId: asset.id, rating });
        assetIds.push(asset.id);
      }

      const auth = factory.auth({ user: { id: user.id } });
      const ids = await collectPages((cursor) =>
        sut.searchMetadata(auth, {
          filter: {},
          size: 1,
          cursor,
          orderBy: { field: SearchOrderField.Rating, direction: AssetOrder.Desc },
        }),
      );

      expect(ids.slice(0, 2)).toEqual([assetIds[0], assetIds[1]]);
      expect(ids.slice(2).toSorted()).toEqual([assetIds[2], assetIds[3]].toSorted());
    });

    it('should order by fileSizeInBytes', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const sizes = [12_334, 599, 123_456];
      const assetIds: string[] = [];
      for (const fileSizeInByte of sizes) {
        const { asset } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newExif({ assetId: asset.id, fileSizeInByte });
        assetIds.push(asset.id);
      }

      const auth = factory.auth({ user: { id: user.id } });
      const response = await sut.searchMetadata(auth, {
        size: 250,
        orderBy: { field: SearchOrderField.FileSizeInBytes, direction: AssetOrder.Asc },
      });

      expect(response.assets.items.map(({ id }) => id)).toEqual([assetIds[1], assetIds[0], assetIds[2]]);
    });

    it('should page smart search results by embedding distance', async () => {
      const { searchRepository, assetIds, options, scope } = await seedSmartSearch(setup(), [0, 1, 2, 3, 4]);
      const ids = await collectSmartPages((cursor) =>
        searchRepository.searchSmartV3({ take: 2, cursor }, options, scope),
      );

      expect(ids).toEqual(assetIds);
    });

    it('should keep paging smart search after the last asset is deleted', async () => {
      const context = setup();
      const { searchRepository, assetIds, options, scope } = await seedSmartSearch(context, [0, 1, 2, 3, 4]);
      const { items } = await searchRepository.searchSmartV3({ take: 2 }, options, scope);
      await context.ctx.database.deleteFrom('asset').where('id', '=', items[1].id).execute();

      const next = await searchRepository.searchSmartV3({ take: 2, cursor: items[1] }, options, scope);
      expect(next.items.map(({ id }) => id)).toEqual(assetIds.slice(2, 4));
    });
  });

  // Gallery's hooks on the structured search: the same RBAC as the flat search (the viewer-scope oracle compares
  // the two per actor); these pin the re-gates that oracle does not seed.
  describe('new search shape: Gallery scope', () => {
    it("should keep the owner's hidden and trashed album assets from an album viewer", async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: viewer } = await ctx.newUser();
      const { asset: shown } = await ctx.newAsset({ ownerId: owner.id });
      const { asset: hidden } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Hidden });
      const { asset: trashed } = await ctx.newAsset({ ownerId: owner.id, deletedAt: new Date() });
      const { album } = await ctx.newAlbum({ ownerId: owner.id }, [shown.id, hidden.id, trashed.id]);
      await ctx.newAlbumUser({ albumId: album.id, userId: viewer.id, role: AlbumUserRole.Viewer });

      const response = await sut.searchMetadata(factory.auth({ user: { id: viewer.id } }), {
        size: 250,
        filter: { albumIds: { any: [album.id] } },
      });

      expect(response.assets.items.map(({ id }) => id)).toEqual([shown.id]);
    });

    it("should widen to a member's spaces without their owner-private assets, and mark only the viewer's favourites", async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Viewer });
      const { asset: shared } = await ctx.newAsset({ ownerId: owner.id, isFavorite: true });
      const { asset: hidden } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Hidden });
      const { asset: trashed } = await ctx.newAsset({ ownerId: owner.id, deletedAt: new Date() });
      for (const asset of [shared, hidden, trashed]) {
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.id });
      }
      const auth = factory.auth({ user: { id: member.id } });

      await expect(sut.searchMetadata(auth, { size: 250, filter: {} })).resolves.toMatchObject({
        assets: { items: [] },
      });
      const response = await sut.searchMetadata(auth, { size: 250, withSharedSpaces: true, filter: {} });
      expect(response.assets.items).toEqual([expect.objectContaining({ id: shared.id, isFavorite: false })]);
      await expect(
        sut.searchMetadata(auth, { size: 250, withSharedSpaces: true, filter: { isFavorite: { eq: true } } }),
      ).resolves.toMatchObject({ assets: { items: [] } });
    });
  });
  describe('getFilterSuggestions', () => {
    it('should return countries from the user assets', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();

      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newExif({ assetId: asset.id, country: 'Germany' });

      const auth = factory.auth({ user: { id: user.id } });
      const result = await sut.getFilterSuggestions(auth, {});

      expect(result.countries).toContain('Germany');
    });

    it('should return countries when withSharedSpaces is true and the user has no shared spaces', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();

      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newExif({ assetId: asset.id, country: 'Germany' });

      const auth = factory.auth({ user: { id: user.id } });
      const result = await sut.getFilterSuggestions(auth, { withSharedSpaces: true });

      expect(result.countries).toContain('Germany');
    });

    it('should return tagged people for the user', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();

      const { asset } = await ctx.newAsset({ ownerId: user.id });
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Alice' });
      await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });

      const auth = factory.auth({ user: { id: user.id } });
      const result = await sut.getFilterSuggestions(auth, {});

      expect(result.people.map((p) => p.name)).toContain('Alice');
    });

    it('should return people whose thumbnail has not been generated yet', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();

      const { asset } = await ctx.newAsset({ ownerId: user.id });
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Bob', thumbnailPath: '' });
      await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });

      const auth = factory.auth({ user: { id: user.id } });
      const result = await sut.getFilterSuggestions(auth, {});

      expect(result.people.map((p) => p.name)).toContain('Bob');
    });

    it('should return favorite people before alphabetical matches', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();

      const { asset: favoriteAsset } = await ctx.newAsset({ ownerId: user.id });
      const { person: favoritePerson } = await ctx.newPerson({ ownerId: user.id, name: 'Zelda', isFavorite: true });
      await ctx.newAssetFace({ assetId: favoriteAsset.id, personGroupId: favoritePerson.personGroupId });

      const { asset: nonFavoriteAsset } = await ctx.newAsset({ ownerId: user.id });
      const { person: nonFavoritePerson } = await ctx.newPerson({ ownerId: user.id, name: 'Alice', isFavorite: false });
      await ctx.newAssetFace({ assetId: nonFavoriteAsset.id, personGroupId: nonFavoritePerson.personGroupId });

      const auth = factory.auth({ user: { id: user.id } });
      const result = await sut.getFilterSuggestions(auth, {});

      expect(result.people.map((p) => p.name)).toEqual(['Zelda', 'Alice']);
    });

    it('should not leak owner favorite state into space people ordering', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: 'viewer' });

      const { asset: favoriteAsset } = await ctx.newAsset({ ownerId: owner.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: favoriteAsset.id, addedById: owner.id });
      const { person: favoritePerson } = await ctx.newPerson({ ownerId: owner.id, name: 'Zelda', isFavorite: true });
      const { assetFace: favoriteFace } = await ctx.newAssetFace({
        assetId: favoriteAsset.id,
        personGroupId: favoritePerson.personGroupId,
      });
      const favoriteSpacePerson = await ctx.database
        .insertInto('shared_space_person')
        .values({ spaceId: space.id, name: 'Zelda Space', representativeFaceId: favoriteFace.id })
        .returningAll()
        .executeTakeFirstOrThrow();
      await ctx.database
        .insertInto('shared_space_person_face')
        .values({ personId: favoriteSpacePerson.id, assetFaceId: favoriteFace.id })
        .execute();

      const { asset: nonFavoriteAsset } = await ctx.newAsset({ ownerId: owner.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: nonFavoriteAsset.id, addedById: owner.id });
      const { person: nonFavoritePerson } = await ctx.newPerson({
        ownerId: owner.id,
        name: 'Alice',
        isFavorite: false,
      });
      const { assetFace: nonFavoriteFace } = await ctx.newAssetFace({
        assetId: nonFavoriteAsset.id,
        personGroupId: nonFavoritePerson.personGroupId,
      });
      const nonFavoriteSpacePerson = await ctx.database
        .insertInto('shared_space_person')
        .values({ spaceId: space.id, name: 'Alice Space', representativeFaceId: nonFavoriteFace.id })
        .returningAll()
        .executeTakeFirstOrThrow();
      await ctx.database
        .insertInto('shared_space_person_face')
        .values({ personId: nonFavoriteSpacePerson.id, assetFaceId: nonFavoriteFace.id })
        .execute();

      const auth = factory.auth({ user: { id: member.id } });
      const result = await sut.getFilterSuggestions(auth, { spaceId: space.id });

      expect(result.people.map((p) => p.name)).toEqual(['Alice Space', 'Zelda Space']);
    });

    it('returns album facets for a viewer-role user who owns none of the shared album assets (issue #655)', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: viewer } = await ctx.newUser();

      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      await ctx.newExif({ assetId: asset.id, country: 'Germany', make: 'Sony' });
      const { person } = await ctx.newPerson({ ownerId: owner.id, name: 'Ada' });
      await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });

      const { album } = await ctx.newAlbum({ ownerId: owner.id }, [asset.id]);
      await ctx.newAlbumUser({ albumId: album.id, userId: viewer.id, role: AlbumUserRole.Viewer });

      const auth = factory.auth({ user: { id: viewer.id } });
      const result = await sut.getFilterSuggestions(auth, { albumId: album.id });

      expect(result.countries).toContain('Germany');
      expect(result.cameraMakes).toContain('Sony');
      expect(result.people.map((p) => p.name)).toContain('Ada');
    });

    it('E19: camera suggestions in a Space include cameras from assets the viewer does not own', async () => {
      const { sut, ctx } = setup();
      const { user: anna } = await ctx.newUser();
      const { user: ben } = await ctx.newUser();
      const { user: viewer } = await ctx.newUser();

      const { space } = await ctx.newSharedSpace({ createdById: anna.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: anna.id, role: SharedSpaceRole.Owner });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: ben.id, role: SharedSpaceRole.Editor });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewer.id, role: SharedSpaceRole.Viewer });

      for (const [ownerId, make] of [
        [anna.id, 'Apple'],
        [ben.id, 'Canon'],
      ] as const) {
        const { asset } = await ctx.newAsset({ ownerId });
        await ctx.newExif({ assetId: asset.id, make, timeZone: 'UTC' });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: ownerId });
      }

      const auth = factory.auth({ user: { id: viewer.id } });
      const result = await sut.getFilterSuggestions(auth, { spaceId: space.id });

      // applySuggestionScope's spaceId branch (search.repository.ts:1257-1274) carries NO ownerId
      // predicate. If someone reintroduces one, the viewer sees an empty dropdown — issue #655.
      expect(result.cameraMakes).toEqual(expect.arrayContaining(['Apple', 'Canon']));
    });
  });

  describe('getFilterSuggestions album permission boundaries', () => {
    it('exposes every facet type of the album owner assets to a shared viewer', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: viewer } = await ctx.newUser();
      const asset = await seedFacetAsset(ctx, owner.id, 'Owner');
      const { album } = await ctx.newAlbum({ ownerId: owner.id }, [asset.id]);
      await ctx.newAlbumUser({ albumId: album.id, userId: viewer.id, role: AlbumUserRole.Viewer });

      const result = await sut.getFilterSuggestions(factory.auth({ user: { id: viewer.id } }), { albumId: album.id });

      expectFacetsPresent(result, 'Owner');
      expect(result.ratings).toContain(5);
      expect(result.mediaTypes.length).toBeGreaterThan(0);
    });

    it('exposes assets contributed by a shared editor to other album members', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: editor } = await ctx.newUser();
      const { user: viewer } = await ctx.newUser();
      const ownerAsset = await seedFacetAsset(ctx, owner.id, 'Owner');
      const editorAsset = await seedFacetAsset(ctx, editor.id, 'Editor');
      const { album } = await ctx.newAlbum({ ownerId: owner.id }, [ownerAsset.id]);
      await ctx.newAlbumUser({ albumId: album.id, userId: editor.id, role: AlbumUserRole.Editor });
      await ctx.newAlbumUser({ albumId: album.id, userId: viewer.id, role: AlbumUserRole.Viewer });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: editorAsset.id });

      const result = await sut.getFilterSuggestions(factory.auth({ user: { id: viewer.id } }), { albumId: album.id });

      expectFacetsPresent(result, 'Owner');
      expectFacetsPresent(result, 'Editor');
    });

    it('does not leak a non-participant asset that was placed in the album', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: viewer } = await ctx.newUser();
      const { user: stranger } = await ctx.newUser();
      const ownerAsset = await seedFacetAsset(ctx, owner.id, 'Owner');
      const strangerAsset = await seedFacetAsset(ctx, stranger.id, 'Stranger');
      const { album } = await ctx.newAlbum({ ownerId: owner.id }, [ownerAsset.id]);
      await ctx.newAlbumUser({ albumId: album.id, userId: viewer.id, role: AlbumUserRole.Viewer });
      // The stranger is neither the album owner nor a shared user, yet their asset is
      // referenced by the album — it must never surface in the album facets.
      await ctx.newAlbumAsset({ albumId: album.id, assetId: strangerAsset.id });

      const result = await sut.getFilterSuggestions(factory.auth({ user: { id: viewer.id } }), { albumId: album.id });

      expectFacetsPresent(result, 'Owner');
      expectFacetsAbsent(result, 'Stranger');
    });

    it('exposes a timeline-sharing partner asset to the album viewer', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: viewer } = await ctx.newUser();
      const { user: partner } = await ctx.newUser();
      await ctx.newPartner({ sharedById: partner.id, sharedWithId: viewer.id, inTimeline: true });
      const ownerAsset = await seedFacetAsset(ctx, owner.id, 'Owner');
      const partnerAsset = await seedFacetAsset(ctx, partner.id, 'Partner');
      const { album } = await ctx.newAlbum({ ownerId: owner.id }, [ownerAsset.id]);
      await ctx.newAlbumUser({ albumId: album.id, userId: viewer.id, role: AlbumUserRole.Viewer });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: partnerAsset.id });

      const result = await sut.getFilterSuggestions(factory.auth({ user: { id: viewer.id } }), { albumId: album.id });

      expectFacetsPresent(result, 'Partner');
    });

    it('does not leak an asset from a partner who is not sharing their timeline', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: viewer } = await ctx.newUser();
      const { user: partner } = await ctx.newUser();
      await ctx.newPartner({ sharedById: partner.id, sharedWithId: viewer.id, inTimeline: false });
      const ownerAsset = await seedFacetAsset(ctx, owner.id, 'Owner');
      const partnerAsset = await seedFacetAsset(ctx, partner.id, 'Partner');
      const { album } = await ctx.newAlbum({ ownerId: owner.id }, [ownerAsset.id]);
      await ctx.newAlbumUser({ albumId: album.id, userId: viewer.id, role: AlbumUserRole.Viewer });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: partnerAsset.id });

      const result = await sut.getFilterSuggestions(factory.auth({ user: { id: viewer.id } }), { albumId: album.id });

      expectFacetsPresent(result, 'Owner');
      expectFacetsAbsent(result, 'Partner');
    });

    it('denies filter suggestions to a user without album access', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: outsider } = await ctx.newUser();
      const ownerAsset = await seedFacetAsset(ctx, owner.id, 'Owner');
      const { album } = await ctx.newAlbum({ ownerId: owner.id }, [ownerAsset.id]);

      await expect(
        sut.getFilterSuggestions(factory.auth({ user: { id: outsider.id } }), { albumId: album.id }),
      ).rejects.toThrow();
    });

    it('scopes facets to the requested album and not the owner other albums', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: viewer } = await ctx.newUser();
      const sharedAsset = await seedFacetAsset(ctx, owner.id, 'Shared');
      const otherAsset = await seedFacetAsset(ctx, owner.id, 'Other');
      const { album: shared } = await ctx.newAlbum({ ownerId: owner.id }, [sharedAsset.id]);
      await ctx.newAlbum({ ownerId: owner.id }, [otherAsset.id]);
      await ctx.newAlbumUser({ albumId: shared.id, userId: viewer.id, role: AlbumUserRole.Viewer });

      const result = await sut.getFilterSuggestions(factory.auth({ user: { id: viewer.id } }), { albumId: shared.id });

      expectFacetsPresent(result, 'Shared');
      expectFacetsAbsent(result, 'Other');
    });

    it('does not leak a non-participant asset city into album city drill-down suggestions', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: viewer } = await ctx.newUser();
      const { user: stranger } = await ctx.newUser();
      const ownerAsset = await seedFacetAsset(ctx, owner.id, 'Owner');
      const strangerAsset = await seedFacetAsset(ctx, stranger.id, 'Stranger');
      const { album } = await ctx.newAlbum({ ownerId: owner.id }, [ownerAsset.id]);
      await ctx.newAlbumUser({ albumId: album.id, userId: viewer.id, role: AlbumUserRole.Viewer });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: strangerAsset.id });

      const cities = await sut.getSearchSuggestions(factory.auth({ user: { id: viewer.id } }), {
        type: SearchSuggestionType.CITY,
        albumId: album.id,
      });

      expect(cities).toContain('Owner-City');
      expect(cities).not.toContain('Stranger-City');
    });
  });

  // Slice 10: Archive assets of other space members now surface in space-scoped search
  // (matching the browse / timeline gate). Hidden and Locked remain excluded always.
  describe('space-scoped visibility (Slice 10 — Archive exposed, Hidden/Locked blocked)', () => {
    it('shows another member archived asset in an elevated spaceId metadata search (spaceId path)', async () => {
      const { sut, ctx } = setup();
      const { owner, member, space } = await setupSpace(ctx);
      const archived = await shareAsset(ctx, space.id, owner.id, AssetVisibility.Archive);
      const timeline = await shareAsset(ctx, space.id, owner.id, AssetVisibility.Timeline);

      const result = await sut.searchMetadata(elevated(member.id), { size: 250, spaceId: space.id });
      const ids = result.assets.items.map((a) => a.id);

      expect(ids).toContain(timeline.id);
      expect(ids).toContain(archived.id);
    });

    it('hides another member hidden and locked assets from an elevated spaceId metadata search', async () => {
      const { sut, ctx } = setup();
      const { owner, member, space } = await setupSpace(ctx);
      const hidden = await shareAsset(ctx, space.id, owner.id, AssetVisibility.Hidden);
      const locked = await shareAsset(ctx, space.id, owner.id, AssetVisibility.Locked);
      const timeline = await shareAsset(ctx, space.id, owner.id, AssetVisibility.Timeline);

      const result = await sut.searchMetadata(elevated(member.id), { size: 250, spaceId: space.id });
      const ids = result.assets.items.map((a) => a.id);

      expect(ids).toContain(timeline.id);
      expect(ids).not.toContain(hidden.id);
      expect(ids).not.toContain(locked.id);
    });

    it("exposes the caller's OWN archived asset in a space (elevated, per-owner elevation)", async () => {
      const { sut, ctx } = setup();
      const { member, space } = await setupSpace(ctx);
      const ownArchived = await shareAsset(ctx, space.id, member.id, AssetVisibility.Archive);

      const result = await sut.searchMetadata(elevated(member.id), { size: 250, spaceId: space.id });
      const ids = result.assets.items.map((a) => a.id);

      expect(ids).toContain(ownArchived.id);
    });

    it('shows another member Archive but hides Hidden/Locked for a non-elevated member (spaceId path)', async () => {
      const { sut, ctx } = setup();
      const { owner, member, space } = await setupSpace(ctx);
      const archived = await shareAsset(ctx, space.id, owner.id, AssetVisibility.Archive);
      const hidden = await shareAsset(ctx, space.id, owner.id, AssetVisibility.Hidden);
      const locked = await shareAsset(ctx, space.id, owner.id, AssetVisibility.Locked);
      const timeline = await shareAsset(ctx, space.id, owner.id, AssetVisibility.Timeline);

      const auth = factory.auth({ user: { id: member.id } });
      const result = await sut.searchMetadata(auth, { size: 250, spaceId: space.id });
      const ids = result.assets.items.map((a) => a.id);

      expect(ids).toContain(timeline.id);
      expect(ids).toContain(archived.id);
      expect(ids).not.toContain(hidden.id);
      expect(ids).not.toContain(locked.id);
    });

    it('exposes another member archived when the caller explicitly requests visibility=Archive (spaceId path)', async () => {
      const { sut, ctx } = setup();
      const { owner, member, space } = await setupSpace(ctx);
      const otherArchived = await shareAsset(ctx, space.id, owner.id, AssetVisibility.Archive);
      const ownArchived = await shareAsset(ctx, space.id, member.id, AssetVisibility.Archive);

      const result = await sut.searchMetadata(elevated(member.id), {
        size: 250,
        spaceId: space.id,
        visibility: AssetVisibility.Archive,
      });
      const ids = result.assets.items.map((a) => a.id);

      expect(ids).toContain(ownArchived.id);
      expect(ids).toContain(otherArchived.id);
    });

    it('shows another member archived asset in the withSharedSpaces (timeline) path for an elevated caller', async () => {
      const { sut, ctx } = setup();
      const { owner, member, space } = await setupSpace(ctx);
      const archived = await shareAsset(ctx, space.id, owner.id, AssetVisibility.Archive);
      const timeline = await shareAsset(ctx, space.id, owner.id, AssetVisibility.Timeline);

      const result = await sut.searchMetadata(elevated(member.id), { size: 250, withSharedSpaces: true });
      const ids = result.assets.items.map((a) => a.id);

      expect(ids).toContain(timeline.id);
      expect(ids).toContain(archived.id);
    });

    it('includes another member archived asset in elevated spaceId statistics', async () => {
      const { sut, ctx } = setup();
      const { owner, member, space } = await setupSpace(ctx);
      await shareAsset(ctx, space.id, owner.id, AssetVisibility.Archive);
      await shareAsset(ctx, space.id, owner.id, AssetVisibility.Timeline);

      const result = await sut.searchStatistics(elevated(member.id), { spaceId: space.id });

      // Both Archive and Timeline count — Slice 10 aligns search with browse.
      expect(result).toEqual({ total: 2 });
    });

    it('shows archived assets of every other owner in a mixed-owner space (elevated)', async () => {
      const { sut, ctx } = setup();
      const { owner, member, space } = await setupSpace(ctx);
      const { user: secondOwner } = await ctx.newUser();
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: secondOwner.id, role: 'viewer' });

      const archivedA = await shareAsset(ctx, space.id, owner.id, AssetVisibility.Archive);
      const archivedC = await shareAsset(ctx, space.id, secondOwner.id, AssetVisibility.Archive);
      const timelineA = await shareAsset(ctx, space.id, owner.id, AssetVisibility.Timeline);

      const result = await sut.searchMetadata(elevated(member.id), { size: 250, spaceId: space.id });
      const ids = result.assets.items.map((a) => a.id);

      expect(ids).toContain(timelineA.id);
      expect(ids).toContain(archivedA.id);
      expect(ids).toContain(archivedC.id);
    });

    it('shows another member archived asset in searchLargeAssets (spaceId path)', async () => {
      const { sut, ctx } = setup();
      const { owner, member, space } = await setupSpace(ctx);
      const { asset: archived } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Archive });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: archived.id, addedById: owner.id });
      await ctx.newExif({ assetId: archived.id, fileSizeInByte: 999_999 });

      const auth = factory.auth({ user: { id: member.id } });
      const result = await sut.searchLargeAssets(auth, { size: 250, spaceId: space.id });

      expect(result.map((a) => a.id)).toContain(archived.id);
    });

    it('shows another member archived asset in searchLargeAssets (withSharedSpaces path)', async () => {
      const { sut, ctx } = setup();
      const { owner, member, space } = await setupSpace(ctx);
      const { asset: archived } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Archive });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: archived.id, addedById: owner.id });
      await ctx.newExif({ assetId: archived.id, fileSizeInByte: 999_999 });

      const result = await sut.searchLargeAssets(elevated(member.id), { size: 250, withSharedSpaces: true });

      expect(result.map((a) => a.id)).toContain(archived.id);
    });

    it('hides another member Hidden/Locked from searchLargeAssets (spaceId path)', async () => {
      const { sut, ctx } = setup();
      const { owner, member, space } = await setupSpace(ctx);
      const { asset: hidden } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Hidden });
      const { asset: locked } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Locked });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: hidden.id, addedById: owner.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: locked.id, addedById: owner.id });
      await ctx.newExif({ assetId: hidden.id, fileSizeInByte: 999_999 });
      await ctx.newExif({ assetId: locked.id, fileSizeInByte: 999_999 });

      const result = await sut.searchLargeAssets(elevated(member.id), { size: 250, spaceId: space.id });
      const ids = result.map((a) => a.id);

      expect(ids).not.toContain(hidden.id);
      expect(ids).not.toContain(locked.id);
    });
  });

  // ── Slice 5: facets / suggestions must apply the same M3 visibility gate as search ──
  describe('space-scoped facet/suggestion visibility (M3 — Slice 5)', () => {
    // getFilterSuggestions (spaceId path)
    // NOTE: people facets in the spaceId path come from shared_space_person rows (not plain person
    // rows), so seedSpaceAssetWithFacets is insufficient to populate them. We assert non-person
    // facets (country/make/tag) which are enough to prove the visibility gate fires.
    it('hides another member Hidden asset from spaceId getFilterSuggestions', async () => {
      const { sut, ctx } = setup();
      const { owner, member, space } = await setupSpace(ctx);
      await seedSpaceAssetWithFacets(ctx, space.id, owner.id, 'HiddenOwner', AssetVisibility.Hidden);
      // Positive control: owner's Timeline asset is present
      await seedSpaceAssetWithFacets(ctx, space.id, owner.id, 'TimelineOwner', AssetVisibility.Timeline);

      const result = await sut.getFilterSuggestions(factory.auth({ user: { id: member.id } }), {
        spaceId: space.id,
      });

      expectNonPersonFacetsAbsent(result, 'HiddenOwner');
      expectNonPersonFacetsPresent(result, 'TimelineOwner');
    });

    it('hides another member Locked asset from spaceId getFilterSuggestions (elevated)', async () => {
      const { sut, ctx } = setup();
      const { owner, member, space } = await setupSpace(ctx);
      await seedSpaceAssetWithFacets(ctx, space.id, owner.id, 'LockedOwner', AssetVisibility.Locked);
      await seedSpaceAssetWithFacets(ctx, space.id, owner.id, 'TimelineOwner2', AssetVisibility.Timeline);

      const result = await sut.getFilterSuggestions(elevated(member.id), { spaceId: space.id });

      expectNonPersonFacetsAbsent(result, 'LockedOwner');
      expectNonPersonFacetsPresent(result, 'TimelineOwner2');
    });

    it("exposes the caller's own Locked asset from spaceId getFilterSuggestions (elevated, own-M3)", async () => {
      const { sut, ctx } = setup();
      const { member, space } = await setupSpace(ctx);
      await seedSpaceAssetWithFacets(ctx, space.id, member.id, 'OwnLocked', AssetVisibility.Locked);

      const result = await sut.getFilterSuggestions(elevated(member.id), { spaceId: space.id });

      expectNonPersonFacetsPresent(result, 'OwnLocked');
    });

    it('hides showInTimeline=false album asset from spaceId getFilterSuggestions', async () => {
      const { sut, ctx } = setup();
      const { owner, member, space } = await setupSpace(ctx);
      const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'NoTimelineAlbumFacet' });
      const { asset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await ctx.newExif({ assetId: asset.id, country: 'NoTimeline-Country', make: 'NoTimeline-Make' });
      await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id, showInTimeline: false });

      const result = await sut.getFilterSuggestions(factory.auth({ user: { id: member.id } }), {
        spaceId: space.id,
      });

      expect(result.countries).not.toContain('NoTimeline-Country');
      expect(result.cameraMakes).not.toContain('NoTimeline-Make');
    });

    // getFilterSuggestions (timelineSpaceIds / withSharedSpaces path)
    // NOTE: people in this path come from getFilteredIdentityPeople (face_identity_face linkage),
    // not plain person rows, so we assert non-person facets only.
    it('hides another member Hidden asset from withSharedSpaces getFilterSuggestions', async () => {
      const { sut, ctx } = setup();
      const { owner, member, space } = await setupSpace(ctx);
      await seedSpaceAssetWithFacets(ctx, space.id, owner.id, 'TLHiddenOwner', AssetVisibility.Hidden);
      await seedSpaceAssetWithFacets(ctx, space.id, owner.id, 'TLTimelineOwner', AssetVisibility.Timeline);

      const result = await sut.getFilterSuggestions(elevated(member.id), { withSharedSpaces: true });

      expectNonPersonFacetsAbsent(result, 'TLHiddenOwner');
      expectNonPersonFacetsPresent(result, 'TLTimelineOwner');
    });

    it('hides showInTimeline=false album asset from withSharedSpaces getFilterSuggestions', async () => {
      const { sut, ctx } = setup();
      const { owner, member, space } = await setupSpace(ctx);
      const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'TLNoTimelineAlbum' });
      const { asset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await ctx.newExif({ assetId: asset.id, country: 'TLNoTimeline-Country' });
      await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id, showInTimeline: false });

      const result = await sut.getFilterSuggestions(factory.auth({ user: { id: member.id } }), {
        withSharedSpaces: true,
      });

      expect(result.countries).not.toContain('TLNoTimeline-Country');
    });

    // getSearchSuggestions (spaceId path)
    it('hides another member Hidden city from spaceId getSearchSuggestions', async () => {
      const { sut, ctx } = setup();
      const { owner, member, space } = await setupSpace(ctx);
      await seedSpaceAssetWithFacets(ctx, space.id, owner.id, 'SugHidden', AssetVisibility.Hidden);
      await seedSpaceAssetWithFacets(ctx, space.id, owner.id, 'SugTimeline', AssetVisibility.Timeline);

      const cities = await sut.getSearchSuggestions(factory.auth({ user: { id: member.id } }), {
        type: SearchSuggestionType.CITY,
        spaceId: space.id,
      });

      expect(cities).not.toContain('SugHidden-City');
      expect(cities).toContain('SugTimeline-City');
    });

    it('hides showInTimeline=false album city from spaceId getSearchSuggestions', async () => {
      const { sut, ctx } = setup();
      const { owner, member, space } = await setupSpace(ctx);
      const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'SugNoTimelineAlbum' });
      const { asset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await ctx.newExif({ assetId: asset.id, city: 'SugNoTimeline-City', country: 'France' });
      await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id, showInTimeline: false });

      const cities = await sut.getSearchSuggestions(factory.auth({ user: { id: member.id } }), {
        type: SearchSuggestionType.CITY,
        spaceId: space.id,
      });

      expect(cities).not.toContain('SugNoTimeline-City');
    });
  });

  describe('album-linked space assets', () => {
    it('should include album-linked assets in searchMetadata when filtering by spaceId (showInTimeline=true)', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();

      const { album } = await ctx.newAlbum({ ownerId: owner.id });
      const { asset: albumAsset } = await ctx.newAsset({ ownerId: owner.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: albumAsset.id });

      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: 'viewer' });
      await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id, showInTimeline: true });

      const auth = factory.auth({ user: { id: member.id } });

      const result = await sut.searchMetadata(auth, { size: 250, spaceId: space.id });

      expect(result.assets.items).toEqual([expect.objectContaining({ id: albumAsset.id })]);
    });

    it('should NOT include album-linked assets in searchMetadata when showInTimeline=false', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();

      const { album } = await ctx.newAlbum({ ownerId: owner.id });
      const { asset: albumAsset } = await ctx.newAsset({ ownerId: owner.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: albumAsset.id });

      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: 'viewer' });
      await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id, showInTimeline: false });

      const auth = factory.auth({ user: { id: member.id } });

      const result = await sut.searchMetadata(auth, { size: 250, spaceId: space.id });

      expect(result.assets.items.find((a) => a.id === albumAsset.id)).toBeUndefined();
    });
  });

  /**
  The `ownerId` (contributor) filter on the SEARCH/MAP query builder.
  
  `ownerId` lives on BaseSearchSchema (search.dto.ts), so metadata/random/smart/statistics all
  inherit it, and `GET /gallery/map/markers` forwards it too — five endpoints whose ONLY
  implementation of the filter is a single clause in searchAssetBuilder (database.ts):
  
      .$if(options.ownerId !== undefined, (qb) => qb.where('asset.ownerId', '=', asUuid(options.ownerId!)))
  
  That is a DIFFERENT builder from the timeline's withTimeBucketAssetFilters (asset.repository.ts),
  whose equivalent contract is pinned by E20/E21/E21b/E21c in timeline.service.spec.ts. Until these
  tests existed, the whole 4,799-test unit suite stayed green with the clause above mutated to
  `.$if(false, …)`, and the only guards against merging ownerId into the `userIds` SCOPING
  predicate — a cross-owner widening leak — were service-level MOCK assertions, which a
  repository-level change bypasses entirely.
  
  Two mutations must break something here:
    1. drop the AND  → a stranger's ownerId returns the caller's whole visible scope, not [].
    2. anyUuid([...userIds, ownerId]) → the stranger's OWN assets come back. A real leak.
  Every assertion below is paired with a NON-EMPTY BASELINE, or "returns []" would prove nothing.
  */
  describe('contextual filters — ownerId (searchAssetBuilder)', () => {
    it('narrows a Space search to one contributor', async () => {
      const { sut, ctx } = setup();
      const { space, anna, viewer, annaAsset, benAsset } = await createTwoOwnerSpace(ctx);
      const auth = factory.auth({ user: { id: viewer.id } });

      // Baseline: unfiltered, the viewer sees BOTH contributors. Without this the assertion below
      // would pass vacuously on any bug that empties the result.
      const unfiltered = await searchIds(sut, auth, { spaceId: space.id });
      expect(unfiltered).toEqual(expect.arrayContaining([annaAsset.id, benAsset.id]));

      const ids = await searchIds(sut, auth, { spaceId: space.id, ownerId: anna.id });

      expect(ids).toEqual([annaAsset.id]);
      expect(ids).not.toContain(benAsset.id);
    });

    it('E20 twin: ownerId of a non-member returns EMPTY inside a Space (narrows, never widens)', async () => {
      const { sut, ctx } = setup();
      const { space, viewer, annaAsset, benAsset } = await createTwoOwnerSpace(ctx);
      const { user: carol } = await ctx.newUser(); // not a member of the space
      const auth = factory.auth({ user: { id: viewer.id } });

      const unfiltered = await searchIds(sut, auth, { spaceId: space.id });
      expect(unfiltered).toEqual(expect.arrayContaining([annaAsset.id, benAsset.id]));

      const ids = await searchIds(sut, auth, { spaceId: space.id, ownerId: carol.id });

      expect(ids).toEqual([]);
    });

    it('ownerId does NOT widen a Space search: an owner asset outside the space stays out', async () => {
      const { sut, ctx } = setup();
      const { space, anna, viewer, annaAsset } = await createTwoOwnerSpace(ctx);
      const auth = factory.auth({ user: { id: viewer.id } });

      // Anna also owns an asset OUTSIDE the space. Filtering the space by owner=anna must not pull
      // it in — the filter narrows within the scope, it never re-opens the scope.
      const { asset: outsideAsset } = await ctx.newAsset({ ownerId: anna.id });

      const ids = await searchIds(sut, auth, { spaceId: space.id, ownerId: anna.id });

      expect(ids).toEqual([annaAsset.id]);
      expect(ids).not.toContain(outsideAsset.id);
    });

    it('E21 twin: ownerId of a stranger on the personal search returns EMPTY (no leak)', async () => {
      const { sut, ctx } = setup();
      const { user: me } = await ctx.newUser();
      const { user: carol } = await ctx.newUser();

      // I MUST own an asset. Without this the assertion is vacuous: an empty library returns []
      // whether or not the filter is applied at all, so the test would pass on the RED run.
      const { asset: myAsset } = await ctx.newAsset({ ownerId: me.id });

      // Carol is a stranger — no space, no album, no partnership. Her asset must never surface.
      const { asset: carolAsset } = await ctx.newAsset({ ownerId: carol.id });

      const auth = factory.auth({ user: { id: me.id } });

      // Baseline: my search is NOT empty, and does not already contain Carol's asset.
      const unfiltered = await searchIds(sut, auth, {});
      expect(unfiltered).toContain(myAsset.id);
      expect(unfiltered).not.toContain(carolAsset.id);

      // userIds is scoped to [me] (+ timeline partners), so the query is
      // (ownerId = ANY[me]) AND (ownerId = carol) = empty. THIS is the test that goes red if
      // ownerId is ever merged into the userIds scoping predicate — the leak direction.
      const ids = await searchIds(sut, auth, { ownerId: carol.id });

      expect(ids).toEqual([]);
      expect(ids).not.toContain(carolAsset.id);
    });

    /**
    THE OTHER WIDENING VECTOR. The userIds clause that ANDs on the personal path
    (`!!options.userIds && !options.spaceId && !options.timelineSpaceIds`) is switched OFF once
    `withSharedSpaces` populates timelineSpaceIds — a different OR-group takes over. An
    implementer who merged ownerId into userIds inside THAT group would still pass every test
    above. These two are the E21b/E21c twins for the search path. Do not delete them.
    */
    it('E21b twin: ownerId of a stranger under withSharedSpaces returns EMPTY (the real leak vector)', async () => {
      const { sut, ctx } = setup();
      const { viewer, annaAsset, benAsset } = await createTwoOwnerSpace(ctx);
      const { user: carol } = await ctx.newUser();

      // Carol is a stranger with an asset, outside every space the viewer can see.
      const { asset: carolAsset } = await ctx.newAsset({ ownerId: carol.id });

      const auth = factory.auth({ user: { id: viewer.id } });

      // Baseline: withSharedSpaces DOES return the space assets for this viewer (who owns nothing),
      // and does NOT already contain Carol's. So an empty result below is the filter, not a broken
      // query.
      const unfiltered = await searchIds(sut, auth, { withSharedSpaces: true });
      expect(unfiltered).toEqual(expect.arrayContaining([annaAsset.id, benAsset.id]));
      expect(unfiltered).not.toContain(carolAsset.id);

      const ids = await searchIds(sut, auth, { withSharedSpaces: true, ownerId: carol.id });

      expect(ids).toEqual([]);
      expect(ids).not.toContain(carolAsset.id);
    });

    it('E21c twin: ownerId under withSharedSpaces narrows to that member, not to everything', async () => {
      const { sut, ctx } = setup();
      const { anna, viewer, annaAsset, benAsset } = await createTwoOwnerSpace(ctx);
      const auth = factory.auth({ user: { id: viewer.id } });

      const unfiltered = await searchIds(sut, auth, { withSharedSpaces: true });
      expect(unfiltered).toEqual(expect.arrayContaining([annaAsset.id, benAsset.id]));

      const ids = await searchIds(sut, auth, { withSharedSpaces: true, ownerId: anna.id });

      expect(ids).toContain(annaAsset.id);
      expect(ids).not.toContain(benAsset.id);
    });
  });
});
