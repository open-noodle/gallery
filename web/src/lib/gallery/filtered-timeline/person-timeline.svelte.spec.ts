import { reactivePageMock as mockPage } from '#lib/gallery/__mocks__/reactive-page.mock.svelte.ts';
import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { globalSearchManager } from '#lib/managers/global-search-manager.svelte.ts';
import type { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
import { factory } from '#test/unit/factories.ts';
import { AssetVisibility } from '@immich/sdk';
import { flushSync } from 'svelte';
import type { FilteredTimelineController } from './filtered-timeline-controller.svelte';
import { createPersonTimeline, createSpacePersonTimeline } from './person-timeline';
import { createPhotosTimeline } from './photos-timeline';

const { gotoMock } = vi.hoisted(() => ({ gotoMock: vi.fn() }));

vi.mock('$app/navigation', async () => ({
  ...(await import('#test/unit/mocks/app-navigation.ts')),
  goto: gotoMock,
}));
vi.mock('$app/state', async () => {
  const { reactivePageMock } = await import('#lib/gallery/__mocks__/reactive-page.mock.svelte.ts');
  return { page: reactivePageMock };
});
vi.mock('#lib/managers/global-search-manager.svelte.js', () => ({
  globalSearchManager: { registerSearchablePageFilters: vi.fn(() => vi.fn()) },
}));

const timeline = { assetCount: 3, isInitialized: true, months: [{}], isEmptyForOptions: () => false };
const getTimelineManager = () => timeline as unknown as TimelineManager;
const roots: Array<() => void> = [];

const create = (build: () => FilteredTimelineController) => {
  let controller!: FilteredTimelineController;
  roots.push(
    $effect.root(() => {
      controller = build();
    }),
  );
  flushSync();
  return controller;
};

const createPerson = () =>
  create(() =>
    createPersonTimeline({ getPerson: () => ({ id: 'person-1', filterId: 'person:person-1' }), getTimelineManager }),
  );

const createSpacePerson = () =>
  create(() =>
    createSpacePersonTimeline({ getSpaceId: () => 'space-1', getPersonId: () => 'person-1', getTimelineManager }),
  );

beforeEach(() => {
  vi.clearAllMocks();
  sdkMock.getSearchOptions.mockResolvedValue({ people: [] } as never);
  gotoMock.mockImplementation((href: string) => {
    mockPage.url = new URL(href, mockPage.url);
    return Promise.resolve();
  });
});

afterEach(() => {
  for (const cleanup of roots.splice(0)) {
    cleanup();
  }
});

describe('person timeline', () => {
  beforeEach(() => mockPage.reset('https://gallery.test/people/person-1'));

  it('asks for what the page asked before it had filters', () => {
    const controller = createPerson();

    expect(controller.timelineQuery).toEqual({
      visibility: AssetVisibility.Timeline,
      isPersonPage: true,
      personIds: ['person:person-1'],
      withPartners: true,
      withSharedSpaces: true,
      order: 'desc',
    });
    expect(controller.hasActiveFilters).toBe(false);
  });

  it('adds the filters to the person and writes only the filters to the URL', () => {
    const controller = createPerson();

    controller.onFiltersChange({ ...controller.filters, personIds: ['person:bob'], rating: 4 });
    flushSync();

    expect(controller.timelineQuery).toMatchObject({ personIds: ['person:person-1', 'person:bob'], rating: 4 });
    expect(controller.activeFilterCount).toBe(2);
    expect(mockPage.url.pathname).toBe('/people/person-1');
    expect(mockPage.url.search).toContain('bob');
    expect(mockPage.url.search).not.toContain('person-1');
  });

  it('does not count the page person in the URL as a filter', () => {
    const controller = createPerson();
    controller.onFiltersChange({ ...controller.filters, personIds: ['person-1', 'person:person-1', 'person:bob'] });
    flushSync();

    expect(controller.filters.personIds).toEqual(['person:bob']);
    expect(controller.timelineQuery.personIds).toEqual(['person:person-1', 'person:bob']);
  });

  it('restores the filters from the URL and drops them for a link without any', () => {
    const controller = createPerson();
    controller.onFiltersChange({ ...controller.filters, rating: 5 });
    flushSync();
    const filteredUrl = mockPage.url.href;

    mockPage.url = new URL('https://gallery.test/people/person-2');
    flushSync();
    expect(controller.hasActiveFilters).toBe(false);

    mockPage.url = new URL(filteredUrl);
    flushSync();
    expect(controller.filters.rating).toBe(5);
  });

  it('collects the filtered photos of the person only', () => {
    const controller = createPerson();
    const terms = controller.config.collectTerms!({ ...controller.filters, personIds: ['person:bob'], rating: 3 }, '');

    expect(terms).toMatchObject({
      personIds: ['person:person-1', 'person:bob'],
      rating: 3,
      visibility: AssetVisibility.Timeline,
      withSharedSpaces: true,
    });
  });
});

describe('space person timeline', () => {
  beforeEach(() => mockPage.reset('https://gallery.test/spaces/space-1/people/person-1'));

  it('collects the filtered photos of the person inside the space only', () => {
    const controller = createSpacePerson();
    const terms = controller.config.collectTerms!({ ...controller.filters, personIds: ['bob'], rating: 3 }, '');

    expect(terms).toMatchObject({ spaceId: 'space-1', spacePersonIds: ['person-1', 'bob'], rating: 3 });
    expect(terms).not.toHaveProperty('personIds');
  });

  it('stays in the space, with the person in the list the server reads', () => {
    const controller = createSpacePerson();
    controller.onFiltersChange({ ...controller.filters, personIds: ['bob'], isFavorite: true });
    flushSync();

    expect(controller.timelineQuery).toMatchObject({
      spaceId: 'space-1',
      spacePersonIds: ['person-1', 'bob'],
      isFavorite: true,
      withStacked: true,
    });
    expect(controller.timelineQuery).not.toHaveProperty('spacePersonId');
  });
});

// A search from here opens Photos, which does not know the ids of a space's people.
it.each([
  { name: "a person's page", url: '/people/person-1', build: createPerson },
  { name: "a space person's page", url: '/spaces/space-1/people/person-1', build: createSpacePerson },
])('$name keeps its filters out of the search', ({ url, build }) => {
  mockPage.reset(`https://gallery.test${url}`);
  const controller = build();
  controller.onFiltersChange({ ...controller.filters, personIds: ['person-2'], rating: 4 });
  flushSync();

  expect(vi.mocked(globalSearchManager.registerSearchablePageFilters).mock.lastCall?.[0]()).toBeUndefined();
});

it('Photos hands its filters to the search', () => {
  authManager.setUser(factory.user({ id: 'me' }));
  mockPage.reset('https://gallery.test/photos');
  const controller = create(() => createPhotosTimeline(getTimelineManager));
  controller.onFiltersChange({ ...controller.filters, rating: 4 });
  flushSync();

  expect(vi.mocked(globalSearchManager.registerSearchablePageFilters).mock.lastCall?.[0]()).toMatchObject({
    rating: 4,
  });
});
