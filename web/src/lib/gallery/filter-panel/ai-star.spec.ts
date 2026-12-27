import FilterPanel from '#lib/components/filter-panel/filter-panel.svelte';
import { createFilterState, type FilterSuggestionsResponse } from '#lib/components/filter-panel/filter-panel.ts';
import AiStarBadge from '#lib/gallery/ai-star/AiStarBadge.svelte';
import { describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import AiStarFilter from './ai-star-filter.svelte';
import { applyAiStar, decodeAiStarParam, encodeAiStarParam } from './ai-star.ts';

describe('the AI star filter', () => {
  it('goes to the request and the address, and back', () => {
    const request: Record<string, unknown> = {};
    applyAiStar(request, undefined);
    expect(request).toEqual({});
    applyAiStar(request, true);
    expect(request).toEqual({ isAiStarred: true });

    const url = new URL('https://gallery.test/photos');
    expect(decodeAiStarParam(url)).toBeUndefined();
    encodeAiStarParam(url.searchParams, true);
    expect(decodeAiStarParam(url)).toBe(true);
  });

  it.each([
    { available: true, selected: false, shown: true },
    { available: false, selected: true, shown: true },
    { available: false, selected: false, shown: false },
    { available: undefined, selected: false, shown: false },
  ])('is offered ($shown) when available is $available and selected $selected', async ({ shown, ...props }) => {
    const screen = await render(AiStarFilter, { ...props, onChange: vi.fn() });
    expect(screen.getByRole('button', { pressed: props.selected }).elements()).toHaveLength(shown ? 1 : 0);
  });

  it('narrows the panel’s other filters', async () => {
    const suggestions: FilterSuggestionsResponse = {
      countries: [],
      cameraMakes: [],
      tags: [],
      people: [],
      ratings: [],
      mediaTypes: [],
      hasUnnamedPeople: false,
      hasFavorites: false,
      hasAssetsInAlbum: false,
      hasAssetsNotInAlbum: false,
      hasAiStars: true,
    };
    const suggestionsProvider = vi.fn().mockResolvedValue(suggestions);
    const onFiltersChange = vi.fn();
    const screen = await render(FilterPanel, {
      config: { sections: ['favorites'], suggestionsProvider },
      timeBuckets: [{ timeBucket: '2024-01-01', count: 1 }],
      filters: createFilterState(),
      onFiltersChange,
      storageKey: 'ai-star-spec',
    });

    await screen.getByTestId('ai-star-filter').click();

    expect(onFiltersChange).toHaveBeenLastCalledWith(expect.objectContaining({ isAiStarred: true }));
    await expect
      .poll(() => suggestionsProvider.mock.lastCall?.[0])
      .toEqual(expect.objectContaining({ isAiStarred: true }));
  });
});

describe('the AI star badge', () => {
  it('shows only on a starred photo, beside the heart and not instead of it', async () => {
    const screen = await render(AiStarBadge, { asset: { isAiStarred: false } });
    await expect.element(screen.getByTestId('ai-star-icon')).not.toBeInTheDocument();

    await screen.rerender({ asset: { isAiStarred: true }, shifted: true });
    await expect.element(screen.getByTestId('ai-star-icon')).toBeInTheDocument();
    expect(screen.container.querySelector('.inset-s-10')).not.toBeNull();

    await screen.rerender({ asset: { isAiStarred: true }, labelled: true });
    await expect.element(screen.getByTestId('ai-star-label')).toBeInTheDocument();
  });
});
