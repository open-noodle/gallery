import FilterPanel from '#lib/components/filter-panel/filter-panel.svelte';
import { createFilterState, type FilterPanelConfig } from '#lib/components/filter-panel/filter-panel.ts';
import { render } from 'vitest-browser-svelte';

// The panel's lists and counts describe the photos on screen, which "Shared favorites" widens.
it('asks for its lists with "Shared favorites", and again when that is turned off', async () => {
  const suggestionsProvider = vi.fn().mockResolvedValue({
    countries: [],
    cameraMakes: [],
    tags: [],
    people: [],
    ratings: [],
    mediaTypes: [],
    hasUnnamedPeople: false,
    hasFavorites: true,
    hasSharedFavorites: true,
  });
  const config: FilterPanelConfig = { sections: ['people', 'favorites'], suggestionsProvider };
  const filters = { ...createFilterState(), isFavorite: true, sharedFavorites: true };

  const { rerender } = await render(FilterPanel, { config, timeBuckets: [], filters });
  await vi.waitFor(() =>
    expect(suggestionsProvider).toHaveBeenCalledWith(
      expect.objectContaining({ isFavorite: true, sharedFavorites: true }),
    ),
  );

  await rerender({ filters: { ...filters, sharedFavorites: undefined } });
  await vi.waitFor(() =>
    expect(suggestionsProvider).toHaveBeenLastCalledWith(
      expect.objectContaining({ isFavorite: true, sharedFavorites: undefined }),
    ),
  );
});
