/**
Parent tags in the filter panel (discussion #891, specs/2026-12-26-parent-tags-in-filters-design.md). The panel's tag
list names every level above a tag a visible photo carries, and picking a parent narrows the other lists by its whole
branch, as the timeline does (`withAnyTagId`). Tags are made through `upsertTags`, as the API makes them, so every
level exists with its `tag_closure` rows.
*/
import { Kysely } from 'kysely';
import { AssetVisibility, SharedSpaceRole } from 'src/enum.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { upsertTags } from 'src/utils/tag.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

const embedding = `[${Array.from({ length: 512 }, () => '0.01').join(',')}]`;

const setup = () => {
  const { ctx } = newMediumService(BaseService, {
    database,
    real: [FilterSuggestionRepository, SmartFacetRepository, TagRepository],
    mock: [LoggingRepository],
  });
  return { ctx, suggestions: ctx.get(FilterSuggestionRepository), facets: ctx.get(SmartFacetRepository) };
};

type Ctx = ReturnType<typeof setup>['ctx'];

const newPhoto = async (ctx: Ctx, ownerId: string, country: string, extra: { deletedAt?: Date } = {}) => {
  const { asset } = await ctx.newAsset({ ownerId, visibility: AssetVisibility.Timeline, ...extra });
  await ctx.newExif({ assetId: asset.id, country });
  await ctx.database.insertInto('smart_search').values({ assetId: asset.id, embedding }).execute();
  return asset.id;
};

const tag = async (ctx: Ctx, userId: string, value: string, assetIds: string[]) => {
  const [leaf] = await upsertTags(ctx.get(TagRepository), { userId, tags: [value] });
  await ctx.newTagAsset({ tagIds: [leaf.id], assetIds });
  return leaf.id;
};

const idOf = async (ctx: Ctx, userId: string, value: string) =>
  (await ctx.get(TagRepository).getByValue(userId, value))!.id;

const values = (tags: Array<{ value: string }>) => tags.map(({ value }) => value);

/**
One owner: a photo from Greece tagged three levels deep, one from Italy tagged `Food`, a trashed photo tagged under
`Gone`, and a tag `Unused` on no photo.
*/
const seedOwner = async (ctx: Ctx) => {
  const { user: owner } = await ctx.newUser();
  const greece = await newPhoto(ctx, owner.id, 'Greece');
  const italy = await newPhoto(ctx, owner.id, 'Italy');
  const trashed = await newPhoto(ctx, owner.id, 'Spain', { deletedAt: new Date() });
  await tag(ctx, owner.id, 'Travel/Europe/Greece', [greece]);
  await tag(ctx, owner.id, 'Food', [italy]);
  await tag(ctx, owner.id, 'Gone/Away', [trashed]);
  await upsertTags(ctx.get(TagRepository), { userId: owner.id, tags: ['Unused'] });
  return { owner, travel: await idOf(ctx, owner.id, 'Travel'), europe: await idOf(ctx, owner.id, 'Travel/Europe') };
};

