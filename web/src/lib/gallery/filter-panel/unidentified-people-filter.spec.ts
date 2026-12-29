import FilterPanel from '#lib/components/filter-panel/filter-panel.svelte';
import { createFilterState, type FilterSuggestionsResponse } from '#lib/components/filter-panel/filter-panel.ts';
import { describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import UnidentifiedPeopleFilter from './unidentified-people-filter.svelte';

describe('UnidentifiedPeopleFilter', () => {
  it('is a toggle button that says whether it is on', async () => {
    const onChange = vi.fn();
    const screen = await render(UnidentifiedPeopleFilter, { selected: false, available: true, onChange });
    const button = screen.getByRole('button', { pressed: false });

    await button.click();
    expect(onChange).toHaveBeenLastCalledWith(true);

    await screen.rerender({ selected: true, available: true, onChange });
    await screen.getByRole('button', { pressed: true }).click();
    expect(onChange).toHaveBeenLastCalledWith(undefined);
  });

  it.each([
    { name: 'nobody is unidentified', available: false },
    { name: 'the server does not know the filter', available: undefined },
  ])('is not offered when $name', async ({ available }) => {
    const screen = await render(UnidentifiedPeopleFilter, { selected: false, available, onChange: vi.fn() });
    await expect.element(screen.getByRole('button')).not.toBeInTheDocument();
  });

  it('stays while it is on, so it can be turned off', async () => {
    const screen = await render(UnidentifiedPeopleFilter, { selected: true, available: false, onChange: vi.fn() });
    await expect.element(screen.getByRole('button', { pressed: true })).toBeInTheDocument();
  });
});

describe('the People section of the filter panel', () => {
  it('offers it above the people, and asks for the suggestions of the narrowed set', async () => {
    const suggestions: FilterSuggestionsResponse = {
      countries: [],
      cameraMakes: [],
      tags: [],
      people: [{ id: 'person:1', name: 'Ann' }],
      ratings: [],
      mediaTypes: [],
      hasUnnamedPeople: true,
      hasUnidentifiedPeople: true,
      hasFavorites: false,
      hasAssetsInAlbum: false,
      hasAssetsNotInAlbum: false,
    };
    const suggestionsProvider = vi.fn().mockResolvedValue(suggestions);
    const onFiltersChange = vi.fn();
    const screen = await render(FilterPanel, {
      config: { sections: ['people'], suggestionsProvider },
      timeBuckets: [{ timeBucket: '2024-01-01', count: 1 }],
      filters: createFilterState(),
      onFiltersChange,
      storageKey: 'unidentified-people-spec',
    });

    await screen.getByTestId('people-unidentified').click();

    expect(onFiltersChange).toHaveBeenLastCalledWith(expect.objectContaining({ hasUnidentifiedPeople: true }));
    await expect.element(screen.getByTestId('people-unidentified')).toHaveAttribute('aria-pressed', 'true');
    await expect
      .poll(() => suggestionsProvider.mock.lastCall?.[0])
      .toEqual(expect.objectContaining({ hasUnidentifiedPeople: true }));
    await expect.element(screen.getByTestId('people-item-person:1')).toBeInTheDocument();
  });
});
