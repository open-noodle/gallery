import { clearPeopleFaceStatisticsInfoCache } from '#lib/components/people/people-face-statistics-info-cache.ts';
import { PEOPLE_PAGE_SIZE } from '#lib/constants.ts';
import { reactivePageMock } from '#lib/gallery/__mocks__/reactive-page.mock.svelte.ts';
import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import { spacesQueryKey } from '#lib/gallery/spaces/space.query.ts';
import { PeopleFilterBy, PeopleSortBy, peopleViewSettings } from '#lib/gallery/stores/preferences.store.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { queryClient } from '#lib/queries/client.ts';
import { factory } from '#test/unit/factories.ts';
import {
  PeopleListSortBy,
  RepresentativeFaceSource,
  SharedSpaceRole,
  Type,
  type PeopleFaceStatisticsResponseDto,
  type PeopleResponseDto,
  type PeopleStatisticsResponseDto,
  type PersonResponseDto,
  type SharedSpacePersonResponseDto,
  type SharedSpaceResponseDto,
} from '@immich/sdk';
import { modalManager } from '@immich/ui';
import { get } from 'svelte/store';
import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import PeoplePage from './PeoplePage.svelte';

const { gotoMock, featureFlagsMock } = vi.hoisted(() => {
  return {
    gotoMock: vi.fn(),
    featureFlagsMock: { value: { peopleStatistics: true }, valueOrUndefined: { faceReview: false } },
  };
});

// sdk.mock.ts registers its `@immich/sdk` mock only when it is evaluated, and the imports sorted above it
// (people-face-statistics-info-cache, constants, ...) load the real SDK first. Hoist the same mock here.
vi.mock('@immich/sdk', async (importOriginal) => {
  const module = await importOriginal<typeof import('@immich/sdk')>();
  const mocks = Object.fromEntries(
    Object.entries(module)
      .filter(([, value]) => typeof value === 'function')
      .map(([key]) => [key, vi.fn()]),
  );
  return { ...module, ...mocks };
});

// Browser mode rejects an import of a name a mock does not export, so keep the global fake's other exports.
vi.mock('$app/navigation', async () => ({ ...(await import('#test/unit/mocks/app-navigation.ts')), goto: gotoMock }));
vi.mock('$app/state', async () => {
  const { reactivePageMock } = await import('#lib/gallery/__mocks__/reactive-page.mock.svelte.ts');
  return { page: reactivePageMock, navigating: { to: null } };
});
vi.mock('#lib/managers/feature-flags-manager.svelte.js', () => ({
  featureFlagsManager: featureFlagsMock,
}));

vi.mock('@immich/ui', async (importOriginal) => {
  const original = await importOriginal<typeof import('@immich/ui')>();
  return {
    ...original,
    modalManager: { show: vi.fn(), showDialog: vi.fn() },
    toastManager: { primary: vi.fn(), success: vi.fn(), warning: vi.fn() },
  };
});

vi.mock('#lib/components/layouts/UserPageLayout.svelte', async () => {
  const { default: MockComponent } = await import('#lib/components/spaces/mock-user-page-layout.test-wrapper.svelte');
  return { default: MockComponent };
});

function makePerson(overrides: Partial<PersonResponseDto> = {}): PersonResponseDto {
  return factory.person({
    id: 'person-1',
    name: 'Alice',
    isHidden: false,
    isFavorite: false,
    updatedAt: '2026-01-02T00:00:00.000Z',
    ...overrides,
  });
}

function makeSpacePerson(overrides: Partial<SharedSpacePersonResponseDto> = {}): SharedSpacePersonResponseDto {
  return {
    id: 'space-person-1',
    spaceId: 'space-1',
    name: 'Shared Alice',
    thumbnailPath: '',
    isHidden: false,
    birthDate: null,
    representativeFaceId: null,
    representativeFaceSource: RepresentativeFaceSource.Auto,
    faceCount: 1,
    assetCount: 4,
    alias: null,
    createdAt: '2026-01-01T00:00:00.000Z',
    updatedAt: '2026-01-02T00:00:00.000Z',
    type: 'person',
    ...overrides,
  };
}

// The viewer's role in a space comes from the spaces list (getAllSpaces embeds members).
function makeSpace(spaceId: string, role: SharedSpaceRole): SharedSpaceResponseDto {
  return factory.sharedSpace({
    id: spaceId,
    members: [
      {
        userId: 'current-user-id',
        role,
        email: 'me@test.dev',
        name: 'Me',
        joinedAt: '2026-01-01T00:00:00.000Z',
        sharePersonMetadata: true,
        showInTimeline: true,
      },
    ],
  });
}

function mockSpaceRole(spaceId: string, role: SharedSpaceRole) {
  sdkMock.getAllSpaces.mockResolvedValue([makeSpace(spaceId, role)]);
}

function makeFaceStatistics(overrides: Partial<PeopleFaceStatisticsResponseDto> = {}): PeopleFaceStatisticsResponseDto {
  return {
    assignedHiddenFaceCount: 3456,
    assignedVisibleFaceCount: 2345,
    detectedFaceCount: 1234,
    namedVisiblePersonCount: 154,
    unassignedFaceCount: 4567,
    ...overrides,
  };
}

function getDefaultPeopleStatistics(people: PersonResponseDto[]): PeopleStatisticsResponseDto {
  return {
    total: people.length,
    hidden: people.filter((person) => person.isHidden).length,
    detectedFaceCount: 0,
  };
}

function renderPage(
  people: PersonResponseDto[] = [makePerson()],
  peopleStatistics: PeopleStatisticsResponseDto | null = getDefaultPeopleStatistics(people),
  hasNextPage = false,
  // Header totals for a filtered load, as `load` resolves them. Null under All, where the
  // unfiltered overview statistics are the right source.
  peopleListTotals: { total: number; hidden: number } | null = null,
) {
  return render(PeoplePage, {
    props: {
      data: {
        people: {
          people,
          total: people.length,
          hidden: people.filter((person) => person.isHidden).length,
          hasNextPage,
        },
        peopleStatistics,
        peopleListTotals,
        meta: { title: 'People' },
      },
    },
  });
}

