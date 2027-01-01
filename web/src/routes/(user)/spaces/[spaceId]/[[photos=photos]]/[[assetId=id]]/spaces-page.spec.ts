import TestWrapper from '#lib/components/TestWrapper.svelte';
import type { FilterState } from '#lib/components/filter-panel/filter-panel.ts';
import { reactivePageMock as mockPage } from '#lib/gallery/__mocks__/reactive-page.mock.svelte.ts';
import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import { privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
import { spaceUiManager } from '#lib/managers/space-ui-manager.svelte.ts';
import type { TimelineAsset } from '#lib/managers/timeline-manager/types.ts';
import { lang } from '#lib/stores/preferences.store.ts';
import { buildSpaceTimelineOptions } from '#lib/utils/space-filter-options.ts';
import { storeTypedSearchNames } from '#lib/utils/typed-search/typed-search-name-cache.ts';
import {
  AssetTypeEnum,
  AssetVisibility,
  SharedSpaceRole,
  type SharedSpaceMemberResponseDto,
  type SharedSpaceResponseDto,
} from '@immich/sdk';
import { tick, type Component } from 'svelte';
import { SvelteURL } from 'svelte/reactivity';
import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import SpacesPage from './+page.svelte';

const OVER_SPACE_ASSET_LIMIT = 50_001;

const {
  gotoMock,
  invalidateAllMock,
  mockAssetMultiSelectManager,
  mockAuthManager,
  mockEventManager,
  mockRegisterSelectionContext,
  mockRegisterSpaceContext,
  mockRegisterSearchablePageFilters,
  mockOpenSearchPalette,
} = vi.hoisted(() => ({
  gotoMock: vi.fn().mockResolvedValue(undefined),
  invalidateAllMock: vi.fn().mockResolvedValue(undefined),
  mockAssetMultiSelectManager: {
    selectionActive: false,
    assets: [] as TimelineAsset[],
    clear: vi.fn(),
    isAllUserOwned: true,
  },
  mockAuthManager: {
    user: { id: 'user-1', isAdmin: false, name: 'Owner', email: 'owner@example.com' },
  },
  mockEventManager: {
    emit: vi.fn(),
    on: vi.fn(),
    off: vi.fn(),
  },
  mockRegisterSelectionContext: vi.fn(),
  mockRegisterSpaceContext: vi.fn(),
  mockRegisterSearchablePageFilters: vi.fn(() => vi.fn()),
  mockOpenSearchPalette: vi.fn(),
}));

vi.mock('$app/navigation', async () => ({
  ...(await import('#test/unit/mocks/app-navigation.ts')),
  goto: gotoMock,
  invalidateAll: invalidateAllMock,
}));
// The mock module and the spec import the SAME singleton, so assigning mockPage.url in a test is
// what the page's $effect sees. A plain vi.hoisted object registers no signal for a Svelte 5
// `$effect` reading `page.url.search` — without this reactive stand-in, a test that changes the URL
// after render (back/forward, or the `?at=` write from closing the asset viewer) would assert
// against a page that never re-hydrated, and would pass whether or not the bug is present.
vi.mock('$app/state', async () => {
  const { reactivePageMock } = await import('#lib/gallery/__mocks__/reactive-page.mock.svelte.ts');
  return { page: reactivePageMock, navigating: { to: null } };
});

vi.mock('@immich/ui', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@immich/ui')>();
  const { default: MockIconButton } = await import('./mock-icon-button.test-wrapper.svelte');
  return {
    ...actual,
    IconButton: MockIconButton,
    modalManager: {
      show: vi.fn(),
      showDialog: vi.fn(),
    },
    toastManager: {
      success: vi.fn(),
      error: vi.fn(),
    },
  };
});

