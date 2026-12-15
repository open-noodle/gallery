import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import PeopleGridWrapper from './people-grid.test-wrapper.svelte';

type ObserverEntry = Pick<IntersectionObserverEntry, 'target' | 'isIntersecting'>;

const observerInstances: ControllableIntersectionObserver[] = [];
let nextAnimationFrameId = 1;
let pendingAnimationFrames = new Map<number, FrameRequestCallback>();

class ControllableIntersectionObserver implements IntersectionObserver {
  readonly root = null;
  readonly rootMargin = '';
  readonly scrollMargin = '';
  readonly thresholds = [];
  readonly disconnect = vi.fn();
  readonly observe = vi.fn((target: Element) => {
    this.observedTarget = target;
  });
  readonly takeRecords = vi.fn(() => []);
  readonly unobserve = vi.fn();
  observedTarget?: Element;

  constructor(private readonly callback: IntersectionObserverCallback) {
    observerInstances.push(this);
  }

  trigger(entry: ObserverEntry) {
    this.callback([entry as IntersectionObserverEntry], this);
  }
}

describe('PeopleGrid', () => {
  beforeEach(() => {
    observerInstances.length = 0;
    nextAnimationFrameId = 1;
    pendingAnimationFrames = new Map();
    vi.stubGlobal('IntersectionObserver', ControllableIntersectionObserver);
    vi.stubGlobal('requestAnimationFrame', (callback: FrameRequestCallback) => {
      const id = nextAnimationFrameId++;
      pendingAnimationFrames.set(id, callback);
      return id;
    });
    vi.stubGlobal('cancelAnimationFrame', (id: number) => pendingAnimationFrames.delete(id));
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockReturnValue({
      top: window.innerHeight + 1,
    } as DOMRect);
  });

  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  const flushAnimationFrames = () => {
    const callbacks = [...pendingAnimationFrames.values()];
    pendingAnimationFrames.clear();
    for (const callback of callbacks) {
      callback(0);
    }
  };

  it('renders items through the child snippet', async () => {
    await render(PeopleGridWrapper, {
      props: {
        items: [
          { id: 'p1', label: 'Alice' },
          { id: 'p2', label: 'Bob' },
        ],
        loadNextPage: vi.fn(),
      },
    });

    await expect.element(page.getByText('Alice')).toBeInTheDocument();
    await expect.element(page.getByText('Bob')).toBeInTheDocument();
  });

  it('shows loading text when loading the next page', async () => {
    await render(PeopleGridWrapper, {
      props: {
        items: [{ id: 'p1', label: 'Alice' }],
        hasNextPage: true,
        loading: true,
        loadNextPage: vi.fn(),
      },
    });

    await expect.element(page.getByText('loading', { exact: true })).toBeInTheDocument();
    await expect.element(page.getByText('loading', { exact: true })).toHaveAttribute('aria-live', 'polite');
  });

  it('calls loadNextPage when the sentinel intersects while more pages are available', async () => {
    const loadNextPage = vi.fn();
    await render(PeopleGridWrapper, {
      props: {
        items: [{ id: 'p1', label: 'Alice' }],
        hasNextPage: true,
        loadNextPage,
      },
    });

    observerInstances[0].trigger({
      target: observerInstances[0].observedTarget!,
      isIntersecting: true,
    });

    expect(loadNextPage).toHaveBeenCalledTimes(1);
  });

  it('does not call loadNextPage when the sentinel is not intersecting', async () => {
    const loadNextPage = vi.fn();
    await render(PeopleGridWrapper, {
      props: {
        items: [{ id: 'p1', label: 'Alice' }],
        hasNextPage: true,
        loadNextPage,
      },
    });

    observerInstances[0].trigger({
      target: observerInstances[0].observedTarget!,
      isIntersecting: false,
    });

    expect(loadNextPage).not.toHaveBeenCalled();
  });

  it('does not call loadNextPage while loading', async () => {
    const loadNextPage = vi.fn();
    await render(PeopleGridWrapper, {
      props: {
        items: [{ id: 'p1', label: 'Alice' }],
        hasNextPage: true,
        loading: true,
        loadNextPage,
      },
    });

    observerInstances[0].trigger({
      target: observerInstances[0].observedTarget!,
      isIntersecting: true,
    });

    expect(loadNextPage).not.toHaveBeenCalled();
  });

  it('calls loadNextPage after render when the sentinel is still visible', async () => {
    vi.mocked(HTMLElement.prototype.getBoundingClientRect).mockReturnValue({
      top: window.innerHeight - 1,
    } as DOMRect);
    const loadNextPage = vi.fn();

    await render(PeopleGridWrapper, {
      props: {
        items: [{ id: 'p1', label: 'Alice' }],
        hasNextPage: true,
        loadNextPage,
      },
    });

    flushAnimationFrames();

    await vi.waitFor(() => expect(loadNextPage).toHaveBeenCalledTimes(1));
  });

  it('calls loadNextPage after items grow when the sentinel remains visible', async () => {
    vi.mocked(HTMLElement.prototype.getBoundingClientRect).mockReturnValue({
      top: window.innerHeight - 1,
    } as DOMRect);
    const loadNextPage = vi.fn();

    const { rerender } = await render(PeopleGridWrapper, {
      props: {
        items: [{ id: 'p1', label: 'Alice' }],
        hasNextPage: true,
        loading: true,
        loadNextPage,
      },
    });

    expect(loadNextPage).not.toHaveBeenCalled();

    await rerender({
      items: [
        { id: 'p1', label: 'Alice' },
        { id: 'p2', label: 'Bob' },
      ],
      hasNextPage: true,
      loading: false,
      loadNextPage,
    });

    flushAnimationFrames();

    await vi.waitFor(() => expect(loadNextPage).toHaveBeenCalledTimes(1));
  });

  it('does not call loadNextPage from the visibility re-check while loading', async () => {
    vi.mocked(HTMLElement.prototype.getBoundingClientRect).mockReturnValue({
      top: window.innerHeight - 1,
    } as DOMRect);
    const loadNextPage = vi.fn();

    await render(PeopleGridWrapper, {
      props: {
        items: [{ id: 'p1', label: 'Alice' }],
        hasNextPage: true,
        loading: true,
        loadNextPage,
      },
    });

    flushAnimationFrames();

    expect(loadNextPage).not.toHaveBeenCalled();
  });

  it('does not retry the visibility re-check when loading finishes without new items or a new page', async () => {
    vi.mocked(HTMLElement.prototype.getBoundingClientRect).mockReturnValue({
      top: window.innerHeight - 1,
    } as DOMRect);
    const loadNextPage = vi.fn();

    const { rerender } = await render(PeopleGridWrapper, {
      props: {
        items: [{ id: 'p1', label: 'Alice' }],
        hasNextPage: true,
        loading: true,
        loadedPages: 1,
        loadNextPage,
      },
    });

    // A failed request: loading ends, but neither the items nor the page count moved.
    await rerender({
      items: [{ id: 'p1', label: 'Alice' }],
      hasNextPage: true,
      loading: false,
      loadedPages: 1,
      loadNextPage,
    });

    flushAnimationFrames();

    expect(loadNextPage).not.toHaveBeenCalled();
  });

  it('loads the next page when a loaded page added no visible items (#1184)', async () => {
    vi.mocked(HTMLElement.prototype.getBoundingClientRect).mockReturnValue({
      top: window.innerHeight - 1,
    } as DOMRect);
    const loadNextPage = vi.fn();

    const { rerender } = await render(PeopleGridWrapper, {
      props: {
        items: [{ id: 'p1', label: 'Alice' }],
        hasNextPage: true,
        loading: true,
        loadedPages: 1,
        loadNextPage,
      },
    });

    // Page 2 held only hidden people: the page count advanced, the visible items did not.
    await rerender({
      items: [{ id: 'p1', label: 'Alice' }],
      hasNextPage: true,
      loading: false,
      loadedPages: 2,
      loadNextPage,
    });

    flushAnimationFrames();

    await vi.waitFor(() => expect(loadNextPage).toHaveBeenCalledTimes(1));
  });

  // #1417: a filter or order change replaces page 1 with another page 1. The length and the page
  // count can both stay the same, and the sentinel never left the screen, so neither the observer
  // nor the length-keyed re-check would notice, and page 2 of the new list would never load.
  it('checks the sentinel again when the list is replaced under a new listKey', async () => {
    vi.mocked(HTMLElement.prototype.getBoundingClientRect).mockReturnValue({
      top: window.innerHeight - 1,
    } as DOMRect);
    const loadNextPage = vi.fn();

    const { rerender } = await render(PeopleGridWrapper, {
      props: {
        items: [{ id: 'p1', label: 'Alice' }],
        hasNextPage: true,
        loading: true,
        loadedPages: 1,
        listKey: 0,
        loadNextPage,
      },
    });

    await rerender({
      items: [{ id: 'p3', label: 'Carol' }],
      hasNextPage: true,
      loading: false,
      loadedPages: 1,
      listKey: 1,
      loadNextPage,
    });

    flushAnimationFrames();

    await vi.waitFor(() => expect(loadNextPage).toHaveBeenCalledTimes(1));
  });

  it('does not call loadNextPage twice when intersection fires before a pending visibility re-check', async () => {
    vi.mocked(HTMLElement.prototype.getBoundingClientRect).mockReturnValue({
      top: window.innerHeight - 1,
    } as DOMRect);
    const loadNextPage = vi.fn();

    await render(PeopleGridWrapper, {
      props: {
        items: [{ id: 'p1', label: 'Alice' }],
        hasNextPage: true,
        loadNextPage,
      },
    });

    observerInstances[0].trigger({
      target: observerInstances[0].observedTarget!,
      isIntersecting: true,
    });
    flushAnimationFrames();

    expect(loadNextPage).toHaveBeenCalledTimes(1);
  });

  it('does not observe or call loadNextPage when there are no more pages', async () => {
    const loadNextPage = vi.fn();
    await render(PeopleGridWrapper, {
      props: {
        items: [{ id: 'p1', label: 'Alice' }],
        hasNextPage: false,
        loadNextPage,
      },
    });

    expect(observerInstances).toHaveLength(0);
    expect(loadNextPage).not.toHaveBeenCalled();
  });

  it('disconnects the observer when pagination is no longer available', async () => {
    const { rerender } = await render(PeopleGridWrapper, {
      props: {
        items: [{ id: 'p1', label: 'Alice' }],
        hasNextPage: true,
        loadNextPage: vi.fn(),
      },
    });
    const observer = observerInstances[0];

    await rerender({
      items: [{ id: 'p1', label: 'Alice' }],
      hasNextPage: false,
      loadNextPage: vi.fn(),
    });

    expect(observer.disconnect).toHaveBeenCalled();
  });

  it('renders without IntersectionObserver support', async () => {
    vi.stubGlobal('IntersectionObserver', undefined);

    await render(PeopleGridWrapper, {
      props: {
        items: [{ id: 'p1', label: 'Alice' }],
        hasNextPage: true,
        loadNextPage: vi.fn(),
      },
    });

    await expect.element(page.getByText('Alice')).toBeInTheDocument();
  });
});