describe('the filter panel’s tag list (GET /search/suggestions/filters)', () => {
  it('names every level above a tag on a visible photo', async () => {
    const { ctx, suggestions } = setup();
    const { owner } = await seedOwner(ctx);

    const { tags } = await suggestions.getFilterSuggestions([owner.id], {});

    expect(values(tags)).toEqual(['Food', 'Travel', 'Travel/Europe', 'Travel/Europe/Greece']);
  });

  it('leaves out a tag no visible photo carries, and the levels above one', async () => {
    const { ctx, suggestions } = setup();
    const { owner } = await seedOwner(ctx);

    const { tags } = await suggestions.getFilterSuggestions([owner.id], {});

    expect(values(tags)).not.toContain('Unused');
    expect(values(tags)).not.toContain('Gone');
    expect(values(tags)).not.toContain('Gone/Away');
  });

  it('lists a level once although several photos carry tags below it', async () => {
    const { ctx, suggestions } = setup();
    const { user: owner } = await ctx.newUser();
    await tag(ctx, owner.id, 'Travel/Rome', [await newPhoto(ctx, owner.id, 'Italy')]);
    await tag(ctx, owner.id, 'Travel/Paris', [await newPhoto(ctx, owner.id, 'France')]);

    const { tags } = await suggestions.getFilterSuggestions([owner.id], {});

    expect(values(tags)).toEqual(['Travel', 'Travel/Paris', 'Travel/Rome']);
  });

  it('keeps listing every tag while a parent is picked, as with any picked tag', async () => {
    const { ctx, suggestions } = setup();
    const { owner, travel } = await seedOwner(ctx);

    const { tags } = await suggestions.getFilterSuggestions([owner.id], { tagIds: [travel] });

    expect(values(tags)).toEqual(['Food', 'Travel', 'Travel/Europe', 'Travel/Europe/Greece']);
  });

  it('narrows the other lists by the picked parent’s whole branch', async () => {
    const { ctx, suggestions } = setup();
    const { owner, travel, europe } = await seedOwner(ctx);

    const byTravel = await suggestions.getFilterSuggestions([owner.id], { tagIds: [travel] });
    const byEurope = await suggestions.getFilterSuggestions([owner.id], { tagIds: [europe] });
    expect(byTravel.countries).toEqual(['Greece']);
    expect(byEurope.countries).toEqual(['Greece']);
  });

  it('narrows the standalone suggestion lists by the branch too', async () => {
    const { ctx, suggestions } = setup();
    const { owner, travel } = await seedOwner(ctx);

    expect(await suggestions.getCountries([owner.id], { tagIds: [travel] })).toEqual(['Greece']);
  });
});

// The owner shares a photo tagged `Travel/Brooklyn` in a space and keeps one tagged `Private/Letters` to themselves.
const seedSpace = async (ctx: Ctx) => {
  const { user: owner } = await ctx.newUser();
  const { user: member } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Viewer });

  const shared = await newPhoto(ctx, owner.id, 'United States');
  const kept = await newPhoto(ctx, owner.id, 'Germany');
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: shared });
  await tag(ctx, owner.id, 'Travel/Brooklyn', [shared]);
  await tag(ctx, owner.id, 'Private/Letters', [kept]);

  return { member, spaceId: space.id, travel: await idOf(ctx, owner.id, 'Travel') };
};

describe('a space member', () => {
  it('sees the levels above the owner’s tag on a shared photo, and nothing of the photos not shared', async () => {
    const { ctx, suggestions } = setup();
    const { member, spaceId } = await seedSpace(ctx);

    const { tags } = await suggestions.getFilterSuggestions([member.id], { spaceId });

    expect(values(tags)).toEqual(['Travel', 'Travel/Brooklyn']);
  });

  it('narrows the space’s lists by the owner’s parent tag', async () => {
    const { ctx, suggestions } = setup();
    const { member, spaceId, travel } = await seedSpace(ctx);

    const { countries } = await suggestions.getFilterSuggestions([member.id], { spaceId, tagIds: [travel] });

    expect(countries).toEqual(['United States']);
  });
});

describe('the filter panel during a smart search (POST /search/smart/facets)', () => {
  it('names every level above a tag on a found photo', async () => {
    const { ctx, facets } = setup();
    const { owner } = await seedOwner(ctx);

    const { tags } = await facets.getSmartSearchFacets({ embedding, userIds: [owner.id], maxDistance: 0.01 });

    expect(values(tags)).toEqual(['Food', 'Travel', 'Travel/Europe', 'Travel/Europe/Greece']);
  });

  it('narrows the other lists by the picked parent’s whole branch', async () => {
    const { ctx, facets } = setup();
    const { owner, travel } = await seedOwner(ctx);

    const { countries } = await facets.getSmartSearchFacets({
      embedding,
      userIds: [owner.id],
      maxDistance: 0.01,
      tagIds: [travel],
    });

    expect(countries).toEqual(['Greece']);
  });
});