// Locators have no display-value query; a tile's name input is found by its live `value`.
const findInputByValue = (value: string) =>
  [...document.querySelectorAll<HTMLInputElement>('input[placeholder="add_a_name"]')].find(
    (input) => input.value === value,
  ) ?? null;
const getInputByValue = (value: string) =>
  vi.waitFor(() => {
    const input = findInputByValue(value);
    if (!input) {
      throw new Error(`no input with value "${value}"`);
    }
    return page.elementLocator(input);
  });
const nameInputs = () => page.getByPlaceholder('add_a_name').elements() as HTMLInputElement[];
const nameValues = () => nameInputs().map((input) => input.value);

/**
Renders the page with page 1 loaded and a second page available, and hands back a trigger that
reports the infinite-scroll sentinel as intersecting so pagination can be driven deterministically.
*/
async function renderPaginatedPage() {
  let intersectionCallback: IntersectionObserverCallback | undefined;
  let observedSentinel: Element | undefined;
  vi.stubGlobal(
    'IntersectionObserver',
    vi.fn(function (callback: IntersectionObserverCallback) {
      intersectionCallback = callback;
      return {
        observe: (element: Element) => (observedSentinel = element),
        disconnect: vi.fn(),
        unobserve: vi.fn(),
        takeRecords: vi.fn(),
      };
    }),
  );

  const rendered = await renderPage(
    [
      makePerson({ id: 'p1', name: 'Alice', numberOfAssets: 5 }),
      makePerson({ id: 'p2', name: 'Bob', numberOfAssets: 4 }),
    ],
    { total: 4, hidden: 0, detectedFaceCount: 0 },
    true,
  );

  const intersect = async () => {
    await vi.waitFor(() => expect(observedSentinel).toBeDefined());
    intersectionCallback?.(
      [{ target: observedSentinel, isIntersecting: true } as IntersectionObserverEntry],
      {} as IntersectionObserver,
    );
  };

  return { ...rendered, intersect };
}