vi.mock('#lib/components/layouts/UserPageLayout.svelte', async () => {
  const { default: MockComponent } = await import('#lib/components/spaces/mock-user-page-layout.test-wrapper.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/OnEvents.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/filter-panel/filter-panel.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/bindable-filter-panel.stub.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/filter-panel/active-filters-bar.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/active-filters-bar-actions.stub.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/filter-panel/search-sort-dropdown.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/filter-panel/sort-toggle.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/sort-toggle.stub.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/search/smart-search-results.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/smart-search-results.stub.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/shared-components/ControlAppBar.svelte', async () => {
  const { default: MockComponent } = await import('./mock-control-app-bar.test-wrapper.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/shared-components/context-menu/ButtonContextMenu.svelte', async () => {
  const { default: MockComponent } = await import('./mock-button-context-menu.test-wrapper.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/timeline/Timeline.svelte', async () => {
  const { default: MockComponent } = await import('./mock-timeline.test-wrapper.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/managers/asset-multi-select-manager.svelte.js', () => ({
  assetMultiSelectManager: mockAssetMultiSelectManager,
}));

vi.mock('#lib/managers/auth-manager.svelte.js', () => ({ authManager: mockAuthManager }));
vi.mock('#lib/managers/command-context-manager.svelte.js', () => ({
  registerSelectionContext: mockRegisterSelectionContext,
  registerSpaceContext: mockRegisterSpaceContext,
}));
vi.mock('#lib/managers/event-manager.svelte.js', () => ({ eventManager: mockEventManager }));
vi.mock('#lib/managers/global-search-manager.svelte.js', () => ({
  globalSearchManager: {
    registerSearchablePageFilters: mockRegisterSearchablePageFilters,
    open: mockOpenSearchPalette,
  },
}));

// Spied, not replaced by a factory: spreading importOriginal() here deadlocks the browser-mode module
// graph. Every export keeps its real implementation.
vi.mock('#lib/utils/space-filter-options.js', { spy: true });

// eslint-disable-next-line unicorn/no-unnecessary-parameters
function makeSpace(overrides: Partial<SharedSpaceResponseDto> = {}): SharedSpaceResponseDto {
  return {
    id: 'space-1',
    name: 'Test Space',
    createdById: 'user-1',
    createdAt: '2026-01-01T00:00:00.000Z',
    updatedAt: '2026-01-01T00:00:00.000Z',
    assetCount: 3,
    memberCount: 1,
    faceRecognitionEnabled: false,
    hasPets: false,
    petsEnabled: false,
    color: 'primary',
    recentAssetIds: [],
    recentAssetThumbhashes: [],
    members: [],
    thumbnailAssetId: null,
    thumbnailCropY: null,
    newAssetCount: 0,
    ...overrides,
  } as SharedSpaceResponseDto;
}

function makeMember(overrides: Partial<SharedSpaceMemberResponseDto> = {}): SharedSpaceMemberResponseDto {
  return {
    userId: 'user-1',
    email: 'owner@example.com',
    name: 'Owner',
    role: SharedSpaceRole.Owner,
    showInTimeline: true,
    sharePersonMetadata: true,
    joinedAt: '2026-01-01T00:00:00.000Z',
    contributionCount: 0,
    ...overrides,
  };
}

function makeTimelineAsset(overrides: Partial<TimelineAsset> = {}): TimelineAsset {
  return {
    id: 'asset-1',
    ownerId: 'user-1',
    ratio: 1,
    thumbhash: null,
    localDateTime: '2026-01-01T00:00:00.000Z',
    fileCreatedAt: '2026-01-01T00:00:00.000Z',
    visibility: AssetVisibility.Timeline,
    isFavorite: false,
    isTrashed: false,
    isVideo: false,
    isImage: true,
    stack: null,
    duration: null,
    projectionType: null,
    livePhotoVideoId: null,
    city: null,
    country: null,
    people: null,
    ...overrides,
  } as unknown as TimelineAsset;
}

function renderPage(overrides: { space?: SharedSpaceResponseDto; members?: SharedSpaceMemberResponseDto[] } = {}) {
  const props = {
    data: {
      space: overrides.space ?? makeSpace(),
      members: overrides.members ?? [makeMember()],
      meta: { title: 'Test Space' },
    },
  };

  return render(TestWrapper as Component<{ component: typeof SpacesPage; componentProps: typeof props }>, {
    component: SpacesPage,
    componentProps: props,
  });
}

// The ＋Add photos affordance now lives in the shell layout (not this page); it signals the page
// through the space-ui-manager intent, which the page consumes to enter select-assets mode.
async function enterSelectAssets() {
  spaceUiManager.requestAddPhotos();
  await expect.element(page.getByLabelText('add_to_space')).toBeInTheDocument();
}

describe('Spaces page search URL state', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    spaceUiManager.reset();
    gotoMock.mockResolvedValue(undefined);
    invalidateAllMock.mockResolvedValue(undefined);
    mockAssetMultiSelectManager.selectionActive = false;
    mockAssetMultiSelectManager.assets = [];
    mockPage.reset('https://gallery.test/spaces/space-1/photos', {
      routeId: '/(user)/spaces/[spaceId]/[[photos=photos]]/[[assetId=id]]',
      params: { spaceId: 'space-1' },
    });
    lang.set('de');
    mockRegisterSearchablePageFilters.mockReturnValue(vi.fn());
    sessionStorage.clear();
    vi.mocked(sdkMock.markSpaceViewed).mockResolvedValue(void 0 as never);
    sdkMock.addAssets.mockResolvedValue(void 0 as never);
    sdkMock.updateMemberPreferences.mockResolvedValue(makeMember({ sharePersonMetadata: false }));
    sdkMock.updateMemberTimeline.mockResolvedValue(makeMember({ showInTimeline: false }));
    sdkMock.getSpace.mockResolvedValue(makeSpace());
    sdkMock.getSpaceActivities.mockResolvedValue([]);
    sdkMock.getSpacePeople.mockResolvedValue([]);
    sdkMock.getFilterSuggestions.mockResolvedValue({
      people: [],
      countries: [],
      cameraMakes: [],
      tags: [],
      ratings: [],
      mediaTypes: [],
      hasUnnamedPeople: false,
      hasFavorites: false,
      hasAssetsInAlbum: false,
      hasAssetsNotInAlbum: false,
    });
    sdkMock.searchSmartFacets.mockResolvedValue({
      total: 7,
      timeBuckets: [{ timeBucket: '2024-03-01', count: 7 }],
      countries: ['Norway'],
      cities: ['Bergen'],
      cameraMakes: ['Fuji'],
      cameraModels: ['X-T5'],
      tags: [{ id: 'tag-1', value: 'Hike' }],
      people: [{ id: 'space-person-1', name: 'Ada' }],
      ratings: [5],
      mediaTypes: [AssetTypeEnum.Image],
      hasUnnamedPeople: false,
      hasFavorites: true,
      hasAssetsInAlbum: true,
      hasAssetsNotInAlbum: true,
    });
    sdkMock.getSearchSuggestions.mockResolvedValue([]);
  });

  // The new-photos count counts the unlocked owner's private photos, and the page keeps the Space it loaded.
  it('fetches the Space again when a lock or an unlock changes what it counts', async () => {
    await renderPage();
    sdkMock.getSpace.mockClear();

    privateMode.reloadViews();

    await expect.poll(() => sdkMock.getSpace.mock.calls).toEqual([[{ id: 'space-1' }]]);
  });

  it('renders search results from q without a local search input', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=beach');

    await renderPage();

    await expect.element(page.getByPlaceholder(/search/i)).not.toBeInTheDocument();
    await expect.element(page.getByTestId('sort-toggle')).not.toBeInTheDocument();
    await expect.element(page.getByTestId('smart-search-results')).toHaveAttribute('data-search-query', 'beach');
    await expect.element(page.getByTestId('smart-search-results')).toHaveAttribute('data-sort-order', 'relevance');
  });

  // #1028: on a phone the cover + tabs left search results a sliver of the screen, because only
  // the browse timeline reported its scroll offset — the results grid never did, so the shell's
  // collapse-on-scroll never fired while a search was on page.
  it('collapses the space cover once the search results are scrolled', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=beach');

    await renderPage();
    expect(spaceUiManager.coverCollapsed).toBe(false);

    await userEvent.click(page.getByTestId('search-results-scroll-down'));

    expect(spaceUiManager.coverCollapsed).toBe(true);
  });

  it('restores the space cover when the search results are scrolled back to the top', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=beach');

    await renderPage();
    await userEvent.click(page.getByTestId('search-results-scroll-down'));

    await userEvent.click(page.getByTestId('search-results-scroll-top'));

    expect(spaceUiManager.coverCollapsed).toBe(false);
  });

  // Committing or clearing a search swaps the timeline for the results grid and back. The
  // incoming surface always mounts scrolled to the top, so a collapse left over from the outgoing
  // one hides the cover with nothing scrolled under it.
  it('shows the cover again when clearing the search swaps back to the timeline', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=beach');
    await renderPage();
    await userEvent.click(page.getByTestId('search-results-scroll-down'));
    expect(spaceUiManager.coverCollapsed).toBe(true);

    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos');

    await vi.waitFor(() => expect(spaceUiManager.coverCollapsed).toBe(false));
  });

  it('hydrates an explicit search sort from the URL', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=beach&sort=asc');

    await renderPage();

    await expect.element(page.getByPlaceholder(/search/i)).not.toBeInTheDocument();
    await expect.element(page.getByTestId('sort-toggle')).not.toBeInTheDocument();
    await expect.element(page.getByTestId('smart-search-results')).toHaveAttribute('data-search-query', 'beach');
    await expect.element(page.getByTestId('smart-search-results')).toHaveAttribute('data-sort-order', 'asc');
  });

  it('hydrates typed filter URL params into the space FilterState', async () => {
    mockPage.url = new URL(
      'https://gallery.test/spaces/space-1/photos?q=beach&people=space-person-1&city=Berlin&type=video',
    );

    await renderPage({ space: makeSpace(), members: [makeMember()] });

    await expect.element(page.getByTestId('smart-search-results')).toHaveAttribute('data-search-query', 'beach');
    await expect
      .element(page.getByTestId('smart-search-results'))
      .toHaveAttribute('data-filter-person-ids', 'space-person-1');
    await expect.element(page.getByTestId('smart-search-results')).toHaveAttribute('data-filter-city', 'Berlin');
    await expect.element(page.getByTestId('smart-search-results')).toHaveAttribute('data-filter-media-type', 'video');
  });

  it('removes only the selected typed filter from the space URL', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=beach&people=person-1&city=Berlin');

    await renderPage({ space: makeSpace(), members: [makeMember()] });
    await userEvent.click(page.getByTestId('active-filters-remove-person'));

    expect(gotoMock).toHaveBeenCalledWith('/spaces/space-1/photos?q=beach&city=Berlin', {
      replace: true,
      reset: false,
    });
  });

  it('syncs the URL when a location typed filter is cleared from the space filter panel', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?city=New+York+City');

    await renderPage({ space: makeSpace(), members: [makeMember()] });
    await userEvent.click(page.getByTestId('filter-panel-clear-location'));

    expect(gotoMock).toHaveBeenCalledWith('/spaces/space-1/photos', {
      replace: true,
      reset: false,
    });
  });

  it('exposes favorites in the spaces filter panel', async () => {
    await renderPage();

    await expect
      .element(page.getByTestId('filter-panel-stub'))
      .toHaveAttribute(
        'data-sections',
        'timeline,people,location,camera,tags,rating,media,favorites,albums,aspect,text',
      );
  });

  it('hydrates has-no-album from the space URL into search results', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=beach&album=none');

    await renderPage();

    await expect.element(page.getByTestId('smart-search-results')).toHaveAttribute('data-filter-not-in-album', 'true');
  });

  it('hydrates has-album from the space URL into search results', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=beach&album=has');

    await renderPage();

    await expect.element(page.getByTestId('smart-search-results')).toHaveAttribute('data-filter-in-album', 'true');
  });

  it('registers current space filters for global sort changes', async () => {
    await renderPage();
    await vi.waitFor(() => expect(mockRegisterSearchablePageFilters).toHaveBeenCalledOnce());
    const calls = mockRegisterSearchablePageFilters.mock.calls as unknown as Array<[() => FilterState]>;
    const getFilters = calls[0][0];

    expect(getFilters().isFavorite).toBeUndefined();
    expect(getFilters().sortOrder).toBe('desc');
    await userEvent.click(page.getByTestId('select-favorites-filter'));

    await vi.waitFor(() => expect(getFilters()).toMatchObject({ isFavorite: true, sortOrder: 'desc' }));
  });

  it('passes typed search names into the space filter panel', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?people=person-cat&tags=tag-nature');
    storeTypedSearchNames('/spaces/space-1/photos?people=person-cat&tags=tag-nature', {
      personNames: new Map([['person-cat', 'cat']]),
      tagNames: new Map([['tag-nature', 'nature']]),
    });

    await renderPage();

    await expect
      .element(page.getByTestId('filter-panel-stub'))
      .toHaveAttribute('data-person-names', JSON.stringify([['person-cat', 'cat']]));
    await expect
      .element(page.getByTestId('filter-panel-stub'))
      .toHaveAttribute('data-tag-names', JSON.stringify([['tag-nature', 'nature']]));
  });

  it('narrows space search results and facets to favorites within the space when selected', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=beach');

    await renderPage();
    await vi.waitFor(() => expect(sdkMock.searchSmartFacets).toHaveBeenCalledTimes(1));
    await userEvent.click(page.getByTestId('select-favorites-filter'));

    await vi.waitFor(async () => {
      await expect.element(page.getByTestId('smart-search-results')).toHaveAttribute('data-is-favorite', 'true');
      await expect.element(page.getByTestId('smart-search-results')).toHaveAttribute('data-space-id', 'space-1');
      expect(sdkMock.searchSmartFacets).toHaveBeenCalledTimes(2);
    });
    expect(sdkMock.searchSmartFacets.mock.calls[1][0].smartSearchFacetsDto).toMatchObject({
      query: 'beach',
      isFavorite: true,
      spaceId: 'space-1',
    });
    expect(sdkMock.searchSmartFacets.mock.calls[1][0].smartSearchFacetsDto).not.toHaveProperty('withSharedSpaces');
  });

  it('narrows space suggestions and dependent providers to has-no-album when selected', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos');

    await renderPage();
    await userEvent.click(page.getByTestId('select-has-no-album-filter'));
    await userEvent.click(page.getByTestId('load-city-suggestions'));
    await userEvent.click(page.getByTestId('load-camera-model-suggestions'));

    await vi.waitFor(() => {
      expect(sdkMock.getFilterSuggestions).toHaveBeenCalledWith(
        expect.objectContaining({ spaceId: 'space-1', isNotInAlbum: true }),
      );
      expect(sdkMock.getSearchSuggestions).toHaveBeenCalledWith(
        expect.objectContaining({ country: 'Germany', spaceId: 'space-1', isNotInAlbum: true }),
      );
      expect(sdkMock.getSearchSuggestions).toHaveBeenCalledWith(
        expect.objectContaining({ make: 'Sony', spaceId: 'space-1', isNotInAlbum: true }),
      );
    });
  });

  it('narrows space suggestions and dependent providers to has-album when selected', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos');

    await renderPage();
    await userEvent.click(page.getByTestId('select-has-album-filter'));
    await userEvent.click(page.getByTestId('load-city-suggestions'));
    await userEvent.click(page.getByTestId('load-camera-model-suggestions'));

    await vi.waitFor(() => {
      expect(sdkMock.getFilterSuggestions).toHaveBeenCalledWith(
        expect.objectContaining({ spaceId: 'space-1', isInAlbum: true }),
      );
      expect(sdkMock.getSearchSuggestions).toHaveBeenCalledWith(
        expect.objectContaining({ country: 'Germany', spaceId: 'space-1', isInAlbum: true }),
      );
      expect(sdkMock.getSearchSuggestions).toHaveBeenCalledWith(
        expect.objectContaining({ make: 'Sony', spaceId: 'space-1', isInAlbum: true }),
      );
    });
  });

  it('narrows space suggestions by the state, lens and contributor from the URL', async () => {
    // Inside a Space the contributor narrowing is "assets uploaded by this member": it composes
    // inside the spaceId scope, so it can only shrink what the panel offers, never widen it.
    const ownerId = '44444444-4444-4444-8444-444444444444';
    mockPage.url = new URL(
      `https://gallery.test/spaces/space-1/photos?state=Bavaria&lens=RF24-105mm%20F4%20L%20IS%20USM&owner=${ownerId}`,
    );

    await renderPage();

    await vi.waitFor(() =>
      expect(sdkMock.getFilterSuggestions).toHaveBeenCalledWith(
        expect.objectContaining({
          spaceId: 'space-1',
          state: 'Bavaria',
          lensModel: 'RF24-105mm F4 L IS USM',
          ownerId,
        }),
      ),
    );
  });

  it('offers a browse-mode baseline computed with no filters, scoped to the space (#910)', async () => {
    await renderPage();
    await vi.waitFor(() => expect(sdkMock.getFilterSuggestions).toHaveBeenCalled());

    // The whole point: the baseline ignores whatever filters are active.
    await userEvent.click(page.getByTestId('select-favorites-filter'));
    await vi.waitFor(() =>
      expect(sdkMock.getFilterSuggestions).toHaveBeenCalledWith(expect.objectContaining({ isFavorite: true })),
    );
    sdkMock.getFilterSuggestions.mockClear();

    await userEvent.click(page.getByTestId('load-baseline'));

    await expect.element(page.getByTestId('filter-panel-stub')).not.toHaveAttribute('data-baseline', 'undefined');
    expect(sdkMock.getFilterSuggestions).toHaveBeenCalledWith({ spaceId: 'space-1' });
  });

  it('offers no baseline in query mode, and leaves the space facets alone (#910)', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=beach');

    await renderPage();
    await vi.waitFor(() => expect(sdkMock.searchSmartFacets).toHaveBeenCalledTimes(1));
    sdkMock.searchSmartFacets.mockClear();

    await userEvent.click(page.getByTestId('load-baseline'));

    await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-baseline', 'undefined');
    // Regression guard for spec §4.5: a baseline request here would abort the in-flight facet
    // fetch and then overwrite smartFacets, corrupting the timeline and the result count.
    expect(sdkMock.searchSmartFacets).not.toHaveBeenCalled();
  });

  it('remounts the filter panel on the browse-to-query transition, dropping the stale baseline (#910)', async () => {
    mockPage.url = new SvelteURL('https://gallery.test/spaces/space-1/photos');

    await renderPage();
    await vi.waitFor(() => expect(sdkMock.getFilterSuggestions).toHaveBeenCalled());
    await userEvent.click(page.getByTestId('load-baseline'));
    await expect.element(page.getByTestId('filter-panel-stub')).not.toHaveAttribute('data-baseline', 'not-loaded');

    // Commit a query without unmounting the page: the panel's {#key} must remount it so the
    // browse-mode baseline (cached on the stub for the component's lifetime) doesn't survive into
    // query mode, where §4.5 says the baseline provider must return undefined.
    mockPage.url.search = '?q=beach';

    await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-baseline', 'not-loaded');
  });

  it('fetches smart facets with spaceId for committed space search', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=beach');

    await renderPage();

    await vi.waitFor(() => {
      expect(sdkMock.searchSmartFacets).toHaveBeenCalledWith(
        {
          smartSearchFacetsDto: expect.objectContaining({
            query: 'beach',
            language: 'de',
            spaceId: 'space-1',
          }),
        },
        expect.objectContaining({ signal: expect.any(Object) }),
      );
    });
    await expect.element(page.getByTestId('smart-search-results')).toHaveAttribute('data-total', '7');
    await expect.element(page.getByTestId('smart-search-results')).toHaveAttribute('data-language', 'de');
  });

  it('does not include withSharedSpaces or order in the space facets payload', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=beach&sort=asc');

    await renderPage();

    await vi.waitFor(() => expect(sdkMock.searchSmartFacets).toHaveBeenCalled());
    const dto = sdkMock.searchSmartFacets.mock.calls[0][0].smartSearchFacetsDto;
    expect(dto).not.toHaveProperty('withSharedSpaces');
    expect(dto).not.toHaveProperty('order');
  });

  it('does not fetch smart facets when the committed space query is whitespace only', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=%20%20');

    await renderPage();

    await expect.element(page.getByTestId('smart-search-results')).not.toBeInTheDocument();
    expect(sdkMock.searchSmartFacets).not.toHaveBeenCalled();
    await vi.waitFor(() => expect(sdkMock.getFilterSuggestions).toHaveBeenCalled());
  });

  it('does not refetch space smart facets for sort-only filter changes', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=beach');

    await renderPage();
    await vi.waitFor(() => expect(sdkMock.searchSmartFacets).toHaveBeenCalledTimes(1));

    await userEvent.click(page.getByTestId('filter-panel-set-sort-asc'));

    await expect.element(page.getByTestId('smart-search-results')).toHaveAttribute('data-sort-order', 'asc');
    expect(sdkMock.searchSmartFacets).toHaveBeenCalledTimes(1);
  });

  it('uses smart facet timeBuckets in space search mode', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=beach');

    await renderPage();

    await expect
      .element(page.getByTestId('filter-panel-stub'))
      .toHaveAttribute('data-time-buckets', JSON.stringify([{ timeBucket: '2024-03-01', count: 7 }]));
  });

  it('rejects rather than reporting an empty library when the facet fetch fails (#910)', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=beach');
    sdkMock.searchSmartFacets.mockRejectedValue(new Error('boom'));

    await renderPage();

    await vi.waitFor(() => expect(sdkMock.searchSmartFacets).toHaveBeenCalled());
    // The stub's suggestionsProvider effect sets data-suggestions to 'error' on rejection, and to a
    // JSON dump of the resolved value otherwise — an empty-sentinel resolution would show up here as
    // JSON, not 'error'. #910: on a first-ever failure (no previous smartFacets to fall back to),
    // the provider must reject rather than resolve with a fabricated empty response.
    await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-suggestions', 'error');
  });

  it('preserves previous space facet total and buckets when a later facet fetch fails', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=beach');
    await renderPage();
    await expect.element(page.getByTestId('smart-search-results')).toHaveAttribute('data-total', '7');

    sdkMock.searchSmartFacets.mockRejectedValueOnce(new Error('facets failed'));
    await userEvent.click(page.getByTestId('filter-panel-set-country'));

    await vi.waitFor(() => expect(sdkMock.searchSmartFacets).toHaveBeenCalledTimes(2));
    await expect.element(page.getByTestId('smart-search-results')).toHaveAttribute('data-total', '7');
    await expect
      .element(page.getByTestId('filter-panel-stub'))
      .toHaveAttribute('data-time-buckets', JSON.stringify([{ timeBucket: '2024-03-01', count: 7 }]));
  });

  it('refetches space smart facets when an active filter changes', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=beach');
    await renderPage();
    await vi.waitFor(() => expect(sdkMock.searchSmartFacets).toHaveBeenCalledTimes(1));

    await userEvent.click(page.getByTestId('filter-panel-set-country'));

    await vi.waitFor(() => expect(sdkMock.searchSmartFacets).toHaveBeenCalledTimes(2));
    expect(sdkMock.searchSmartFacets.mock.calls[1][0].smartSearchFacetsDto).toMatchObject({
      query: 'beach',
      country: 'Germany',
      spaceId: 'space-1',
    });
    await expect.element(page.getByTestId('smart-search-results')).toHaveAttribute('data-country', 'Germany');
  });

  it('refetches space smart facets when the search language changes', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=beach');
    await renderPage();
    await vi.waitFor(() => expect(sdkMock.searchSmartFacets).toHaveBeenCalledTimes(1));

    lang.set('fr');

    await vi.waitFor(() => expect(sdkMock.searchSmartFacets).toHaveBeenCalledTimes(2));
    expect(sdkMock.searchSmartFacets.mock.calls[1][0].smartSearchFacetsDto).toMatchObject({
      query: 'beach',
      language: 'fr',
      spaceId: 'space-1',
    });
    await expect.element(page.getByTestId('smart-search-results')).toHaveAttribute('data-language', 'fr');
  });

  it('space cmdk add-photos command enters select-assets mode for writable users', async () => {
    await renderPage();
    const options = mockRegisterSpaceContext.mock.calls[0][2];
    const addPhotosToCurrentSpace = options.getAddPhotosToCurrentSpace();

    expect(addPhotosToCurrentSpace).toEqual(expect.any(Function));
    addPhotosToCurrentSpace?.();

    await expect.element(page.getByLabelText('add_to_space')).toBeInTheDocument();
    expect(options.getAddPhotosToCurrentSpace()).toBeUndefined();
  });

  it('registers normal space view favorite/archive callbacks and no add-to-current-space', async () => {
    await renderPage();

    expect(mockRegisterSelectionContext).toHaveBeenCalledOnce();
    const options = mockRegisterSelectionContext.mock.calls[0][0];
    // #839 slice 4: add-to-album is now enabled on the space timeline (the toolbar owner-gates it,
    // and this flag keeps the ⌘K palette consistent with the toolbar).
    expect(options.canAddToAlbum()).toBe(true);
    expect(options.getAssets()).toBe(mockAssetMultiSelectManager.assets);
    expect(options.getOnFavorite()).toEqual(expect.any(Function));
    expect(options.getOnArchive()).toEqual(expect.any(Function));
    expect(options.getOnDelete?.()).toBeUndefined();
    expect(options.getAddSelectedToCurrentSpace()).toBeUndefined();
  });

  it('select-assets mode exposes only addSelectedToCurrentSpace for writable users', async () => {
    await renderPage();
    const options = mockRegisterSelectionContext.mock.calls[0][0];

    await enterSelectAssets();

    await vi.waitFor(() => expect(options.getAddSelectedToCurrentSpace()).toEqual(expect.any(Function)));
    expect(options.getOnFavorite()).toBeUndefined();
    expect(options.getOnArchive()).toBeUndefined();
    expect(options.getOnDelete?.()).toBeUndefined();
  });

  it('viewer users cannot expose addSelectedToCurrentSpace', async () => {
    await renderPage({
      members: [makeMember({ role: SharedSpaceRole.Viewer })],
    });
    const options = mockRegisterSelectionContext.mock.calls[0][0];
    const spaceOptions = mockRegisterSpaceContext.mock.calls[0][2];

    // The ＋Add photos affordance now lives in the shell layout (gated there); the page exposes
    // no add-to-space capability for a viewer through either selection or space context.
    expect(options.getAddSelectedToCurrentSpace()).toBeUndefined();
    expect(spaceOptions.getAddPhotosToCurrentSpace()).toBeUndefined();
  });

  it('addSelectedToCurrentSpace rejects empty and over-limit selections', async () => {
    await renderPage();
    const options = mockRegisterSelectionContext.mock.calls[0][0];
    await enterSelectAssets();
    const addSelected = options.getAddSelectedToCurrentSpace() as () => Promise<boolean>;

    mockAssetMultiSelectManager.assets = [];
    await expect(addSelected()).resolves.toBe(false);

    mockAssetMultiSelectManager.assets = Array.from({ length: OVER_SPACE_ASSET_LIMIT }, (_, index) =>
      makeTimelineAsset({ id: `asset-${index}` }),
    );
    await expect(addSelected()).resolves.toBe(false);
    expect(sdkMock.addAssets).not.toHaveBeenCalled();
  });

  it('addSelectedToCurrentSpace and plus button share the awaited helper', async () => {
    await renderPage();
    mockAssetMultiSelectManager.assets = [makeTimelineAsset({ id: 'asset-1' })];
    const options = mockRegisterSelectionContext.mock.calls[0][0];

    await enterSelectAssets();
    const addSelected = options.getAddSelectedToCurrentSpace() as () => Promise<boolean>;
    await expect(addSelected()).resolves.toBe(true);
    expect(sdkMock.addAssets).toHaveBeenCalledWith({
      id: 'space-1',
      sharedSpaceAssetAddDto: { assetIds: ['asset-1'] },
    });
    // #1041: the space page knows its own membership, so it states the caller's hide status
    // outright rather than leaving listeners to guess.
    expect(mockEventManager.emit).toHaveBeenCalledWith('SpaceAddAssets', {
      assetIds: ['asset-1'],
      spaceId: 'space-1',
      hiddenFromMyTimeline: false,
    });
    expect(mockAssetMultiSelectManager.clear).toHaveBeenCalled();

    vi.clearAllMocks();
    sdkMock.addAssets.mockResolvedValue(void 0 as never);
    sdkMock.getSpace.mockResolvedValue(makeSpace());
    sdkMock.getSpaceActivities.mockResolvedValue([]);
    mockAssetMultiSelectManager.selectionActive = false;
    mockAssetMultiSelectManager.assets = [makeTimelineAsset({ id: 'asset-2' })];
    await enterSelectAssets();
    mockAssetMultiSelectManager.selectionActive = true;
    await userEvent.click(page.getByLabelText('add_to_space'));
    expect(sdkMock.addAssets).toHaveBeenCalledWith({
      id: 'space-1',
      sharedSpaceAssetAddDto: { assetIds: ['asset-2'] },
    });
  });

  it('passes default day grouping into space timeline options', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos');

    await renderPage();

    await expect.element(page.getByTestId('timeline-options')).toMatchTextContent('"grouping":"day"');
  });

  it('clicking a space year bucket zooms without mutating filters or URL state', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?people=person-1');

    await renderPage();
    await userEvent.click(page.getByTestId('activate-year-bucket'));

    await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-selected-year', '');
    await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-selected-month', '');
    await expect.element(page.getByTestId('active-filters-bar-stub')).toHaveAttribute('data-selected-year', '');
    await expect.element(page.getByTestId('timeline-options')).toMatchTextContent('"spaceId":"space-1"');
    await expect.element(page.getByTestId('timeline-options')).toMatchTextContent('"grouping":"month"');
    await expect.element(page.getByTestId('timeline-anchor')).toHaveTextContent('{"year":2015}');
    expect(buildSpaceTimelineOptions).toHaveBeenLastCalledWith(
      'space-1',
      expect.objectContaining({
        personIds: ['person-1'],
        selectedYear: undefined,
        selectedMonth: undefined,
        dateAfter: undefined,
        dateBefore: undefined,
      }),
    );
    expect(gotoMock).not.toHaveBeenCalled();
  });

  it('passes description/filename/ocr text filters into space timeline options from the URL', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?description=beach&filename=IMG&ocr=invoice');

    await renderPage();

    await vi.waitFor(() => {
      expect(buildSpaceTimelineOptions).toHaveBeenCalledWith(
        'space-1',
        expect.objectContaining({ description: 'beach', originalFileName: 'IMG', ocr: 'invoice' }),
      );
    });
  });

  it('clicking a space month bucket zooms without mutating filters or URL state', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?people=person-1');

    await renderPage();
    await userEvent.click(page.getByTestId('activate-month-bucket'));

    await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-selected-year', '');
    await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-selected-month', '');
    await expect.element(page.getByTestId('active-filters-bar-stub')).toHaveAttribute('data-selected-year', '');
    await expect.element(page.getByTestId('active-filters-bar-stub')).toHaveAttribute('data-selected-month', '');
    await expect.element(page.getByTestId('timeline-options')).toMatchTextContent('"spaceId":"space-1"');
    await expect.element(page.getByTestId('timeline-options')).toMatchTextContent('"grouping":"day"');
    await expect.element(page.getByTestId('timeline-anchor')).toHaveTextContent('{"year":2015,"month":8}');
    expect(buildSpaceTimelineOptions).toHaveBeenLastCalledWith(
      'space-1',
      expect.objectContaining({
        personIds: ['person-1'],
        selectedYear: undefined,
        selectedMonth: undefined,
        dateAfter: undefined,
        dateBefore: undefined,
      }),
    );
    expect(gotoMock).not.toHaveBeenCalled();
  });

  it('keeps explicit space temporal filters across URL sync for non-time filter changes', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos');

    await renderPage();
    await userEvent.click(page.getByTestId('filter-panel-set-year'));
    await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-selected-year', '2015');
    await expect.element(page.getByTestId('active-filters-bar-stub')).toHaveAttribute('data-selected-year', '2015');

    await userEvent.click(page.getByTestId('filter-panel-set-country'));

    await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-selected-year', '2015');
    await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-selected-month', '');
    await expect.element(page.getByTestId('timeline-options')).toMatchTextContent('"grouping":"day"');
    await expect.element(page.getByTestId('timeline-anchor')).toHaveTextContent('null');
    // D2 — the year rides along in the URL now, rather than in a carry-over slot beside it.
    expect(gotoMock).toHaveBeenLastCalledWith('/spaces/space-1/photos?country=Germany&year=2015', {
      replace: true,
      reset: false,
    });
  });

  it('lets explicit custom space date filters apply and clear a pending zoom anchor', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos');

    await renderPage();
    await userEvent.click(page.getByTestId('activate-year-bucket'));
    await expect.element(page.getByTestId('timeline-anchor')).toHaveTextContent('{"year":2015}');

    await userEvent.click(page.getByTestId('filter-panel-set-custom-range'));

    await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-selected-year', '');
    await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-selected-month', '');
    await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-date-after', '2024-01-01');
    await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-date-before', '2024-12-31');
    await expect.element(page.getByTestId('active-filters-bar-stub')).toHaveAttribute('data-date-after', '2024-01-01');
    await expect.element(page.getByTestId('timeline-anchor')).toHaveTextContent('null');
    expect(buildSpaceTimelineOptions).toHaveBeenLastCalledWith(
      'space-1',
      expect.objectContaining({
        dateAfter: '2024-01-01',
        dateBefore: '2024-12-31',
      }),
    );
    const lastSpaceFilters = vi.mocked(buildSpaceTimelineOptions).mock.lastCall?.[1];
    expect(lastSpaceFilters?.selectedYear).toBeUndefined();
    expect(lastSpaceFilters?.selectedMonth).toBeUndefined();
  });

  it('clearing an explicit space temporal chip keeps the current grouping and clears the anchor', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos');

    await renderPage();
    await userEvent.click(page.getByTestId('timeline-grouping-month'));
    await userEvent.click(page.getByTestId('filter-panel-set-year'));
    await userEvent.click(page.getByTestId('active-filters-remove-timeline'));

    await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-selected-year', '');
    await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-selected-month', '');
    await expect.element(page.getByTestId('timeline-options')).toMatchTextContent('"grouping":"month"');
    await expect.element(page.getByTestId('timeline-anchor')).toHaveTextContent('null');
  });

  it('select-assets mode keeps space timeline options without grouping', async () => {
    await renderPage();

    await enterSelectAssets();

    await vi.waitFor(() => {
      const optionsText = page.getByTestId('timeline-options').element().textContent ?? '';
      expect(optionsText).toContain('"visibility":"timeline"');
      expect(optionsText).toContain('"timelineSpaceId":"space-1"');
      expect(optionsText).not.toContain('"grouping"');
    });
  });

  it('ignores space bucket activation outside view mode', async () => {
    await renderPage();

    await enterSelectAssets();
    await userEvent.click(page.getByTestId('activate-year-bucket'));

    await vi.waitFor(async () => {
      const optionsText = page.getByTestId('timeline-options').element().textContent ?? '';
      expect(optionsText).not.toContain('"grouping":"month"');
      await expect.element(page.getByTestId('timeline-anchor')).toHaveTextContent('null');
    });
  });

  it('select-cover mode switches grouped timelines back to day mode so photos remain selectable', async () => {
    await renderPage();

    await userEvent.click(page.getByTestId('timeline-grouping-year'));
    await expect.element(page.getByTestId('timeline-options')).toMatchTextContent('"grouping":"year"');

    // The change-cover affordance now lives in the shell cover (not this page); it signals the page
    // through the space-ui-manager intent, which the page consumes to enter select-cover mode.
    spaceUiManager.requestChangeCover();

    await expect.element(page.getByTestId('timeline-options')).toMatchTextContent('"grouping":"day"');
    await expect
      .element(page.getByTestId('timeline-mobile-grouping-props'))
      .toHaveTextContent(JSON.stringify({ grouping: 'day', hasHandler: true }));
  });

  it('renders a desktop grouping control on the space browse timeline', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos');

    await renderPage();

    await expect.element(page.getByTestId('timeline-desktop-grouping-control')).toBeInTheDocument();
    await expect.element(page.getByTestId('timeline-grouping-day')).toHaveAttribute('aria-pressed', 'true');
  });

  it('changes space grouping from the desktop control without changing filters or URL params', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?people=space-person-1');

    await renderPage();
    await userEvent.click(page.getByTestId('timeline-grouping-year'));

    await expect.element(page.getByTestId('timeline-options')).toMatchTextContent('"grouping":"year"');
    await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-selected-year', '');
    await expect.element(page.getByTestId('timeline-anchor')).toHaveTextContent('null');
    expect(gotoMock).not.toHaveBeenCalledWith(expect.stringContaining('selectedYear'), expect.anything());
  });

  it('does not render grouping controls in space select-assets mode', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos');

    await renderPage();
    await enterSelectAssets();

    await expect.element(page.getByTestId('timeline-options')).not.toMatchTextContent('"grouping"');
    await expect.element(page.getByTestId('timeline-desktop-grouping-control')).not.toBeInTheDocument();
  });

  it('shows grouping and the filters bar in one merged toolbar (no separate spacing wrapper)', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?country=Germany');

    await renderPage();

    await expect.element(page.getByTestId('timeline-desktop-grouping-control')).toBeInTheDocument();
    await expect.element(page.getByTestId('active-filters-bar-stub')).toBeInTheDocument();
    expect(page.getByTestId('space-active-filters-bar-spacing').query()).toBeNull();
  });

  it('keeps active filters visually separated from grouped space timeline cards', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos');

    await renderPage();

    await expect.element(page.getByTestId('timeline-desktop-grouping-control')).toBeInTheDocument();

    const groupingControl = page.getByTestId('timeline-desktop-grouping-control').element() as HTMLElement;
    const toolbarRoot = groupingControl.parentElement!;
    expect(toolbarRoot).toHaveClass('mb-2');
  });

  it('does not show the desktop grouping control during space search results', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=nature');

    await renderPage();

    await expect.element(page.getByTestId('timeline-desktop-grouping-control')).not.toBeInTheDocument();
  });

  // #1051: the space timeline searches the space, but nothing on the surface said so — the only
  // trigger lived in the nav bar. The palette itself already scopes from the URL.
  describe('scoped search button', () => {
    it('sits beside the grouping control on the space browse timeline', async () => {
      mockPage.url = new URL('https://gallery.test/spaces/space-1/photos');

      await renderPage();

      await expect.element(page.getByTestId('scoped-search-button')).toBeInTheDocument();
    });

    it('opens the page-scoped search palette when clicked', async () => {
      mockPage.url = new URL('https://gallery.test/spaces/space-1/photos');

      await renderPage();
      await userEvent.click(page.getByTestId('scoped-search-button'));

      expect(mockOpenSearchPalette).toHaveBeenCalledOnce();
    });

    it('stays available while space search results are showing, so the query can be changed', async () => {
      mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?q=nature');

      await renderPage();

      await expect.element(page.getByTestId('scoped-search-button')).toBeInTheDocument();
    });

    it('is hidden in select-assets mode, where the toolbar belongs to the selection', async () => {
      mockPage.url = new URL('https://gallery.test/spaces/space-1/photos');

      await renderPage();
      await enterSelectAssets();

      await expect.element(page.getByTestId('scoped-search-button')).not.toBeInTheDocument();
    });
  });

  it('shows the filtered empty state for a filtered space timeline with no assets', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?people=empty-person');

    await renderPage();

    await expect
      .element(page.getByTestId('empty-state-message'))
      .toMatchTextContent('space_album_no_photos_match_filters');
    await expect.element(page.getByTestId('empty-state-message')).toMatchTextContent('filtered_empty_clear_hint');
    await expect.element(page.getByTestId('empty-state-clear')).toBeInTheDocument();
    // Hidden, not unmounted: unmounting resets the timeline's manager and the page would mount it again, forever.
    await expect.element(page.getByTestId('timeline-stub')).toBeInTheDocument();
    expect(page.getByTestId('timeline-stub').element().closest('.hidden')).not.toBeNull();
  });

  it('passes grouping state and change handler into the space Timeline for mobile placement', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos');

    await renderPage();

    await expect
      .element(page.getByTestId('timeline-mobile-grouping-props'))
      .toHaveTextContent(JSON.stringify({ grouping: 'day', hasHandler: true }));

    await userEvent.click(page.getByTestId('timeline-mobile-set-year'));

    await expect.element(page.getByTestId('timeline-options')).toMatchTextContent('"grouping":"year"');
    await expect
      .element(page.getByTestId('timeline-mobile-grouping-props'))
      .toHaveTextContent(JSON.stringify({ grouping: 'year', hasHandler: true }));
  });

  it('wires the add-all handler into the active filters bar', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?people=person-cat&tags=tag-nature');

    await renderPage();

    await expect.element(page.getByTestId('active-filters-bar-stub')).toBeInTheDocument();

    const bar = page.getByTestId('active-filters-bar-stub').element() as HTMLElement;
    expect(bar).toHaveAttribute('data-has-add-all', 'true');
  });

  // #751 — the space Timeline must receive the `withStacked` prop, not just the
  // `withStacked` query option, or the collapsed stack renders as a lone photo
  // with no stack badge (showStackedIcon is gated on the prop).
  it('passes the withStacked prop into the space Timeline so stacks show a badge', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos');

    await renderPage();

    await expect.element(page.getByTestId('timeline-withstacked')).toHaveTextContent('true');
    // The query option must remain set too (the server only returns stack data
    // when withStacked is requested).
    await expect.element(page.getByTestId('timeline-options')).toMatchTextContent('"withStacked":true');
  });

  // #889 — the asset viewer opened from this timeline has to know it is on a space surface and
  // whether the viewer may contribute, or it offers "add to album" targets the server must reject.
  it('passes the space capability into the space Timeline for an editor', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos');

    await renderPage({ members: [makeMember({ role: SharedSpaceRole.Editor })] });

    await expect
      .element(page.getByTestId('timeline-space'))
      .toHaveTextContent(JSON.stringify({ id: 'space-1', canWrite: true }));
  });

  it('passes the space capability into the space Timeline as read-only for a viewer', async () => {
    mockPage.url = new URL('https://gallery.test/spaces/space-1/photos');

    await renderPage({ members: [makeMember({ role: SharedSpaceRole.Viewer })] });

    await expect
      .element(page.getByTestId('timeline-space'))
      .toHaveTextContent(JSON.stringify({ id: 'space-1', canWrite: false }));
  });

  // D2 — the picked year/month is IN the URL codec. It used to be transient, which meant a shared
  // space link silently dropped it (recipient sees the whole space, no chip) and the page needed a
  // carry-over slot to smuggle it across its own goto().
  describe('D2: the temporal filter is URL-backed', () => {
    it('hydrates a shared ?year= link into the picker, the chip and the timeline query', async () => {
      mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?year=2023');

      await renderPage();

      await vi.waitFor(async () => {
        await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-selected-year', '2023');
        await expect.element(page.getByTestId('active-filters-bar-stub')).toHaveAttribute('data-selected-year', '2023');
        const options = page.getByTestId('timeline-options').element().textContent ?? '';
        expect(options).toContain('"spaceId":"space-1"');
        expect(options).toContain('"takenAfter":"2023-01-01T00:00:00.000Z"');
        expect(options).toContain('"takenBefore":"2024-01-01T00:00:00.000Z"');
      });
    });

    it('hydrates a shared ?year=&month= link', async () => {
      mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?year=2023&month=6');

      await renderPage();

      await vi.waitFor(async () => {
        await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-selected-year', '2023');
        await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-selected-month', '6');
        const options = page.getByTestId('timeline-options').element().textContent ?? '';
        expect(options).toContain('"takenAfter":"2023-06-01T00:00:00.000Z"');
        expect(options).toContain('"takenBefore":"2023-07-01T00:00:00.000Z"');
      });
    });

    it('writes the picked year to the URL', async () => {
      mockPage.url = new URL('https://gallery.test/spaces/space-1/photos');

      await renderPage();
      await userEvent.click(page.getByTestId('filter-panel-set-year'));

      await vi.waitFor(() => expect(gotoMock).toHaveBeenCalled());
      const [target] = gotoMock.mock.calls.at(-1) as [string];
      expect(target).toContain('year=2015');
    });

    // The bug D2 retires. Closing the asset viewer calls replaceScrollTarget, which writes
    // `?at=<assetId>` — a URL change the page MUST re-hydrate from. Before D2 the year lived only in
    // a carry-over slot keyed on the exact URL the page itself last wrote, so the `?at=` URL missed
    // it and the timeline silently widened back to "all time".
    it('keeps a picked year when the asset viewer closes and writes ?at=', async () => {
      mockPage.url = new URL('https://gallery.test/spaces/space-1/photos');

      await renderPage();
      await userEvent.click(page.getByTestId('filter-panel-set-year'));

      // goto() is mocked, so land page.url on the page's own write the way SvelteKit would.
      await vi.waitFor(() => expect(gotoMock).toHaveBeenCalled());
      const [target] = gotoMock.mock.calls.at(-1) as [string];
      mockPage.url = new URL(target, 'https://gallery.test');
      await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-selected-year', '2015');

      // Closing the asset viewer: replaceScrollTarget appends `at` to the CURRENT url. This is a raw
      // property set (not a fireEvent), so nothing implicitly flushes the pending $effect — tick()
      // forces that flush. A plain waitFor here would be vacuous: its own first synchronous check
      // runs BEFORE the effect flushes and sees the still-2015 value, so it would pass whether or
      // not the bug is present.
      const withAt = new URL(mockPage.url);
      withAt.searchParams.set('at', 'asset-1');
      mockPage.url = withAt;
      await tick();

      await expect.element(page.getByTestId('filter-panel-stub')).toHaveAttribute('data-selected-year', '2015');
      expect(page.getByTestId('timeline-options').element().textContent).toContain(
        '"takenAfter":"2015-01-01T00:00:00.000Z"',
      );
    });
  });

  // Slice 6 — the chip bar's four new dimensions on the Space surface. The bar itself is stubbed
  // here (the stub mirrors the real `names.get(id) ?? id` labelling), so these tests pin the WIRING
  // the isolated component/util specs cannot see: that the page hands the bar the filter and the
  // name maps, that it fills those maps from the cheapest source, and that a chip removal lands in
  // the URL — inside a Space, which is the spec's own BDD.
  describe('Slice 6: lens / album / owner chips inside a Space', () => {
    it('removes a lens filter from the URL when its chip is dismissed', async () => {
      mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?lens=RF24-70mm+F2.8');

      await renderPage();

      await expect.element(page.getByTestId('active-filters-bar-stub')).toHaveAttribute('data-lens', 'RF24-70mm F2.8');

      await userEvent.click(page.getByTestId('active-filters-remove-lens'));

      await vi.waitFor(() => expect(gotoMock).toHaveBeenCalled());
      const [target] = gotoMock.mock.calls.at(-1) as [string];
      expect(target).not.toContain('lens');
      // It was the only filter, so the count drops to zero and the whole bar goes with it.
      await expect.element(page.getByTestId('active-filters-bar-stub')).not.toBeInTheDocument();
    });

    it('names the owner chip from the members already in scope, without a request', async () => {
      mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?owner=user-1');

      await renderPage();

      await expect.element(page.getByTestId('active-filters-bar-stub')).toHaveAttribute('data-owner-label', 'Owner');
      expect(sdkMock.getUser).not.toHaveBeenCalled();
    });

    it('names the album chip by id, and drops it from the URL when dismissed', async () => {
      sdkMock.getAlbumInfo.mockResolvedValue({ id: 'album-1', albumName: 'Hütte 2026' } as never);
      mockPage.url = new URL('https://gallery.test/spaces/space-1/photos?albumId=album-1');

      await renderPage();

      await vi.waitFor(async () => {
        expect(sdkMock.getAlbumInfo).toHaveBeenCalledWith({ id: 'album-1' });
        await expect
          .element(page.getByTestId('active-filters-bar-stub'))
          .toHaveAttribute('data-album-label', 'Hütte 2026');
      });

      await userEvent.click(page.getByTestId('active-filters-remove-album'));

      await vi.waitFor(() => expect(gotoMock).toHaveBeenCalled());
      const [target] = gotoMock.mock.calls.at(-1) as [string];
      expect(target).not.toContain('albumId');
    });
  });
});
