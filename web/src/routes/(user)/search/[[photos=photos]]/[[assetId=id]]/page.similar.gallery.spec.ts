import { saveFilterCollapsed } from '#lib/components/filter-panel/filter-panel.ts';
import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
import { Route } from '#lib/route.ts';
import type { SearchTerms } from '#lib/services/search.service.ts';
import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import type { MockRouter } from '#test/unit/mocks/router.ts';
import { AssetAspectClass, AssetTypeEnum, AssetVisibility, type SearchOptionsResponseDto } from '@immich/sdk';
import { afterEach, beforeEach, describe, expect, vi } from 'vitest';
import { page } from 'vitest/browser';
import Page from './+page.svelte';
import { load } from './+page.ts';

// These pages expect the filter panel beside the photos, as on a computer: the test browser is phone-wide (414 px).
beforeEach(async () => {
  await page.viewport(1280, 900);
});

const queryAssetId = '11111111-1111-4111-8111-111111111111';
const ada = 'person:22222222-2222-4222-8222-222222222222';
const options: SearchOptionsResponseDto = {
  availability: {
    hasAssets: true,
    hasPeople: true,
    hasTags: false,
    hasPlaces: true,
    hasCameras: true,
    hasRatings: true,
    hasImages: true,
    hasVideos: true,
    hasFavorites: true,
    hasAssetsInAlbum: true,
    hasAssetsNotInAlbum: true,
  },
  people: [{ id: ada, filterId: ada, name: 'Ada', count: 2, isSelected: false }],
  hasUnnamedPeople: false,
  tags: [],
  countries: [{ country: 'Japan', count: 2, cities: [{ city: 'Kyoto', count: 2 }] }],
  cameraMakes: [{ make: 'Canon', count: 2, models: [{ model: 'R5', count: 2 }] }],
  ratings: [{ rating: 4, count: 1 }],
  mediaTypes: [
    { type: AssetTypeEnum.Image, count: 2 },
    { type: AssetTypeEnum.Video, count: 1 },
  ],
  aspectClasses: [
    { aspectClass: AssetAspectClass.Landscape, count: 1 },
    { aspectClass: AssetAspectClass.Portrait, count: 1 },
  ],
  timeBuckets: [{ timeBucket: '2024-06-01', count: 2 }],
  total: 2,
};
const defaults = { visibility: AssetVisibility.Timeline, withSharedSpaces: true };

const toolbar = page.getByTestId('filter-toolbar-root');
const urlTerms = (router: MockRouter) => JSON.parse(router.url.searchParams.get('query') ?? '{}') as SearchTerms;