describe('Global people page', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    queryClient.removeQueries({ queryKey: spacesQueryKey });
    peopleViewSettings.set({ sortBy: PeopleSortBy.PhotoCount, filterBy: PeopleFilterBy.All });
    clearPeopleFaceStatisticsInfoCache();
    authManager.setUser(factory.user({ id: 'current-user-id' }));
    authManager.setPreferences(factory.preferences());
    reactivePageMock.reset('http://localhost/people', { routeId: '/(user)/people' });
    gotoMock.mockResolvedValue(undefined);
    sdkMock.searchPerson.mockResolvedValue([]);
    sdkMock.getPeopleFaceStatistics.mockResolvedValue(makeFaceStatistics());
    featureFlagsMock.value.peopleStatistics = true;
    sdkMock.updatePerson.mockImplementation(({ id, personUpdateDto }) =>
      Promise.resolve(
        makePerson({
          id,
          name: personUpdateDto.name ?? 'Alice',
          birthDate: personUpdateDto.birthDate,
          isFavorite: personUpdateDto.isFavorite ?? false,
          isHidden: personUpdateDto.isHidden ?? false,
        }),
      ),
    );
  });

  // renderPaginatedPage stubs IntersectionObserver to drive the sentinel; every other test uses the real one.
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('renders people with the shared tile link and editable name footer', async () => {
    const person = makePerson({ id: 'p1', name: 'Alice' });
    await renderPage([person]);

    await expect
      .element(page.getByRole('link', { name: 'Alice' }))
      .toHaveAttribute('href', '/people/p1?previousRoute=%2Fpeople');
    await expect.element(await getInputByValue('Alice')).toHaveAttribute('placeholder', 'add_a_name');
  });

  it('renders favorites first, then named and unnamed people by photo count by default', async () => {
    await renderPage([
      makePerson({ id: 'unnamed-low', name: '', isFavorite: false, numberOfAssets: 1 }),
      makePerson({ id: 'named-z', name: 'Zoe', isFavorite: false, numberOfAssets: 99 }),
      makePerson({ id: 'favorite-unnamed', name: '', isFavorite: true, numberOfAssets: 7 }),
      makePerson({ id: 'named-a', name: 'Alice', isFavorite: false, numberOfAssets: 1 }),
      makePerson({ id: 'unnamed-high', name: '', isFavorite: false, numberOfAssets: 12 }),
      makePerson({ id: 'favorite-named', name: 'Anna', isFavorite: true, numberOfAssets: 1 }),
    ]);

    expect(nameValues()).toEqual(['Anna', '', 'Zoe', 'Alice', '', '']);
    expect(
      [...document.querySelectorAll<HTMLAnchorElement>('a[href^="/people/"]:not([role])')].map((link) => {
        const url = new URL(link.href);
        return `${url.pathname}${url.search}`;
      }),
    ).toEqual([
      '/people/favorite-named?previousRoute=%2Fpeople',
      '/people/favorite-unnamed?previousRoute=%2Fpeople',
      '/people/named-z?previousRoute=%2Fpeople',
      '/people/named-a?previousRoute=%2Fpeople',
      '/people/unnamed-high?previousRoute=%2Fpeople',
      '/people/unnamed-low?previousRoute=%2Fpeople',
    ]);
  });

  it('switches to Name ordering via the sort dropdown and persists the choice', async () => {
    await renderPage([
      makePerson({ id: 'named-z', name: 'Zoe', numberOfAssets: 99 }),
      makePerson({ id: 'named-a', name: 'Alice', numberOfAssets: 1 }),
    ]);

    expect(nameValues()).toEqual(['Zoe', 'Alice']);

    // The trigger's accessible name is the selected option's label (@immich/ui Button
    // turns `title` into a hover Tooltip, NOT a title attribute — do not use getByTitle).
    await userEvent.click(page.getByRole('button', { name: 'sort_people_most_photos' }));
    await userEvent.click(page.getByRole('button', { name: 'name' }));

    await vi.waitFor(() => {
      expect(nameValues()).toEqual(['Alice', 'Zoe']);
    });
    expect(get(peopleViewSettings).sortBy).toBe(PeopleSortBy.Name);
  });

  it('hides the sort control when there are no people', async () => {
    await renderPage([]);

    await expect.element(page.getByRole('button', { name: 'sort_people_most_photos' })).not.toBeInTheDocument();
  });

  // A library with people but no pets, loaded under a persisted Pets filter — what a user is left
  // with after resetting pet detection. `load` applies the filter, so the page is handed an empty
  // list and zeroed filtered totals while the unfiltered overview statistics still count people.
  const renderEmptyPetFilter = () => {
    peopleViewSettings.set({ sortBy: PeopleSortBy.PhotoCount, filterBy: PeopleFilterBy.Pets });
    return renderPage([], { total: 12, hidden: 0, detectedFaceCount: 340 }, false, { total: 0, hidden: 0 });
  };

  it('keeps the type filter reachable when the active filter matches nobody', async () => {
    // An empty filtered list says nothing about whether the library has people. Gating the toolbar
    // on the loaded rows takes the filter dropdown down with them, stranding the user on the empty
    // view with no control to get back to All.
    await renderEmptyPetFilter();

    await expect.element(page.getByRole('button', { name: 'pets' })).toBeInTheDocument();
  });

  it('names pets, not people, in the empty state under the Pets filter', async () => {
    await renderEmptyPetFilter();

    // "No people" under an empty Pets filter reads as a claim about the whole library, which is
    // exactly backwards: the library still has people, it just has no pets.
    await expect.element(page.getByText('search_no_pets')).toBeInTheDocument();
    await expect.element(page.getByText('search_no_people')).not.toBeInTheDocument();
  });

  it('reloads the unfiltered people when an empty pet filter is switched back to All', async () => {
    await renderEmptyPetFilter();
    sdkMock.getAllPeople.mockResolvedValue({
      people: [makePerson({ id: 'p1', name: 'Alice' })],
      total: 1,
      hidden: 0,
      hasNextPage: false,
    });

    await userEvent.click(page.getByRole('button', { name: 'pets' }));
    await userEvent.click(page.getByRole('button', { name: 'all' }));

    await getInputByValue('Alice');
    expect(sdkMock.getAllPeople).toHaveBeenLastCalledWith({
      withHidden: true,
      withSharedSpaces: true,
      page: 1,
      size: PEOPLE_PAGE_SIZE,
      $type: undefined,
      sortBy: PeopleListSortBy.PhotoCount,
    });
  });

  // #1417: the order is applied by the server before it pages. Switching it has to start over from
  // page 1, or the grid keeps the first page of the old order and appends the new order after it.
  it('reloads the first page in the new order when the sort changes', async () => {
    await renderPage([
      makePerson({ id: 'named-z', name: 'Zoe', numberOfAssets: 99 }),
      makePerson({ id: 'named-a', name: 'Alice', numberOfAssets: 1 }),
    ]);
    sdkMock.getAllPeople.mockResolvedValue({
      people: [makePerson({ id: 'named-a', name: 'Alice', numberOfAssets: 1 })],
      total: 1,
      hidden: 0,
      hasNextPage: false,
    });

    await userEvent.click(page.getByRole('button', { name: 'sort_people_most_photos' }));
    await userEvent.click(page.getByRole('button', { name: 'name' }));

    await vi.waitFor(() => {
      expect(sdkMock.getAllPeople).toHaveBeenLastCalledWith({
        withHidden: true,
        withSharedSpaces: true,
        page: 1,
        size: PEOPLE_PAGE_SIZE,
        $type: undefined,
        sortBy: PeopleListSortBy.Name,
      });
    });
    await vi.waitFor(() => expect(nameValues()).toEqual(['Alice']));
  });

  it('falls back to the default order when the stored preference is corrupt', async () => {
    peopleViewSettings.set({ sortBy: 'garbage' as PeopleSortBy });
    await renderPage([
      makePerson({ id: 'named-a', name: 'Alice', numberOfAssets: 1 }),
      makePerson({ id: 'named-z', name: 'Zoe', numberOfAssets: 99 }),
    ]);

    expect(nameValues()).toEqual(['Zoe', 'Alice']);
  });

  it('sorts searched results by photo count in the default mode', async () => {
    // URL-driven search activation — the same harness the existing global-name-search tests use
    reactivePageMock.reset('http://localhost/people?searchedPeople=Ali', { routeId: '/(user)/people' });
    sdkMock.searchPerson.mockResolvedValue([
      makePerson({ id: 'search-a', name: 'Alice', numberOfAssets: 1 }),
      makePerson({ id: 'search-b', name: 'Alicia', numberOfAssets: 99 }),
    ]);

    await renderPage([makePerson({ id: 'p1', name: 'Someone', numberOfAssets: 5 })]);

    await vi.waitFor(() => {
      expect(nameValues()).toEqual(['Alicia', 'Alice']);
    });
  });

  // Regression: the page used to re-apply a persisted filter in onMount, so refreshing under Pets
  // painted the unfiltered list for one round trip before narrowing. `load` now fetches the filtered
  // list, so mounting must issue no request at all — no request, no flash.
  it('issues no request on mount under a persisted non-All filter', async () => {
    peopleViewSettings.set({ sortBy: PeopleSortBy.PhotoCount, filterBy: PeopleFilterBy.Pets });

    await renderPage([makePerson({ id: 'pet-1', name: 'Rex' })], { total: 1, hidden: 0, detectedFaceCount: 0 }, false, {
      total: 1,
      hidden: 0,
    });

    await expect.element(page.getByTestId('user-page-layout')).toBeInTheDocument();
    expect(sdkMock.getAllPeople).not.toHaveBeenCalled();
  });

  // Under a filter the unfiltered overview statistics would report the whole library above a
  // filtered grid, so the header has to read the totals `load` returned with the filtered list.
  it('reads the header totals from the filtered load rather than the overview statistics', async () => {
    peopleViewSettings.set({ sortBy: PeopleSortBy.PhotoCount, filterBy: PeopleFilterBy.Pets });

    await renderPage(
      [makePerson({ id: 'pet-1', name: 'Rex' })],
      { total: 120, hidden: 20, detectedFaceCount: 2901 },
      false,
      {
        total: 4,
        hidden: 1,
      },
    );

    await expect
      .element(page.getByTestId('user-page-layout'))
      .toHaveAttribute('data-description', '(3) \u{B7} 2,901 faces');
  });

  it('shows visible people and detected faces in the heading', async () => {
    await renderPage([makePerson({ id: 'p1' })], { total: 12, hidden: 2, detectedFaceCount: 2901 });

    await expect
      .element(page.getByTestId('user-page-layout'))
      .toHaveAttribute('data-description', '(10) \u{B7} 2,901 faces');
  });

  it('derives the heading person count from overview statistics instead of loaded rows', async () => {
    await renderPage([makePerson({ id: 'p1' })], { total: 60, hidden: 4, detectedFaceCount: 100 });

    await expect
      .element(page.getByTestId('user-page-layout'))
      .toHaveAttribute('data-description', '(56) \u{B7} 100 faces');
  });

  it('shows detected faces when all people are hidden', async () => {
    await renderPage([makePerson({ id: 'p1', isHidden: true })], { total: 1, hidden: 1, detectedFaceCount: 42 });

    await expect
      .element(page.getByTestId('user-page-layout'))
      .toHaveAttribute('data-description', '(0) \u{B7} 42 faces');
  });

  it('omits the heading description for an empty scope with no detected faces', async () => {
    await renderPage([], { total: 0, hidden: 0, detectedFaceCount: 0 });

    await expect.element(page.getByTestId('user-page-layout')).not.toHaveAttribute('data-description');
  });

  it('keeps rendering people and falls back to the list count when statistics are unavailable', async () => {
    await renderPage([makePerson({ id: 'p1', name: 'Alice' })], null);

    await expect.element(page.getByRole('link', { name: 'Alice' })).toBeInTheDocument();
    await expect.element(page.getByTestId('user-page-layout')).toHaveAttribute('data-description', '(1)');
  });

  it('does not call detailed face statistics on initial render', async () => {
    await renderPage([makePerson()]);

    expect(sdkMock.getPeopleFaceStatistics).not.toHaveBeenCalled();
  });

  it('renders a face statistics details button when overview stats exist and no global search is active', async () => {
    await renderPage([makePerson({ id: 'p1' })], { total: 12, hidden: 2, detectedFaceCount: 2901 });

    await expect.element(page.getByRole('button', { name: 'view_face_statistics_details' })).toBeInTheDocument();
  });

  it('loads and renders detailed global face statistics when the info button is clicked', async () => {
    sdkMock.getPeopleFaceStatistics.mockResolvedValue(
      makeFaceStatistics({
        detectedFaceCount: 1234,
        assignedVisibleFaceCount: 2345,
        namedVisiblePersonCount: 154,
        assignedHiddenFaceCount: 3456,
        unassignedFaceCount: 4567,
      }),
    );
    await renderPage([makePerson({ id: 'p1' })], { total: 12, hidden: 2, detectedFaceCount: 2901 });

    await userEvent.click(page.getByRole('button', { name: 'view_face_statistics_details' }));

    expect(sdkMock.getPeopleFaceStatistics).toHaveBeenCalledWith({ withSharedSpaces: true });
    await expect.element(page.getByText('detected_faces')).toBeInTheDocument();
    await expect.element(page.getByText('1,234')).toBeInTheDocument();
    await expect.element(page.getByText('assigned_to_visible_people')).toBeInTheDocument();
    await expect.element(page.getByText('2,345')).toBeInTheDocument();
    await expect.element(page.getByText('named_visible_people')).toBeInTheDocument();
    await expect.element(page.getByText('154')).toBeInTheDocument();
    await expect.element(page.getByText('assigned_to_hidden_people')).toBeInTheDocument();
    await expect.element(page.getByText('3,456')).toBeInTheDocument();
    await expect.element(page.getByText('unassigned')).toBeInTheDocument();
    await expect.element(page.getByText('4,567')).toBeInTheDocument();
  });

  it('uses cached detailed global face statistics when the info UI is closed and reopened', async () => {
    sdkMock.getPeopleFaceStatistics.mockResolvedValue(makeFaceStatistics({ detectedFaceCount: 1234 }));
    await renderPage([makePerson({ id: 'p1' })], { total: 12, hidden: 2, detectedFaceCount: 2901 });

    const trigger = page.getByRole('button', { name: 'view_face_statistics_details' });
    await userEvent.click(trigger);
    await expect.element(page.getByText('1,234')).toBeInTheDocument();

    await userEvent.click(trigger);
    await userEvent.click(trigger);

    expect(sdkMock.getPeopleFaceStatistics).toHaveBeenCalledTimes(1);
    await expect.element(page.getByText('1,234')).toBeInTheDocument();
  });

  it('loads detailed global face statistics separately after the authenticated user changes', async () => {
    sdkMock.getPeopleFaceStatistics
      .mockResolvedValueOnce(makeFaceStatistics({ detectedFaceCount: 1111 }))
      .mockResolvedValueOnce(makeFaceStatistics({ detectedFaceCount: 2222 }));
    await renderPage([makePerson({ id: 'p1' })], { total: 12, hidden: 2, detectedFaceCount: 2901 });

    const trigger = page.getByRole('button', { name: 'view_face_statistics_details' });
    await userEvent.click(trigger);
    await expect.element(page.getByText('1,111')).toBeInTheDocument();

    await userEvent.click(trigger);
    authManager.setUser(factory.user({ id: 'other-user-id' }));
    await userEvent.click(trigger);

    await expect.element(page.getByText('2,222')).toBeInTheDocument();
    expect(sdkMock.getPeopleFaceStatistics).toHaveBeenCalledTimes(2);
  });

  it('renders a detailed face statistics error while keeping the primary face count in the header', async () => {
    sdkMock.getPeopleFaceStatistics.mockRejectedValue(new Error('network'));
    await renderPage([makePerson({ id: 'p1' })], { total: 12, hidden: 2, detectedFaceCount: 2901 });

    await userEvent.click(page.getByRole('button', { name: 'view_face_statistics_details' }));

    await expect.element(page.getByRole('alert')).toMatchTextContent('unable_to_load_face_statistics');
    await expect
      .element(page.getByTestId('user-page-layout'))
      .toHaveAttribute('data-description', '(10) \u{B7} 2,901 faces');
  });

  it('hides the face count while global name search is active because it is unsupported by overview stats', async () => {
    reactivePageMock.reset('http://localhost/people?searchedPeople=Ali', { routeId: '/(user)/people' });
    sdkMock.searchPerson.mockResolvedValue([makePerson({ id: 'p1', name: 'Alice' })]);

    await renderPage([makePerson({ id: 'p1', name: 'Alice' })], { total: 12, hidden: 2, detectedFaceCount: 2901 });

    await vi.waitFor(() => {
      expect(sdkMock.searchPerson).toHaveBeenCalledWith({ name: 'Ali', withSharedSpaces: true }, expect.any(Object));
    });
    await expect.element(page.getByTestId('user-page-layout')).toHaveAttribute('data-description', '(1)');
    const layout = page.getByTestId('user-page-layout').element() as HTMLElement;
    expect(layout.dataset.description ?? '').not.toContain('faces');
  });

  it('hides the face statistics details button during unsupported global name search', async () => {
    reactivePageMock.reset('http://localhost/people?searchedPeople=Ali', { routeId: '/(user)/people' });
    sdkMock.searchPerson.mockResolvedValue([makePerson({ id: 'p1', name: 'Alice' })]);

    await renderPage([makePerson({ id: 'p1', name: 'Alice' })], { total: 12, hidden: 2, detectedFaceCount: 2901 });

    await expect.element(page.getByRole('button', { name: 'view_face_statistics_details' })).not.toBeInTheDocument();
    expect(sdkMock.getPeopleFaceStatistics).not.toHaveBeenCalled();

    await vi.waitFor(() => {
      expect(sdkMock.searchPerson).toHaveBeenCalledWith({ name: 'Ali', withSharedSpaces: true }, expect.any(Object));
    });
    await expect.element(page.getByRole('button', { name: 'view_face_statistics_details' })).not.toBeInTheDocument();
    expect(sdkMock.getPeopleFaceStatistics).not.toHaveBeenCalled();
  });

  it('does not render the face statistics details button at any point during initial unsupported global name search', async () => {
    reactivePageMock.reset('http://localhost/people?searchedPeople=Ali', { routeId: '/(user)/people' });
    const renderedButtonLabels: string[] = [];
    const observer = new MutationObserver((records) => {
      for (const record of records) {
        for (const node of record.addedNodes) {
          if (!(node instanceof HTMLElement)) {
            continue;
          }
          const labeledElements = [
            ...(node.matches('[aria-label]') ? [node] : []),
            ...node.querySelectorAll<HTMLElement>('[aria-label]'),
          ];
          renderedButtonLabels.push(...labeledElements.map((element) => element.getAttribute('aria-label') ?? ''));
        }
      }
    });
    observer.observe(document.body, { childList: true, subtree: true });

    await renderPage([makePerson({ id: 'p1', name: 'Alice' })], {
      total: 12,
      hidden: 2,
      detectedFaceCount: 2901,
    });
    await Promise.resolve();
    observer.disconnect();

    expect(renderedButtonLabels).not.toContain('view_face_statistics_details');
    await expect.element(page.getByRole('button', { name: 'view_face_statistics_details' })).not.toBeInTheDocument();
    expect(sdkMock.getPeopleFaceStatistics).not.toHaveBeenCalled();
  });

  it('hides the face statistics details button when overview statistics are unavailable', async () => {
    await renderPage([makePerson({ id: 'p1', name: 'Alice' })], null);

    await expect.element(page.getByRole('button', { name: 'view_face_statistics_details' })).not.toBeInTheDocument();
  });

  it('hides the face statistics details button when no face count is visible in the header', async () => {
    await renderPage([], { total: 0, hidden: 0, detectedFaceCount: 0 });

    await expect.element(page.getByRole('button', { name: 'view_face_statistics_details' })).not.toBeInTheDocument();
  });

  it('omits the face count from the header when the peopleStatistics feature flag is disabled', async () => {
    featureFlagsMock.value.peopleStatistics = false;
    await renderPage([makePerson({ id: 'p1' })], { total: 12, hidden: 2, detectedFaceCount: 2901 });

    await expect.element(page.getByTestId('user-page-layout')).toHaveAttribute('data-description', '(10)');
  });

  it('hides the face statistics details button when the peopleStatistics feature flag is disabled', async () => {
    featureFlagsMock.value.peopleStatistics = false;
    await renderPage([makePerson({ id: 'p1' })], { total: 12, hidden: 2, detectedFaceCount: 2901 });

    await expect.element(page.getByRole('button', { name: 'view_face_statistics_details' })).not.toBeInTheDocument();
    expect(sdkMock.getPeopleFaceStatistics).not.toHaveBeenCalled();
  });

  it('saves global person names through the shared editable footer', async () => {
    const person = makePerson({ id: 'p1', name: 'Alice' });
    await renderPage([person]);

    const input = await getInputByValue('Alice');

    await userEvent.click(input);
    await userEvent.fill(input, 'Alicia');
    input.element().dispatchEvent(new FocusEvent('focusout', { bubbles: true }));

    await vi.waitFor(() => {
      expect(sdkMock.updatePerson).toHaveBeenCalledWith({
        id: 'p1',
        personUpdateDto: { name: 'Alicia' },
      });
    });
  });

  it('keeps global person actions on the shared tile action slot', async () => {
    const person = makePerson({ id: 'p1', name: 'Alice', isFavorite: false });
    await renderPage([person]);

    await userEvent.hover(page.getByRole('group'));

    await userEvent.click(page.getByLabelText('show_person_options'));

    await expect.element(page.getByText('hide_person')).toBeInTheDocument();
    await expect.element(page.getByText('set_date_of_birth')).toBeInTheDocument();
    await expect.element(page.getByText('merge_people')).toBeInTheDocument();
    await expect.element(page.getByText('to_favorite')).toBeInTheDocument();

    await userEvent.click(page.getByText('merge_people'));

    expect(gotoMock).toHaveBeenCalledWith('/people/p1?previousRoute=%2Fpeople&action=merge');
  });

  it('routes a space-primary person to identity-wide person detail', async () => {
    await renderPage([
      makePerson({
        id: 'space-person-1',
        name: 'Shared Alice',
        isFavorite: undefined,
        primaryProfile: { type: Type.SpacePerson, id: 'space-person-1', spaceId: 'space-1' },
        numberOfAssets: 4,
      }),
    ]);

    await expect
      .element(page.getByRole('link', { name: 'Shared Alice' }))
      .toHaveAttribute('href', '/people/space-person-1?previousRoute=%2Fpeople');
    expect(page.getByTitle('Shared Alice').element().getAttribute('src')).toContain(
      '/shared-spaces/space-1/people/space-person-1/thumbnail?updatedAt=2026-01-02T00%3A00%3A00.000Z',
    );
  });

  it('saves space-primary person names inline through the space people API', async () => {
    const person = makePerson({
      id: 'space-person-1',
      name: 'Shared Alice',
      isFavorite: undefined,
      primaryProfile: { type: Type.SpacePerson, id: 'space-person-1', spaceId: 'space-1' },
    });
    sdkMock.updateSpacePerson.mockResolvedValue(makeSpacePerson({ name: 'Shared Alicia' }));
    mockSpaceRole('space-1', SharedSpaceRole.Editor);
    await renderPage([person]);

    const input = await getInputByValue('Shared Alice');

    await userEvent.click(input);
    await userEvent.fill(input, 'Shared Alicia');
    input.element().dispatchEvent(new FocusEvent('focusout', { bubbles: true }));

    await vi.waitFor(() => {
      expect(sdkMock.updateSpacePerson).toHaveBeenCalledWith({
        id: 'space-1',
        personId: 'space-person-1',
        sharedSpacePersonUpdateDto: { name: 'Shared Alicia' },
      });
    });
    expect(sdkMock.updatePerson).not.toHaveBeenCalled();
  });

  // #1099: the tile's "Add a name" field had no suggestions at all.
  it('suggests existing people, including shared-space ones, while naming a tile', async () => {
    const norgy = makePerson({
      id: 'space-person-norgy',
      name: 'Norgy',
      isFavorite: undefined,
      primaryProfile: { type: Type.SpacePerson, id: 'space-person-norgy', spaceId: 'space-1' },
    });
    const unnamed = makePerson({ id: 'p-unnamed', name: '' });
    sdkMock.searchPerson.mockResolvedValue([norgy]);
    vi.mocked(modalManager.show).mockResolvedValue(undefined as never);
    await renderPage([norgy, unnamed]);

    const input = await getInputByValue('');
    await userEvent.click(input);
    await userEvent.type(input, 'Norg');

    const option = page.getByRole('option', { name: 'Norgy' });
    await expect.element(option).toBeInTheDocument();
    expect(sdkMock.searchPerson).toHaveBeenCalledWith({ name: 'Norg', withSharedSpaces: true });
    await expect
      .element(page.elementLocator(option.element().querySelector('img')!))
      .toHaveAttribute('src', expect.stringContaining('/shared-spaces/space-1/people/space-person-norgy/thumbnail'));

    await userEvent.click(option);

    await vi.waitFor(() =>
      expect(modalManager.show).toHaveBeenCalledWith(
        expect.anything(),
        expect.objectContaining({ personToMerge: unnamed, personToBeMergedInto: norgy }),
      ),
    );
    // Declining a picked suggestion must not fall back to renaming the tile to the suggestion's name.
    expect(sdkMock.updatePerson).not.toHaveBeenCalled();
    expect(sdkMock.updateSpacePerson).not.toHaveBeenCalled();
  });

  // #1100: the same-name check used to be skipped for space people, and searched only owned people.
  it('offers to merge a space-primary tile renamed to an existing shared-space name', async () => {
    const norgy = makePerson({
      id: 'space-person-norgy',
      name: 'Norgy',
      isFavorite: undefined,
      primaryProfile: { type: Type.SpacePerson, id: 'space-person-norgy', spaceId: 'space-1' },
    });
    const unnamed = makePerson({
      id: 'space-person-unnamed',
      name: '',
      isFavorite: undefined,
      primaryProfile: { type: Type.SpacePerson, id: 'space-person-unnamed', spaceId: 'space-1' },
    });
    sdkMock.searchPerson.mockResolvedValue([norgy]);
    vi.mocked(modalManager.show).mockResolvedValue(undefined as never);
    await renderPage([norgy, unnamed]);

    const input = await getInputByValue('');
    await userEvent.click(input);
    await userEvent.type(input, 'norgy');
    input.element().dispatchEvent(new FocusEvent('focusout', { bubbles: true }));

    await vi.waitFor(() =>
      expect(sdkMock.searchPerson).toHaveBeenCalledWith({ name: 'norgy', withHidden: true, withSharedSpaces: true }),
    );
    await vi.waitFor(() =>
      expect(modalManager.show).toHaveBeenCalledWith(
        expect.anything(),
        expect.objectContaining({ personToMerge: unnamed, personToBeMergedInto: norgy }),
      ),
    );
  });

  it('blocks inline renames for space-primary rows when the user is a viewer', async () => {
    mockSpaceRole('viewer-space-grid', SharedSpaceRole.Viewer);
    await renderPage([
      makePerson({
        id: 'space-person-2',
        name: 'Shared Alice',
        isFavorite: undefined,
        primaryProfile: { type: Type.SpacePerson, id: 'space-person-2', spaceId: 'viewer-space-grid' },
      }),
    ]);

    await vi.waitFor(() => expect(queryClient.getQueryData(spacesQueryKey)).toBeDefined());
    expect(findInputByValue('Shared Alice')).toBeNull();
    await expect.element(page.getByText('Shared Alice')).toBeInTheDocument();
    expect(sdkMock.getAllSpaces).toHaveBeenCalledOnce();
    expect(sdkMock.getMembers).not.toHaveBeenCalled();
  });

  it('keeps space-primary names editable until the spaces list says the viewer cannot edit', async () => {
    let resolveSpaces!: (spaces: SharedSpaceResponseDto[]) => void;
    sdkMock.getAllSpaces.mockReturnValue(new Promise((resolve) => (resolveSpaces = resolve)));
    await renderPage([
      makePerson({
        id: 'space-person-1',
        name: 'Shared Alice',
        isFavorite: undefined,
        primaryProfile: { type: Type.SpacePerson, id: 'space-person-1', spaceId: 'space-1' },
      }),
    ]);

    await vi.waitFor(() => expect(sdkMock.getAllSpaces).toHaveBeenCalledOnce());
    await getInputByValue('Shared Alice');

    resolveSpaces([makeSpace('space-1', SharedSpaceRole.Viewer)]);

    await vi.waitFor(() => expect(findInputByValue('Shared Alice')).toBeNull());
    await expect.element(page.getByText('Shared Alice')).toBeInTheDocument();
  });

  it.each([SharedSpaceRole.Editor, SharedSpaceRole.Viewer])(
    'offers only favorite on shared-space-only rows, whatever the space role (%s)',
    async (role) => {
      mockSpaceRole('space-1', role);
      await renderPage([
        makePerson({
          id: 'space-person-1',
          name: 'Shared Alice',
          isFavorite: undefined,
          primaryProfile: { type: Type.SpacePerson, id: 'space-person-1', spaceId: 'space-1' },
        }),
      ]);

      await userEvent.hover(page.getByRole('group'));
      await userEvent.click(page.getByLabelText('show_person_options'));

      await expect.element(page.getByText('to_favorite')).toBeInTheDocument();
      await expect.element(page.getByText('hide_person')).not.toBeInTheDocument();
      await expect.element(page.getByText('set_date_of_birth')).not.toBeInTheDocument();
      await expect.element(page.getByText('merge_people')).not.toBeInTheDocument();
    },
  );

  it('favorites a shared-space-only row through the space endpoint', async () => {
    mockSpaceRole('space-1', SharedSpaceRole.Viewer);
    sdkMock.favoriteSpacePerson.mockResolvedValue(undefined as never);
    await renderPage([
      makePerson({
        id: 'space-person-1',
        name: 'Shared Alice',
        isFavorite: undefined,
        primaryProfile: { type: Type.SpacePerson, id: 'space-person-1', spaceId: 'space-1' },
      }),
    ]);

    await userEvent.hover(page.getByRole('group'));
    await userEvent.click(page.getByLabelText('show_person_options'));
    await userEvent.click(page.getByText('to_favorite'));

    await vi.waitFor(() =>
      expect(sdkMock.favoriteSpacePerson).toHaveBeenCalledExactlyOnceWith({
        id: 'space-1',
        personId: 'space-person-1',
      }),
    );
    expect(sdkMock.updatePerson).not.toHaveBeenCalled();
  });

  it('requests the next page at the shared size and merges the rows across the boundary', async () => {
    // The initial load fetched page 1 at PEOPLE_PAGE_SIZE; infinite scroll must continue with the
    // SAME size or the page*size offset would skip or duplicate people across the boundary.
    sdkMock.getAllPeople.mockResolvedValue({
      people: [
        makePerson({ id: 'p3', name: 'Carol', numberOfAssets: 3 }),
        makePerson({ id: 'p4', name: 'Dave', numberOfAssets: 2 }),
      ],
      total: 4,
      hidden: 0,
      hasNextPage: false,
    });

    const { intersect } = await renderPaginatedPage();
    await intersect();

    await vi.waitFor(() => {
      expect(sdkMock.getAllPeople).toHaveBeenCalledWith({
        withHidden: true,
        withSharedSpaces: true,
        page: 2,
        size: PEOPLE_PAGE_SIZE,
        sortBy: PeopleListSortBy.PhotoCount,
      });
    });

    // Page 2's rows are appended to page 1's — all four render, none dropped or duplicated.
    await getInputByValue('Carol');
    await getInputByValue('Dave');
    expect(findInputByValue('Alice')).not.toBeNull();
    expect(findInputByValue('Bob')).not.toBeNull();
    expect(nameInputs()).toHaveLength(4);
  });

  it('requests a page only once while that request is still in flight', async () => {
    // The grid has two independent next-page triggers (the IntersectionObserver and the rAF
    // sentinel re-check) and both are gated on `loading`. Without an in-flight guard the same
    // page is fetched twice, both responses are appended, and the duplicate ids blow up the
    // keyed {#each} — the grid then stops rendering while requests keep firing.
    let resolvePage2: ((value: PeopleResponseDto) => void) | undefined;
    sdkMock.getAllPeople.mockReturnValue(
      new Promise<PeopleResponseDto>((resolve) => {
        resolvePage2 = resolve;
      }),
    );

    const { intersect } = await renderPaginatedPage();
    await intersect();
    await intersect();

    expect(sdkMock.getAllPeople).toHaveBeenCalledTimes(1);

    resolvePage2!({
      people: [
        makePerson({ id: 'p3', name: 'Carol', numberOfAssets: 3 }),
        makePerson({ id: 'p4', name: 'Dave', numberOfAssets: 2 }),
      ],
      total: 4,
      hidden: 0,
      hasNextPage: false,
    });

    await getInputByValue('Carol');
    expect(nameInputs()).toHaveLength(4);
  });

  // A next page requested in the old order can answer after the order changed. Its rows belong to
  // the old order and its page number to the old paging: applying it would append stale rows and
  // skip page 2 of the new order.
  it('drops a next page that answers after the sort changed', async () => {
    let answerStalePage!: (value: Awaited<ReturnType<typeof sdkMock.getAllPeople>>) => void;
    sdkMock.getAllPeople
      .mockImplementationOnce(() => new Promise((resolve) => (answerStalePage = resolve)))
      .mockResolvedValueOnce({
        // As long as the page it replaces, so only the grid's list key tells it the list changed.
        people: [
          makePerson({ id: 'p3', name: 'Carol', numberOfAssets: 3 }),
          makePerson({ id: 'p5', name: 'Erin', numberOfAssets: 1 }),
        ],
        total: 4,
        hidden: 0,
        hasNextPage: true,
      })
      .mockResolvedValueOnce({
        people: [makePerson({ id: 'p4', name: 'Dave', numberOfAssets: 2 })],
        total: 4,
        hidden: 0,
        hasNextPage: false,
      });

    const { intersect } = await renderPaginatedPage();
    await intersect();
    await vi.waitFor(() => expect(sdkMock.getAllPeople).toHaveBeenCalledTimes(1));

    await userEvent.click(page.getByRole('button', { name: 'sort_people_most_photos' }));
    await userEvent.click(page.getByRole('button', { name: 'name' }));
    await getInputByValue('Carol');

    answerStalePage({
      people: [makePerson({ id: 'stale', name: 'Stale', numberOfAssets: 9 })],
      total: 4,
      hidden: 0,
      hasNextPage: true,
    });

    // No new intersection: the sentinel never left the view. The grid has to check it again by
    // itself once the new page 1 has landed.
    await getInputByValue('Dave');
    expect(sdkMock.getAllPeople).toHaveBeenLastCalledWith({
      withHidden: true,
      withSharedSpaces: true,
      page: 2,
      size: PEOPLE_PAGE_SIZE,
      $type: undefined,
      sortBy: PeopleListSortBy.Name,
    });
    expect(sdkMock.getAllPeople).toHaveBeenCalledTimes(3);
    expect(nameValues()).toEqual(['Carol', 'Dave', 'Erin']);
  });

  it('releases the in-flight guard so scrolling keeps paging past the second page', async () => {
    // The guard must gate concurrent requests for the SAME page without wedging the cascade.
    sdkMock.getAllPeople
      .mockResolvedValueOnce({
        people: [makePerson({ id: 'p3', name: 'Carol', numberOfAssets: 3 })],
        total: 4,
        hidden: 0,
        hasNextPage: true,
      })
      .mockResolvedValueOnce({
        people: [makePerson({ id: 'p4', name: 'Dave', numberOfAssets: 2 })],
        total: 4,
        hidden: 0,
        hasNextPage: false,
      });

    const { intersect } = await renderPaginatedPage();
    await intersect();
    await getInputByValue('Carol');

    await intersect();

    await getInputByValue('Dave');
    expect(sdkMock.getAllPeople).toHaveBeenNthCalledWith(2, {
      withHidden: true,
      withSharedSpaces: true,
      page: 3,
      size: PEOPLE_PAGE_SIZE,
      sortBy: PeopleListSortBy.PhotoCount,
    });
    expect(nameInputs()).toHaveLength(4);
  });

  it('renders each person once when the server repeats a row across the page boundary', async () => {
    // OFFSET pagination is not a snapshot: the accessible-people ORDER BY keys on favourite
    // status, name and visible asset count, so a rename or a background face job between page
    // requests can shift the window and re-emit a row that page 1 already returned. That must
    // not wedge the keyed {#each}.
    sdkMock.getAllPeople.mockResolvedValue({
      people: [
        makePerson({ id: 'p2', name: 'Bob', numberOfAssets: 4 }),
        makePerson({ id: 'p3', name: 'Carol', numberOfAssets: 3 }),
      ],
      total: 3,
      hidden: 0,
      hasNextPage: false,
    });

    const { intersect } = await renderPaginatedPage();
    await intersect();

    await getInputByValue('Carol');
    expect(nameValues()).toEqual(['Alice', 'Bob', 'Carol']);
  });

  describe('header', () => {
    const menu = () => page.getByRole('button', { name: 'menu', exact: true });
    const items = () =>
      page
        .getByRole('menuitem')
        .elements()
        .map((item) => item.textContent?.trim());

    beforeEach(() => {
      featureFlagsMock.valueOrUndefined.faceReview = true;
    });

    afterEach(async () => {
      featureFlagsMock.valueOrUndefined.faceReview = false;
      await page.viewport(1280, 720);
    });

    it('keeps Review faces beside the menu where there is room', async () => {
      await page.viewport(1280, 720);
      await renderPage();
      await expect.element(page.getByTestId('face-review-link')).toHaveAttribute('href', '/people/review');
      await menu().click();
      expect(items()).toContain('show_and_hide_people');
      expect(items()).not.toContain('face_review');
    });

    it('moves Review faces into the menu on a phone', async () => {
      await page.viewport(390, 800);
      await renderPage();
      expect(page.getByTestId('face-review-link').query()).toBeNull();
      await menu().click();
      await expect
        .element(page.getByRole('menuitem', { name: 'face_review' }))
        .toHaveAttribute('href', '/people/review');
      expect(items()).toContain('show_and_hide_people');
    });

    it('offers no review while face suggestions are off', async () => {
      featureFlagsMock.valueOrUndefined.faceReview = false;
      await page.viewport(390, 800);
      await renderPage();
      await menu().click();
      expect(items()).toContain('show_and_hide_people');
      expect(items()).not.toContain('face_review');
    });
  });
});
