import { PeopleSortBy, peopleViewSettings } from '#lib/gallery/stores/preferences.store.ts';
import { getPersistedPeopleSortParam, peopleSortToParam } from '#lib/utils/people-filter.ts';
import { PeopleListSortBy } from '@immich/sdk';

describe('peopleSortToParam', () => {
  it.each([
    [PeopleSortBy.PhotoCount, PeopleListSortBy.PhotoCount],
    [PeopleSortBy.Name, PeopleListSortBy.Name],
    // A corrupt stored value sorts the way the page shows it: Most photos, the default.
    ['garbage', PeopleListSortBy.PhotoCount],
    [undefined, PeopleListSortBy.PhotoCount],
  ])('maps %s to %s', (sortBy, expected) => {
    expect(peopleSortToParam(sortBy)).toBe(expected);
  });
});

describe('getPersistedPeopleSortParam', () => {
  it('reads the persisted sort, for the first page the load function requests', () => {
    peopleViewSettings.set({ sortBy: PeopleSortBy.Name });
    expect(getPersistedPeopleSortParam()).toBe(PeopleListSortBy.Name);

    peopleViewSettings.set({ sortBy: PeopleSortBy.PhotoCount });
    expect(getPersistedPeopleSortParam()).toBe(PeopleListSortBy.PhotoCount);
  });
});
