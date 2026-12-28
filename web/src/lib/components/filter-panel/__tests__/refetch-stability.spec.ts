import { createRawSnippet } from 'svelte';
import { init, register, waitLocale } from 'svelte-i18n';
import { render } from 'vitest-browser-svelte';
import { userEvent } from 'vitest/browser';
import CameraFilter from '../camera-filter.svelte';
import { createFilterState, type FilterSuggestionsResponse } from '../filter-panel';
import FilterPanel from '../filter-panel.svelte';
import FilterSection from '../filter-section.svelte';
import LocationFilter from '../location-filter.svelte';
import TagsFilter from '../tags-filter.svelte';

// A filter change refetches the panel's lists. Until the new data lands the old data stays on screen:
// emptying a list first makes everything below it jump.

beforeAll(async () => {
  register('en-US', () => import('#i18n/en.json'));
  await init({ fallbackLocale: 'en-US' });
  await waitLocale('en-US');
});

const deferred = () => {
  let resolve!: (value: string[]) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<string[]>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
};

describe('location cities across a refetch', () => {
  const setup = async () => {
    const next = deferred();
    const onCityFetch = vi.fn().mockResolvedValueOnce(['Berlin', 'Munich']).mockReturnValue(next.promise);
    const props = {
      countries: ['Germany'],
      selectedCountry: 'Germany',
      selectedCity: 'Berlin',
      onCityFetch,
      onSelectionChange: vi.fn(),
    };
    const screen = await render(LocationFilter, { props: { ...props, context: { takenAfter: 'a' } } });
    await expect.element(screen.getByTestId('location-city-Munich')).toBeInTheDocument();
    await screen.rerender({ ...props, context: { takenAfter: 'b' } });
    await vi.waitFor(() => expect(onCityFetch).toHaveBeenCalledTimes(2));
    return { screen, next };
  };

  it('keeps the old cities until the new ones arrive', async () => {
    const { screen, next } = await setup();

    expect(screen.getByTestId('location-city-Munich').query()).not.toBeNull();

    next.resolve(['Berlin', 'Hamburg']);
    await expect.element(screen.getByTestId('location-city-Hamburg')).toBeInTheDocument();
    expect(screen.getByTestId('location-city-Munich').query()).toBeNull();
  });

  it('drops the old cities when the refetch fails', async () => {
    const { screen, next } = await setup();

    next.reject(new Error('offline'));

    await expect.element(screen.getByTestId('location-city-Munich')).not.toBeInTheDocument();
  });
});

describe('an opened city list across a refetch', () => {
  it('stays opened', async () => {
    const cities = Array.from({ length: 14 }, (_, i) => `City ${10 + i}`);
    const props = {
      countries: ['Germany'],
      selectedCountry: 'Germany',
      selectedCity: 'City 10',
      onCityFetch: vi.fn().mockResolvedValue(cities),
      onSelectionChange: vi.fn(),
    };
    const screen = await render(LocationFilter, { props: { ...props, context: { takenAfter: 'a' } } });
    await userEvent.click(screen.getByTestId('location-city-show-more-Germany'));

    await screen.rerender({ ...props, context: { takenAfter: 'b' } });
    await vi.waitFor(() => expect(props.onCityFetch).toHaveBeenCalledTimes(2));

    await expect.element(screen.getByTestId('location-city-City 23')).toBeInTheDocument();
  });
});

describe('camera models across a refetch', () => {
  const rerenderWith = async (onModelFetch: (make: string) => Promise<string[]>) => {
    const props = {
      makes: ['Canon'],
      selectedMake: 'Canon',
      selectedModel: 'EOS R5',
      onModelFetch,
      onSelectionChange: vi.fn(),
    };
    const screen = await render(CameraFilter, { props: { ...props, context: { takenAfter: 'a' } } });
    return { screen, rerender: (takenAfter: string) => screen.rerender({ ...props, context: { takenAfter } }) };
  };

  it('ignores an answer that a later filter change superseded', async () => {
    const slow = deferred();
    const onModelFetch = vi
      .fn()
      .mockResolvedValueOnce(['EOS R5'])
      .mockReturnValueOnce(slow.promise)
      .mockResolvedValue(['EOS R5', 'EOS R8']);
    const { screen, rerender } = await rerenderWith(onModelFetch);
    await expect.element(screen.getByTestId('camera-model-EOS R5')).toBeInTheDocument();

    await rerender('b');
    await vi.waitFor(() => expect(onModelFetch).toHaveBeenCalledTimes(2));
    await rerender('c');
    await expect.element(screen.getByTestId('camera-model-EOS R8')).toBeInTheDocument();
    slow.resolve(['EOS R5', 'EOS R6']);
    await slow.promise;

    expect(screen.getByTestId('camera-model-EOS R6').query()).toBeNull();
  });

  it('drops the old models when the refetch fails', async () => {
    const next = deferred();
    const onModelFetch = vi.fn().mockResolvedValueOnce(['EOS R5', 'EOS R6']).mockReturnValue(next.promise);
    const { screen, rerender } = await rerenderWith(onModelFetch);
    await expect.element(screen.getByTestId('camera-model-EOS R6')).toBeInTheDocument();
    await rerender('b');
    await vi.waitFor(() => expect(onModelFetch).toHaveBeenCalledTimes(2));

    next.reject(new Error('offline'));

    await expect.element(screen.getByTestId('camera-model-EOS R6')).not.toBeInTheDocument();
  });

  it('keeps the old models until the new ones arrive', async () => {
    const next = deferred();
    const onModelFetch = vi.fn().mockResolvedValueOnce(['EOS R5']).mockReturnValue(next.promise);
    const props = {
      makes: ['Canon'],
      selectedMake: 'Canon',
      selectedModel: 'EOS R5',
      onModelFetch,
      onSelectionChange: vi.fn(),
    };
    const screen = await render(CameraFilter, { props: { ...props, context: { takenAfter: 'a' } } });
    await expect.element(screen.getByTestId('camera-model-EOS R5')).toBeInTheDocument();
    const calls = onModelFetch.mock.calls.length;

    await screen.rerender({ ...props, context: { takenAfter: 'b' } });
    await vi.waitFor(() => expect(onModelFetch.mock.calls.length).toBeGreaterThan(calls));

    expect(screen.getByTestId('camera-model-EOS R5').query()).not.toBeNull();
    next.resolve(['EOS R5', 'EOS R6']);
    await expect.element(screen.getByTestId('camera-model-EOS R6')).toBeInTheDocument();
  });

  it('never shows one make the models of another', async () => {
    const next = deferred();
    const onModelFetch = vi.fn().mockResolvedValueOnce(['EOS R5']).mockReturnValue(next.promise);
    const screen = await render(CameraFilter, {
      makes: ['Canon', 'Sony'],
      onModelFetch,
      onSelectionChange: vi.fn(),
    });
    await userEvent.click(screen.getByTestId('camera-make-Canon'));
    await expect.element(screen.getByTestId('camera-model-EOS R5')).toBeInTheDocument();

    await userEvent.click(screen.getByTestId('camera-make-Sony'));

    expect(screen.getByTestId('camera-model-EOS R5').query()).toBeNull();
  });
});

