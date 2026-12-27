import { clearFilters, createFilterState, getActiveFilterCount } from '#lib/components/filter-panel/filter-panel.ts';
import AddedByFilter from '#lib/gallery/filter-panel/added-by-filter.svelte';
import { libraryPeopleManager } from '#lib/gallery/library-logins/library-people-manager.svelte.ts';
import { handleRemoveFilter } from '#lib/utils/filter-remove.ts';
import { decodeFilterParams, encodeFilterParams } from '#lib/utils/filter-url.ts';
import { buildPhotosTimelineOptions } from '#lib/utils/photos-filter-options.ts';
import { test } from '#test/unit/fixtures.ts';
import { UserAvatarColor, type UserResponseDto } from '@immich/sdk';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';

const ownerId = '11111111-1111-4111-8111-111111111111';
const loginId = '22222222-2222-4222-8222-222222222222';
const user = (id: string, name: string): UserResponseDto => ({
  id,
  name,
  email: `${name}@example.com`,
  avatarColor: UserAvatarColor.Primary,
  profileChangedAt: '',
  profileImagePath: '',
});
const people = [user(ownerId, 'Alex'), user(loginId, 'Sam')];

describe('library logins', () => {
  test('offers the people of the library, and nothing when only its owner works in it', async ({ api }) => {
    const onChange = vi.fn();
    api.on({ getLibraryPeople: () => ({ json: { ownerId, loginId: ownerId, people: [] } }) });
    await libraryPeopleManager.load();
    await render(AddedByFilter, { onChange });
    await expect.element(page.getByTestId('added-by-filter')).not.toBeInTheDocument();
    expect(libraryPeopleManager.isLogin).toBe(false);

    api.on({ getLibraryPeople: () => ({ json: { ownerId, loginId, people } }) });
    await libraryPeopleManager.load();
    await page.getByRole('button', { name: 'Sam' }).click();
    expect(onChange).toHaveBeenCalledWith(loginId);
    expect(libraryPeopleManager.isLogin).toBe(true);
  });

  test('shows nothing against a server that does not know them', async ({ api }) => {
    api.on({ getLibraryPeople: () => ({ status: 404, json: { message: 'Not found' } }) });
    await libraryPeopleManager.load();
    expect(libraryPeopleManager.people).toEqual([]);
    expect(libraryPeopleManager.isLogin).toBe(false);
  });

  test('counts, sends, links and clears the filter', () => {
    const filters = { ...createFilterState(), addedById: loginId };
    expect(getActiveFilterCount(filters)).toBe(1);
    expect(buildPhotosTimelineOptions(filters, ownerId)).toMatchObject({ addedById: loginId });

    const url = new URL('http://localhost/photos');
    encodeFilterParams(url.searchParams, filters);
    expect(decodeFilterParams(url).addedById).toBe(loginId);
    expect(decodeFilterParams(new URL('http://localhost/photos?addedBy=nobody')).addedById).toBeUndefined();

    expect(handleRemoveFilter(filters, 'addedBy').addedById).toBeUndefined();
    expect(clearFilters(filters).addedById).toBeUndefined();
  });
});
