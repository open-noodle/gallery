import TestWrapper from '#lib/components/TestWrapper.svelte';
import { clearPeopleFaceStatisticsInfoCache } from '#lib/components/people/people-face-statistics-info-cache.ts';
import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import { privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
import { PeopleSortBy, peopleViewSettings } from '#lib/gallery/stores/preferences.store.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { factory } from '#test/unit/factories.ts';
import {
  RepresentativeFaceSource,
  SharedSpaceRole,
  type SharedSpaceMemberResponseDto,
  type SharedSpacePeopleStatisticsResponseDto,
  type SharedSpacePersonResponseDto,
  type SharedSpaceResponseDto,
} from '@immich/sdk';
import { modalManager, toastManager } from '@immich/ui';
import type { Component } from 'svelte';
import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import SpacePeoplePage from './+page.svelte';

const { gotoMock, pageStore, featureFlagsMock } = vi.hoisted(() => {
  let pageValue = {
    url: new URL('http://localhost/spaces/space-1/people'),
    route: { id: '/(user)/spaces/[spaceId]/people' },
  };

  return {
    gotoMock: vi.fn(),
    pageStore: {
      setUrl: (url: string) => {
        pageValue = { ...pageValue, url: new URL(url) };
      },
      subscribe: (run: (value: typeof pageValue) => void) => {
        run(pageValue);
        return () => {};
      },
    },
    featureFlagsMock: { value: { peopleStatistics: true } },
  };
});

vi.mock('$app/navigation', async () => ({
  ...(await import('#test/unit/mocks/app-navigation.ts')),
  goto: gotoMock,
}));
vi.mock('$app/stores', () => ({ page: pageStore }));
vi.mock('#lib/managers/feature-flags-manager.svelte.js', () => ({
  featureFlagsManager: featureFlagsMock,
}));

vi.mock('@immich/ui', async (importOriginal) => {
  const original = await importOriginal<typeof import('@immich/ui')>();
  return {
    ...original,
    modalManager: { show: vi.fn(), showDialog: vi.fn() },
    toastManager: { primary: vi.fn(), success: vi.fn(), warning: vi.fn(), danger: vi.fn() },
  };
});

function makeSpacePerson(overrides: Partial<SharedSpacePersonResponseDto> = {}): SharedSpacePersonResponseDto {
  return {
    id: 'space-person-1',
    spaceId: 'space-1',
    name: 'Alice',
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

function renderPage(
  people: SharedSpacePersonResponseDto[],
  peopleStatistics?: SharedSpacePeopleStatisticsResponseDto,
  role: SharedSpaceRole = SharedSpaceRole.Editor,
) {
  peopleStatistics ??= {
    total: people.length,
    hidden: people.filter((person) => person.isHidden).length,
    detectedFaceCount: 0,
  };

  const space: SharedSpaceResponseDto = {
    id: 'space-1',
    name: 'Test Space',
    createdAt: '2026-01-01T00:00:00.000Z',
    updatedAt: '2026-01-01T00:00:00.000Z',
    ownerId: 'owner-user-id',
    createdById: 'owner-user-id',
    description: '',
    slug: null,
    isPublic: false,
    publicSlug: null,
    allowDownload: true,
    showMetadata: true,
    showExif: true,
    password: null,
    expiresAt: null,
    assets: [],
    albumId: null,
    assetCount: people.length,
    faceRecognitionEnabled: true,
    petsEnabled: true,
  } as SharedSpaceResponseDto;
  const members: SharedSpaceMemberResponseDto[] = [
    {
      userId: 'current-user-id',
      email: 'user@example.com',
      name: 'Current User',
      role,
      showInTimeline: false,
      sharePersonMetadata: true,
      joinedAt: '2026-01-01T00:00:00.000Z',
    },
  ];

  const props = {
    data: {
      space,
      members,
      people,
      peopleStatistics,
      // v3.2.0 added this to the loader's payload, and `canManageVisibility` gates the
      // show-and-hide affordance on it. Computed the way `+page.ts` computes it, so a fixture with
      // people keeps offering the visibility manager these tests drive.
      hasSpacePeople: people.length > 0 || (peopleStatistics?.total ?? 0) > 0,
      meta: { title: 'Test Space - People' },
    },
  };

  // The page no longer renders UserPageLayout (which provided the Tooltip context); the shell layout
  // does. TestWrapper supplies the TooltipProvider the people grid's menus rely on.
  return render(TestWrapper as Component<{ component: typeof SpacePeoplePage; componentProps: typeof props }>, {
    component: SpacePeoplePage,
    componentProps: props,
  });
}

/** Mirrors the page's own PAGE_SIZE — a short first page never offers a second one. */
const PAGE_SIZE = 100;

/**
Renders the page with a full first page loaded (so the grid offers a next page) and hands back a
trigger that reports the infinite-scroll sentinel as intersecting, so pagination can be driven
deterministically. Mirrors the global people page's helper of the same name.
*/
async function renderPaginatedPage(people: SharedSpacePersonResponseDto[]) {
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

  const rendered = await renderPage(people);

  const intersect = async () => {
    await vi.waitFor(() => expect(observedSentinel).toBeDefined());
    intersectionCallback?.(
      [{ target: observedSentinel, isIntersecting: true } as IntersectionObserverEntry],
      {} as IntersectionObserver,
    );
  };

  return { ...rendered, intersect };
}

describe('Space people page', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    peopleViewSettings.set({ sortBy: PeopleSortBy.PhotoCount });
    clearPeopleFaceStatisticsInfoCache();
    authManager.setUser(factory.user({ id: 'current-user-id' }));
    authManager.setPreferences(factory.preferences());
    pageStore.setUrl('http://localhost/spaces/space-1/people');
    gotoMock.mockResolvedValue(undefined);
    featureFlagsMock.value.peopleStatistics = true;
  });

  it('renders people by photo count by default, named before unnamed', async () => {
    await renderPage([
      makeSpacePerson({ id: 'space-person-unnamed-low', name: '', assetCount: 1 }),
      makeSpacePerson({ id: 'space-person-zoe', name: 'Zoe', assetCount: 99 }),
      makeSpacePerson({ id: 'space-person-unnamed-high', name: '', assetCount: 20 }),
      makeSpacePerson({ id: 'space-person-alice', name: 'Alice', assetCount: 1 }),
    ]);

    expect(
      page
        .getByPlaceholder('add_a_name')
        .elements()
        .map((input) => (input as HTMLInputElement).value),
    ).toEqual(['Zoe', 'Alice', '', '']);
    expect(
      [...document.querySelectorAll<HTMLAnchorElement>('a[href^="/spaces/space-1/people/"]')].map((link) => {
        const url = new URL(link.href);
        return url.pathname;
      }),
    ).toEqual([
      '/spaces/space-1/people/space-person-zoe',
      '/spaces/space-1/people/space-person-alice',
      '/spaces/space-1/people/space-person-unnamed-high',
      '/spaces/space-1/people/space-person-unnamed-low',
    ]);
  });

  it('orders people alphabetically when the people sort preference is Name', async () => {
    peopleViewSettings.set({ sortBy: PeopleSortBy.Name });
    await renderPage([
      makeSpacePerson({ id: 'space-person-zoe', name: 'Zoe', assetCount: 99 }),
      makeSpacePerson({ id: 'space-person-alice', name: 'Alice', assetCount: 1 }),
    ]);

    expect(
      page
        .getByPlaceholder('add_a_name')
        .elements()
        .map((input) => (input as HTMLInputElement).value),
    ).toEqual(['Alice', 'Zoe']);
  });

  // A lock reloads the route data, but the page takes it in only when the Space changes: Dora, seen only on a private
  // photo, stayed on the page until a reload.
  it('fetches the people again when a lock or an unlock changes who is in the list', async () => {
    const alice = makeSpacePerson({ id: 'space-person-alice', name: 'Alice', assetCount: 4 });
    await renderPage([makeSpacePerson({ id: 'space-person-dora', name: 'Dora', assetCount: 1 }), alice]);
    sdkMock.getSpacePeople.mockResolvedValue([alice]);
    sdkMock.getSpacePeopleStatistics.mockResolvedValue({ total: 1, hidden: 0, detectedFaceCount: 0 });

    privateMode.reloadViews();

    await expect
      .poll(() =>
        page
          .getByPlaceholder('add_a_name')
          .elements()
          .map((input) => (input as HTMLInputElement).value),
      )
      .toEqual(['Alice']);
  });

  it('loads person thumbnails without the deferred queue used by visibility management', async () => {
    class NeverIntersectingObserver {
      observe = vi.fn();
      disconnect = vi.fn();
      unobserve = vi.fn();
    }
    vi.stubGlobal('IntersectionObserver', NeverIntersectingObserver);

    await renderPage([makeSpacePerson({ id: 'space-person-alice', name: 'Alice' })]);

    expect(page.getByTitle('Alice').element().getAttribute('src')).toContain(
      '/shared-spaces/space-1/people/space-person-alice/thumbnail?updatedAt=2026-01-02T00%3A00%3A00.000Z',
    );
  });

  it('moves a newly named person into alphabetical order', async () => {
    const bob = makeSpacePerson({ id: 'space-person-bob', name: 'Bob' });
    const unnamed = makeSpacePerson({ id: 'space-person-unnamed', name: '' });
    const renamed = makeSpacePerson({ id: 'space-person-unnamed', name: 'Aaron' });
    sdkMock.updateSpacePerson.mockResolvedValue(renamed);
    sdkMock.getSpacePeople.mockResolvedValue([renamed, bob]);

    await renderPage([bob, unnamed]);
    const inputs = page.getByPlaceholder('add_a_name').elements();
    expect(inputs).toHaveLength(2);
    expect(inputs[0]).toHaveValue('Bob');
    expect(inputs[1]).toHaveValue('');

    await userEvent.click(inputs[1]);
    await userEvent.type(inputs[1], 'Aaron');
    inputs[1].dispatchEvent(new FocusEvent('focusout', { bubbles: true }));

    await vi.waitFor(() => {
      expect(sdkMock.updateSpacePerson).toHaveBeenCalledWith({
        id: 'space-1',
        personId: 'space-person-unnamed',
        sharedSpacePersonUpdateDto: { name: 'Aaron' },
      });
    });
    // Name lookups (suggestions, the same-name check) are expected; a full-list refresh is not.
    for (const [query] of sdkMock.getSpacePeople.mock.calls) {
      expect(query).toHaveProperty('name');
    }

    const updatedInputs = page.getByPlaceholder('add_a_name').elements();
    expect(updatedInputs[0]).toHaveValue('Aaron');
    expect(updatedInputs[1]).toHaveValue('Bob');
  });

  // The space twin of the global people page's "server repeats a row across the page boundary"
  // case. OFFSET pagination is not a snapshot: `getSpacePeople` orders by hidden state, name and
  // asset count, and `recountPersons` runs on every face attach/detach — so an editor naming a
  // face in this very space between the two requests shifts the window and re-emits a row page 1
  // already returned. A repeated key throws `each_key_duplicate`, and the grid then stops
  // rendering for the rest of the session while scrolling keeps firing requests.
  it('renders each person once when the space read repeats a row across the page boundary', async () => {
    const firstPage = Array.from({ length: PAGE_SIZE }, (_, index) =>
      makeSpacePerson({
        id: `space-person-${index}`,
        name: `Person ${String(index).padStart(3, '0')}`,
        assetCount: PAGE_SIZE - index,
      }),
    );
    sdkMock.getSpacePeople.mockResolvedValue([
      firstPage.at(-1)!,
      makeSpacePerson({ id: 'space-person-new', name: 'Newcomer', assetCount: 1 }),
    ]);

    const { intersect } = await renderPaginatedPage(firstPage);
    await intersect();

    await expect
      .poll(() =>
        page
          .getByPlaceholder('add_a_name')
          .elements()
          .map((input) => (input as HTMLInputElement).value),
      )
      .toContain('Newcomer');
    expect(page.getByPlaceholder('add_a_name').elements()).toHaveLength(PAGE_SIZE + 1);
  });

  // Merging by id and paging by `people.length` cannot both be right: the merge drops the rows the
  // server repeated, so the kept-row count falls behind the number of rows the server actually
  // served, while OFFSET counts what it served. Paging on the kept count re-requests every dropped
  // row on the following page -- and a page that is entirely duplicates does not advance the count
  // at all, so `hasMore` stays true and the sentinel re-fires the identical request forever.
  it('advances the page offset by the rows the server returned, not by the rows it kept', async () => {
    const firstPage = Array.from({ length: PAGE_SIZE }, (_, index) =>
      makeSpacePerson({ id: `space-person-${index}`, name: `Person ${String(index).padStart(3, '0')}` }),
    );
    const secondPage = [
      firstPage.at(-1)!,
      ...Array.from({ length: PAGE_SIZE - 1 }, (_, index) =>
        makeSpacePerson({ id: `space-person-second-${index}`, name: `Second ${String(index).padStart(3, '0')}` }),
      ),
    ];
    sdkMock.getSpacePeople.mockResolvedValueOnce(secondPage).mockResolvedValue([]);

    const { intersect } = await renderPaginatedPage(firstPage);
    await intersect();

    await vi.waitFor(() =>
      expect(sdkMock.getSpacePeople).toHaveBeenCalledWith(expect.objectContaining({ offset: PAGE_SIZE })),
    );

    await intersect();

    await vi.waitFor(() => expect(sdkMock.getSpacePeople).toHaveBeenCalledTimes(2));
    expect(sdkMock.getSpacePeople).toHaveBeenLastCalledWith(expect.objectContaining({ offset: 2 * PAGE_SIZE }));
  });

  // The visibility manager pages the same read into a second keyed grid of its own, so it carries
  // the same exposure as the page behind it — and it is the more likely of the two to be open while
  // someone else edits, since hiding people is what a space editor does after a naming session.
  it('renders each person once in the visibility manager when the read repeats a row', async () => {
    const firstPage = Array.from({ length: PAGE_SIZE }, (_, index) =>
      makeSpacePerson({
        id: `space-person-${index}`,
        name: `Person ${String(index).padStart(3, '0')}`,
        assetCount: PAGE_SIZE - index,
      }),
    );
    // Keyed off the request rather than call order: the page's own grid pages independently, so
    // which of the two lists asks first is not something this test should depend on.
    sdkMock.getSpacePeople.mockImplementation(({ withHidden, offset }) => {
      if (!withHidden) {
        return Promise.resolve([]);
      }
      return Promise.resolve(
        offset ? [firstPage.at(-1)!, makeSpacePerson({ id: 'space-person-new', name: 'Newcomer' })] : firstPage,
      );
    });

    const { intersect } = await renderPaginatedPage(firstPage);
    await userEvent.click(page.getByText('show_and_hide_people'));
    await expect.element(page.getByTestId('visibility-person-space-person-0')).toBeInTheDocument();

    await intersect();

    await expect.element(page.getByTestId('visibility-person-space-person-new')).toBeInTheDocument();
    expect(page.getByTestId(/^visibility-person-/).elements()).toHaveLength(PAGE_SIZE + 1);
  });

  // #1099: the tile's "Add a name" field had no suggestions, so an existing identity was only
  // reachable by typing its exact name.
  it('suggests existing space people while typing a name and merges into the one picked', async () => {
    const norgy = makeSpacePerson({ id: 'space-person-norgy', name: 'Norgy' });
    const unnamed = makeSpacePerson({ id: 'space-person-unnamed', name: '' });
    sdkMock.getSpacePeople.mockResolvedValue([norgy]);
    sdkMock.mergeSpacePeople.mockResolvedValue(undefined as never);
    vi.mocked(modalManager.showDialog as (...args: unknown[]) => Promise<boolean>).mockResolvedValue(true);
    await renderPage([norgy, unnamed]);
    const input = page.getByPlaceholder('add_a_name').elements()[1];
    await userEvent.click(input);
    await userEvent.type(input, 'Norg');

    await expect.element(page.getByRole('option', { name: 'Norgy' })).toBeInTheDocument();
    const option = page.getByRole('option', { name: 'Norgy' }).element();
    expect(option.querySelector('img')).toHaveAttribute(
      'src',
      expect.stringContaining('/shared-spaces/space-1/people/space-person-norgy/thumbnail'),
    );
    expect(sdkMock.getSpacePeople).toHaveBeenCalledWith(
      expect.objectContaining({ id: 'space-1', name: 'Norg', named: true }),
    );

    await userEvent.click(option);

    await vi.waitFor(() =>
      expect(sdkMock.mergeSpacePeople).toHaveBeenCalledWith({
        id: 'space-1',
        personId: 'space-person-norgy',
        sharedSpacePersonMergeDto: { ids: ['space-person-unnamed'] },
      }),
    );
    expect(sdkMock.updateSpacePerson).not.toHaveBeenCalled();
  });

  it('offers a viewer only favorite, and favorites through the space endpoint', async () => {
    sdkMock.favoriteSpacePerson.mockResolvedValue(undefined as never);
    const alice = makeSpacePerson({ id: 'space-person-alice', name: 'Alice' });
    await renderPage([alice], { total: 1, hidden: 0, detectedFaceCount: 0 }, SharedSpaceRole.Viewer);

    await userEvent.hover(page.getByRole('group'));
    await userEvent.click(page.getByLabelText('show_person_options'));

    await expect.element(page.getByText('hide_person')).not.toBeInTheDocument();
    await expect.element(page.getByText('merge_people')).not.toBeInTheDocument();
    await expect.element(page.getByText('set_date_of_birth')).not.toBeInTheDocument();

    await userEvent.click(page.getByText('to_favorite'));

    await vi.waitFor(() =>
      expect(sdkMock.favoriteSpacePerson).toHaveBeenCalledExactlyOnceWith({
        id: 'space-1',
        personId: 'space-person-alice',
      }),
    );
  });

  it('unfavorites a favorited person and pins favorites first', async () => {
    sdkMock.unfavoriteSpacePerson.mockResolvedValue(undefined as never);
    const zed = makeSpacePerson({ id: 'space-person-zed', name: 'Zed', assetCount: 1, isFavorite: true });
    const amy = makeSpacePerson({ id: 'space-person-amy', name: 'Amy', assetCount: 50 });
    await renderPage([amy, zed]);

    expect(
      page
        .getByPlaceholder('add_a_name')
        .elements()
        .map((input) => (input as HTMLInputElement).value),
    ).toEqual(['Zed', 'Amy']);

    await userEvent.hover(page.getByRole('group').first());
    await userEvent.click(page.getByLabelText('show_person_options').first());
    await userEvent.click(page.getByText('unfavorite'));

    await vi.waitFor(() =>
      expect(sdkMock.unfavoriteSpacePerson).toHaveBeenCalledExactlyOnceWith({
        id: 'space-1',
        personId: 'space-person-zed',
      }),
    );
  });

  it('picks a suggestion with the keyboard', async () => {
    const norgy = makeSpacePerson({ id: 'space-person-norgy', name: 'Norgy' });
    const unnamed = makeSpacePerson({ id: 'space-person-unnamed', name: '' });
    sdkMock.getSpacePeople.mockResolvedValue([norgy]);
    sdkMock.mergeSpacePeople.mockResolvedValue(undefined as never);
    vi.mocked(modalManager.showDialog as (...args: unknown[]) => Promise<boolean>).mockResolvedValue(true);
    await renderPage([norgy, unnamed]);
    const input = page.getByPlaceholder('add_a_name').elements()[1];
    await userEvent.click(input);
    await userEvent.type(input, 'Norg');
    await expect.element(page.getByRole('option', { name: 'Norgy' })).toBeInTheDocument();
    await userEvent.keyboard('{ArrowDown}{Enter}');

    await vi.waitFor(() =>
      expect(sdkMock.mergeSpacePeople).toHaveBeenCalledWith(
        expect.objectContaining({ personId: 'space-person-norgy' }),
      ),
    );
    expect(sdkMock.updateSpacePerson).not.toHaveBeenCalled();
  });

  it('leaves the name unchanged when the merge for a picked suggestion is declined', async () => {
    const norgy = makeSpacePerson({ id: 'space-person-norgy', name: 'Norgy' });
    const unnamed = makeSpacePerson({ id: 'space-person-unnamed', name: '' });
    sdkMock.getSpacePeople.mockResolvedValue([norgy]);
    vi.mocked(modalManager.showDialog as (...args: unknown[]) => Promise<boolean>).mockResolvedValue(false);
    await renderPage([norgy, unnamed]);
    const input = page.getByPlaceholder('add_a_name').elements()[1];
    await userEvent.click(input);
    await userEvent.type(input, 'Norg');
    await userEvent.click(page.getByRole('option', { name: 'Norgy' }));

    await vi.waitFor(() => expect(modalManager.showDialog).toHaveBeenCalled());
    expect(sdkMock.mergeSpacePeople).not.toHaveBeenCalled();
    expect(sdkMock.updateSpacePerson).not.toHaveBeenCalled();
    expect(page.getByPlaceholder('add_a_name').elements()[1]).toHaveValue('');
  });

  // #1100: typing an existing name exactly, without picking it, renamed straight through.
  it('offers to merge when the typed name already belongs to another space person', async () => {
    const norgy = makeSpacePerson({ id: 'space-person-norgy', name: 'Norgy' });
    const unnamed = makeSpacePerson({ id: 'space-person-unnamed', name: '' });
    sdkMock.getSpacePeople.mockResolvedValue([norgy]);
    sdkMock.mergeSpacePeople.mockResolvedValue(undefined as never);
    vi.mocked(modalManager.showDialog as (...args: unknown[]) => Promise<boolean>).mockResolvedValue(true);
    await renderPage([norgy, unnamed]);
    const input = page.getByPlaceholder('add_a_name').elements()[1];
    await userEvent.click(input);
    await userEvent.type(input, 'NORGY');
    input.dispatchEvent(new FocusEvent('focusout', { bubbles: true }));

    await vi.waitFor(() =>
      expect(sdkMock.mergeSpacePeople).toHaveBeenCalledWith({
        id: 'space-1',
        personId: 'space-person-norgy',
        sharedSpacePersonMergeDto: { ids: ['space-person-unnamed'] },
      }),
    );
    expect(sdkMock.updateSpacePerson).not.toHaveBeenCalled();
  });

  // With cross-owner merges off (the default), an editor's merge of the admin's people is refused.
  // The user asked for a merge, so falling back to the rename would create the duplicate anyway.
  it('does not rename when the merge for a typed existing name is blocked', async () => {
    vi.mocked(sdkMock.isHttpError).mockImplementation((error) => !!(error as { __http?: boolean })?.__http);
    const norgy = makeSpacePerson({ id: 'space-person-norgy', name: 'Norgy' });
    const unnamed = makeSpacePerson({ id: 'space-person-unnamed', name: '' });
    sdkMock.getSpacePeople.mockResolvedValue([norgy]);
    sdkMock.mergeSpacePeople.mockRejectedValueOnce({
      __http: true,
      status: 403,
      data: { code: 'cross_owner_merge_blocked', message: 'An administrator can enable it.' },
      message: 'raw',
    });
    vi.mocked(modalManager.showDialog as (...args: unknown[]) => Promise<boolean>).mockResolvedValue(true);
    await renderPage([norgy, unnamed]);
    const input = page.getByPlaceholder('add_a_name').elements()[1];
    await userEvent.click(input);
    await userEvent.type(input, 'norgy');
    input.dispatchEvent(new FocusEvent('focusout', { bubbles: true }));

    await vi.waitFor(() => expect(toastManager.danger).toHaveBeenCalled());
    // The fallback rename, if any, runs after the toast; let it land before asserting it did not.
    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(sdkMock.mergeSpacePeople).toHaveBeenCalledTimes(1);
    expect(sdkMock.updateSpacePerson).not.toHaveBeenCalled();
  });
});