describe('similar photos', () => {
  beforeEach(() => saveFilterCollapsed(false));
  afterEach(() => assetMultiSelectManager.clear());

  test.beforeEach(({ api, data }) => {
    data.userConfig.machineLearning.enabled = true;
    data.addAssets(factory.asset());
    api.on({ getSearchOptions: () => ({ json: options }) });
  });

  test('names the search instead of showing the asset id', async ({ router, render, settle }) => {
    await router.goto(Route.search({ queryAssetId }));
    await render(Page, load);
    await settle();

    await expect.element(page.getByText('similar_photos', { exact: true })).toBeInTheDocument();
    await expect.element(page.getByText('query_asset_id')).not.toBeInTheDocument();
    expect(document.body.textContent).not.toContain(queryAssetId);
  });

  test('the source photo is a chip of the toolbar, next to the grouping control, with no filter on', async ({
    router,
    render,
    settle,
  }) => {
    await router.goto(Route.search({ queryAssetId }));
    await render(Page, load);
    await settle();

    await expect.element(toolbar.getByTestId('pinned-chip')).toHaveTextContent('similar_photos');
    await expect.element(toolbar.getByTestId('timeline-desktop-grouping-control')).toBeInTheDocument();
    expect(page.getByTestId('pinned-chip').all()).toHaveLength(1);
    expect(page.getByTestId('pinned-chip-close').all()).toHaveLength(1);
    expect(page.getByTestId('clear-all-btn').query()).toBeNull();
  });

  test('a panel filter goes to the URL, the results, the options and one chip in the toolbar', async ({
    router,
    render,
    settle,
    api,
  }) => {
    await router.goto(Route.search({ queryAssetId }));
    await render(Page, load);
    await settle();

    await page.getByTestId('media-type-image').click();
    await expect.poll(() => router.url.searchParams.get('type')).toBe('image');
    await settle();
    expect(urlTerms(router)).toEqual({ queryAssetId });

    const filtered = { body: expect.objectContaining({ ...defaults, queryAssetId, type: AssetTypeEnum.Image }) };
    expect(api.searchSmart).toHaveBeenCalledWith(filtered);
    expect(api.getSearchOptions).toHaveBeenCalledWith(filtered);
    await expect.element(toolbar.getByTestId('active-chip')).toHaveTextContent('photos_only');
    expect(page.getByTestId('active-chip').all()).toHaveLength(1);
    expect(document.querySelector('#search-chips')).toBeNull();

    await page.getByTestId('media-type-all').click();
    await expect.poll(() => router.url.searchParams.has('type')).toBe(false);
  });

  test('the Text and Aspect ratio sections filter the results', async ({ router, render, settle, api }) => {
    await router.goto(Route.search({ queryAssetId }));
    await render(Page, load);
    await settle();

    await page.getByTestId('text-filter-description').fill('lake');
    await page.getByTestId('text-filter-filename').fill('IMG_');
    await page.getByTestId('text-filter-ocr').fill('menu');
    // The panel waits for the typing to stop.
    await vi.waitFor(() => expect(toolbar.getByTestId('active-chip').all()).toHaveLength(3));
    await page.getByTestId('aspect-landscape').click();
    await vi.waitFor(() => expect(toolbar.getByTestId('active-chip').all()).toHaveLength(4));
    await settle();

    const filtered = expect.objectContaining({
      queryAssetId,
      description: 'lake',
      originalFileName: 'IMG_',
      ocr: 'menu',
      aspectClasses: [AssetAspectClass.Landscape],
    });
    expect(api.searchSmart).toHaveBeenCalledWith({ body: filtered });
    expect(api.getSearchOptions).toHaveBeenCalledWith({ body: filtered });
  });

  test('the filter button and the grouping control share the toolbar', async ({ router, render, settle }) => {
    await router.goto(Route.search({ queryAssetId }));
    await render(Page, load);
    await settle();

    await expect.element(toolbar.getByTestId('filter-toggle-btn')).not.toBeInTheDocument();
    await page.getByTestId('collapse-panel-btn').click();
    await expect.element(toolbar.getByTestId('filter-toggle-btn')).toBeInTheDocument();
    expect(page.getByTestId('timeline-desktop-grouping-control').all()).toHaveLength(1);

    await toolbar.getByTestId('timeline-grouping-year').click();
    await expect.element(page.getByTestId('gallery-viewer-representative-buckets')).toBeInTheDocument();

    await toolbar.getByTestId('filter-toggle-btn').click();
    await expect.element(toolbar.getByTestId('filter-toggle-btn')).not.toBeInTheDocument();
  });

  test('restores the panel and names people from a filtered URL', async ({ router, render, settle, api }) => {
    await router.goto(`${Route.search({ queryAssetId })}&people=${ada}&favorite=true`);
    await render(Page, load);
    await settle();

    expect(api.searchSmart).toHaveBeenCalledWith({
      body: expect.objectContaining({ queryAssetId, personIds: [ada], isFavorite: true }),
    });
    await expect.element(toolbar.getByText('Ada')).toBeInTheDocument();
    await expect.element(toolbar.getByTestId('result-count')).toBeInTheDocument();

    // Removing one chip keeps the source photo and the other filter.
    await toolbar.getByTestId('chip-close').first().click();
    await expect.poll(() => router.url.searchParams.has('people')).toBe(false);
    expect(router.url.searchParams.get('favorite')).toBe('true');
    expect(urlTerms(router)).toEqual({ queryAssetId });
  });

  test('lists cities from the options already loaded', async ({ router, render, settle, api }) => {
    await router.goto(Route.search({ queryAssetId }));
    await render(Page, load);
    await settle();
    await page.getByText('Japan').click();
    await expect.element(page.getByText('Kyoto')).toBeInTheDocument();
    expect(api.getSearchSuggestions).not.toHaveBeenCalled();
  });

  test('removing the similar chip keeps the filters as an ordinary search', async ({ router, render, settle, api }) => {
    await router.goto(`${Route.search({ queryAssetId })}&favorite=true`);
    await render(Page, load);
    await settle();

    await page.getByRole('button', { name: 'search_mode_remove_similar' }).click();
    await expect.poll(() => urlTerms(router)).toEqual({ isFavorite: true });
    await settle();

    expect(api.searchAssets).toHaveBeenCalledWith({ body: expect.objectContaining({ isFavorite: true }) });
    await expect.element(page.getByTestId('filter-panel-shell')).not.toBeInTheDocument();
  });

  test('offers to clear the filters when they leave nothing', async ({ router, render, settle, api }) => {
    api.on({
      searchSmart: () => ({
        json: {
          albums: { total: 0, count: 0, items: [], facets: [] },
          assets: { total: 0, count: 0, items: [], facets: [], nextPage: null, nextCursor: null },
        },
      }),
    });
    await router.goto(`${Route.search({ queryAssetId })}&rating=4`);
    await render(Page, load);
    await settle();

    await expect.element(page.getByTestId('pinned-chip')).toBeInTheDocument();
    await expect.element(page.getByTestId('empty-state-message')).toBeInTheDocument();
    await expect.element(page.getByText('space_album_no_photos_match_filters')).toBeInTheDocument();
    await expect.element(page.getByText('filtered_empty_clear_hint')).toBeInTheDocument();
    await page.getByRole('button', { name: 'timeline_empty_clear_filters' }).click();
    await expect.poll(() => router.url.searchParams.has('rating')).toBe(false);
    await settle();
    await expect.element(page.getByText('no_results')).toBeInTheDocument();
    await expect.element(page.getByTestId('empty-state-message')).toBeInTheDocument();
    await expect.element(page.getByRole('button', { name: 'timeline_empty_clear_filters' })).not.toBeInTheDocument();
  });

  for (const [name, terms, enabled] of [
    ['while smart search is off', { queryAssetId }, false],
    ['on a link with other search terms', { queryAssetId, rating: 4 }, true],
  ] as const) {
    test(`keeps the search page's own layout ${name}`, async ({ router, render, settle, api, data }) => {
      data.userConfig.machineLearning.enabled = enabled;
      await router.goto(Route.search(terms));
      await render(Page, load);
      await settle();

      await expect.element(page.getByText('similar_photos', { exact: true })).toBeInTheDocument();
      await expect.element(page.getByTestId('filter-panel-shell')).not.toBeInTheDocument();
      expect(api.getSearchOptions).not.toHaveBeenCalled();
    });
  }

  for (const terms of [{ query: 'beach' }, { originalFileName: 'IMG' }, { type: AssetTypeEnum.Image }]) {
    test(`an ordinary search is unchanged: ${JSON.stringify(terms)}`, async ({ router, render, settle, api }) => {
      await router.goto(Route.search(terms));
      await render(Page, load);
      await settle();

      expect(api.getSearchOptions).not.toHaveBeenCalled();
      await expect.element(page.getByTestId('filter-panel-shell')).not.toBeInTheDocument();
      await expect.element(page.getByTestId('similar-photos-chip')).not.toBeInTheDocument();
      await expect.element(page.getByTestId('filter-toggle-btn')).not.toBeInTheDocument();
      expect(document.querySelector('#search-chips')!.textContent).toContain(Object.values(terms)[0]);
    });
  }
});
