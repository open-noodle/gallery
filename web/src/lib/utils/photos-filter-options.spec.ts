import { createFilterState } from '#lib/components/filter-panel/filter-panel.ts';
import { buildPhotosTimelineOptions } from '#lib/utils/photos-filter-options.ts';
import { describe, expect, it } from 'vitest';

const MY_USER_ID = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa';

describe('photos timeline options — favorites compose with cross-user scopes (#763 slice 4)', () => {
  it('an active favorite filter no longer suppresses partner/space scope', () => {
    const options = buildPhotosTimelineOptions({ ...createFilterState(), isFavorite: true }, MY_USER_ID);
    expect(options.isFavorite).toBe(true);
    expect(options.withSharedSpaces).toBe(true);
    expect(options.withPartners).toBe(true);
  });

  it('isFavorite: false also keeps both scopes (the old mirror keyed on undefined)', () => {
    const options = buildPhotosTimelineOptions({ ...createFilterState(), isFavorite: false }, MY_USER_ID);
    expect(options.isFavorite).toBe(false);
    expect(options.withSharedSpaces).toBe(true);
    expect(options.withPartners).toBe(true);
  });

  it('no favorite filter: scopes unchanged (regression)', () => {
    const options = buildPhotosTimelineOptions(createFilterState(), MY_USER_ID);
    expect(options.isFavorite).toBeUndefined();
    expect(options.withSharedSpaces).toBe(true);
    expect(options.withPartners).toBe(true);
  });

  it('sends withSharedFavorites only with the Shared favorites value', () => {
    const shared = buildPhotosTimelineOptions(
      { ...createFilterState(), isFavorite: true, sharedFavorites: true },
      MY_USER_ID,
    );
    expect(shared).toMatchObject({ isFavorite: true, withSharedFavorites: true, withSharedSpaces: true });
    const mine = buildPhotosTimelineOptions({ ...createFilterState(), isFavorite: true }, MY_USER_ID);
    expect(mine.withSharedFavorites).toBeUndefined();
    // A stale flag without the Favorites filter means nothing and is not sent.
    const stale = buildPhotosTimelineOptions({ ...createFilterState(), sharedFavorites: true }, MY_USER_ID);
    expect(stale.withSharedFavorites).toBeUndefined();
  });
});