describe('a refetch that changes the list length', () => {
  const tags = (count: number) => Array.from({ length: count }, (_, i) => ({ id: `t${i}`, name: `Tag ${i}` }));

  it('keeps the tags the reader asked to see and the search they typed', async () => {
    const props = { selectedIds: [], onSelectionChange: vi.fn() };
    const screen = await render(TagsFilter, { ...props, tags: tags(30) });
    await userEvent.click(screen.getByTestId('tags-show-more'));
    await screen.rerender({ ...props, tags: tags(25) });
    await expect.element(screen.getByTestId('tags-item-t24')).toBeInTheDocument();

    await userEvent.fill(screen.getByTestId('tags-search-input'), 'Tag 2');
    await screen.rerender({ ...props, tags: tags(24) });

    await expect.element(screen.getByTestId('tags-search-input')).toHaveValue('Tag 2');
  });

  it('keeps the countries the reader asked to see and the search they typed', async () => {
    const countries = (count: number) => Array.from({ length: count }, (_, i) => `Country ${10 + i}`);
    const props = { onCityFetch: vi.fn().mockResolvedValue([]), onSelectionChange: vi.fn() };
    const screen = await render(LocationFilter, { ...props, countries: countries(30) });
    await userEvent.click(screen.getByTestId('location-show-more'));
    await screen.rerender({ ...props, countries: countries(25) });
    await expect.element(screen.getByTestId('location-country-Country 34')).toBeInTheDocument();

    await userEvent.fill(screen.getByTestId('location-search-input'), 'Country 2');
    await screen.rerender({ ...props, countries: countries(24) });

    await expect.element(screen.getByTestId('location-search-input')).toHaveValue('Country 2');
  });
});

describe('dimming while refetching', () => {
  it('waits long enough that a quick refetch never dims the section', async () => {
    const screen = await render(FilterSection, {
      title: 'Tags',
      testId: 'tags',
      refetching: true,
      children: createRawSnippet(() => ({ render: () => '<span>content</span>' })),
    });

    const content = screen.container.querySelector('.filter-section-content')!;

    expect(getComputedStyle(content).transitionDelay).toBe('0.5s');

    await screen.rerender({ refetching: false });

    expect(getComputedStyle(content).transitionDelay).toBe('0s');
  });
});

describe('a section emptied by a filter that is then removed', () => {
  const suggestions = (people: Array<{ id: string; name: string }>): FilterSuggestionsResponse => ({
    countries: [],
    cameraMakes: [],
    tags: [],
    people,
    ratings: [5],
    mediaTypes: ['IMAGE'],
    hasUnnamedPeople: false,
    hasFavorites: false,
    hasAssetsInAlbum: false,
    hasAssetsNotInAlbum: false,
  });
  const alice = [{ id: 'p1', name: 'Alice' }];

  it('stays collapsed until the new list arrives, never opening on "no people"', async () => {
    let answer!: (value: FilterSuggestionsResponse) => void;
    const config = {
      sections: ['people' as const],
      suggestionsProvider: vi
        .fn()
        .mockResolvedValueOnce(suggestions([]))
        .mockReturnValue(new Promise<FilterSuggestionsResponse>((resolve) => (answer = resolve))),
      baselineProvider: vi.fn().mockResolvedValue(suggestions(alice)),
    };
    const props = { config, timeBuckets: [] };
    const screen = await render(FilterPanel, { ...props, filters: { ...createFilterState(), rating: 5 } });
    await expect.element(screen.getByText('People (0)')).toBeInTheDocument();
    // Past the closing slide, so what is found later has been opened again.
    await expect.element(screen.getByTestId('people-empty')).not.toBeInTheDocument();

    await screen.rerender({ ...props, filters: createFilterState() });
    await vi.waitFor(() => expect(config.suggestionsProvider).toHaveBeenCalledTimes(2));

    expect(screen.getByText('People (0)').query()).not.toBeNull();
    expect(screen.getByTestId('people-empty').query()).toBeNull();

    answer(suggestions(alice));
    await expect.element(screen.getByTestId('people-item-p1')).toBeInTheDocument();
  });
});
