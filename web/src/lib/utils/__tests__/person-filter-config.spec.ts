import { createFilterState } from '#lib/components/filter-panel/filter-panel.ts';
import { buildPersonFilterConfig } from '#lib/utils/person-filter-config.ts';
import {
  AssetVisibility,
  SearchOptionsDimension,
  Type,
  getFilterSuggestions,
  getSearchOptions,
  getSearchSuggestions,
} from '@immich/sdk';
import { beforeEach, describe, expect, it, vi } from 'vitest';

vi.mock('@immich/sdk', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@immich/sdk')>()),
  getFilterSuggestions: vi.fn(),
  getSearchOptions: vi.fn(),
  getSearchSuggestions: vi.fn(),
}));

const person = (id: string, name: string, isSelected = false) => ({
  isSelected,
  id,
  filterId: `person:${id}`,
  name,
  primaryProfile: { type: Type.UserPerson, id },
});

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(getSearchSuggestions).mockResolvedValue(['Berlin']);
  vi.mocked(getFilterSuggestions).mockResolvedValue({
    countries: ['Germany'],
    cameraMakes: [],
    tags: [],
    people: [{ id: 'stranger', name: 'Never in a photo with Alice' }],
    ratings: [],
    mediaTypes: [],
    hasUnnamedPeople: true,
    hasFavorites: false,
    hasAssetsInAlbum: false,
    hasAssetsNotInAlbum: false,
  } as never);
  vi.mocked(getSearchOptions).mockResolvedValue({
    people: [person('alice', 'Alice'), person('bob', 'Bob'), person('unnamed', '')],
  } as never);
});

describe('buildPersonFilterConfig', () => {
  const config = () => buildPersonFilterConfig({ personId: 'person:alice' });

  it('offers only named people who share a photo with the page person', async () => {
    const result = await config().suggestionsProvider!(createFilterState());

    expect(result.people).toEqual([
      { id: 'person:bob', name: 'Bob', thumbnailUrl: expect.stringContaining('/people/bob/thumbnail') },
    ]);
    expect(result.hasUnnamedPeople).toBe(false);
    expect(result.countries).toEqual(['Germany']);
  });

  it.each([
    ['a bare id on the page, a token in the list', 'alice', person('alice', 'Alice', true)],
    [
      'the profile a space has of them',
      'person:alice',
      { ...person('alice', 'Alice', true), filterId: 'space-person:alice-in-space' },
    ],
  ])('leaves the page person out when the list names them differently: %s', async (_, personId, alice) => {
    vi.mocked(getSearchOptions).mockResolvedValue({ people: [alice, person('bob', 'Bob', true)] } as never);

    const result = await buildPersonFilterConfig({ personId }).suggestionsProvider!({
      ...createFilterState(),
      personIds: ['person:bob'],
    });

    expect(result.people.map(({ name }) => name)).toEqual(['Bob']);
  });

  it('narrows every list to the page person and the active filters', async () => {
    await config().suggestionsProvider!({ ...createFilterState(), personIds: ['person:bob'], rating: 4 });

    const personIds = ['person:alice', 'person:bob'];
    expect(getFilterSuggestions).toHaveBeenCalledWith(expect.objectContaining({ personIds, rating: 4 }));
    expect(getSearchOptions).toHaveBeenCalledWith({
      searchOptionsRequestDto: expect.objectContaining({
        personIds,
        rating: 4,
        withSharedSpaces: true,
        withPartners: true,
        visibility: AssetVisibility.Timeline,
        dimensions: [SearchOptionsDimension.People],
      }),
    });
  });

  it('keeps the page person in the baseline, without the filters', async () => {
    const baseline = await config().baselineProvider!();

    expect(baseline?.people.map(({ id }) => id)).toEqual(['person:bob']);
    expect(getFilterSuggestions).toHaveBeenCalledWith(expect.objectContaining({ personIds: ['person:alice'] }));
  });

  it('asks for cities and camera models among the page person photos', async () => {
    await config().providers!.cities!('Germany', { personIds: ['person:bob'] });
    await config().providers!.cameraModels!('Sony');

    expect(getSearchSuggestions).toHaveBeenNthCalledWith(
      1,
      expect.objectContaining({ country: 'Germany', personIds: ['person:alice', 'person:bob'] }),
    );
    expect(getSearchSuggestions).toHaveBeenNthCalledWith(
      2,
      expect.objectContaining({ make: 'Sony', personIds: ['person:alice'] }),
    );
  });

  it('stays inside the space, where people are keyed by their space id', async () => {
    await buildPersonFilterConfig({ personId: 'alice', spaceId: 'space-1' }).suggestionsProvider!(createFilterState());

    const { searchOptionsRequestDto } = vi.mocked(getSearchOptions).mock.calls[0][0];
    expect(searchOptionsRequestDto).toMatchObject({ spaceId: 'space-1', spacePersonIds: ['alice'] });
    expect(searchOptionsRequestDto).not.toHaveProperty('personIds');
    expect(searchOptionsRequestDto).not.toHaveProperty('withSharedSpaces');
  });
});
