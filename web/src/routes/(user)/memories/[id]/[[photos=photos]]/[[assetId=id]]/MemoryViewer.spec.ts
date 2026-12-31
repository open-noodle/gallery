import TestWrapper from '#lib/components/TestWrapper.svelte';
import { reactivePageMock as mockPage } from '#lib/gallery/__mocks__/reactive-page.mock.svelte.ts';
import { flattenMemoryPages, memoryPagesQuery, type MemoryPages } from '#lib/gallery/queries/memory-pages.query.ts';
import { memoryManager } from '#lib/managers/memory-manager.svelte.ts';
import { queryClient } from '#lib/queries/client.ts';
import { factory } from '#test/unit/factories.ts';
import { AssetTypeEnum, MemoryType, type MemoryResponseDto } from '@immich/sdk';
import { toastManager } from '@immich/ui';
import type { Component } from 'svelte';
import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import { goto } from '$app/navigation';
import MemoryViewer from './MemoryViewer.svelte';

// Ported from the fork's #790/#791 regression suite (deleted with the fork's own memory viewer,
// which the upstream route restructure replaces). Upstream scopes the viewer to one memory via
// `page.params.id` (see memory-manager.svelte.ts `#url`/`current`) instead of the fork's
// `memoryId` query param, so the fix is now structural. `memoryManager` is deliberately NOT
// mocked here: only its real lookup logic (keyed first by `page.params.id`, then narrowed to that
// memory's own assets) can prove the scoping still holds. Mocking `current` by hand would just
// assert whatever the test wrote into the mock.
const { mockAssetMultiSelectManager, mockAssetViewerManager, mockAuthManager, mockGetAssetInfo, updateMemory } =
  vi.hoisted(() => ({
    mockAssetMultiSelectManager: {
      selectionActive: false,
      assets: [],
      clear: vi.fn(),
      isAllFavorite: false,
      isAllArchived: false,
      isAllUserOwned: true,
      selectAssets: vi.fn(),
    },
    mockAssetViewerManager: {
      asset: undefined,
      isViewing: false,
      showAssetViewer: vi.fn(),
    },
    mockAuthManager: {
      // false so the real memoryManager singleton's constructor does not auto-`initialize()`
      // (which would call the real, unmocked `searchMemories`/`memoriesStatistics`).
      authenticated: false,
      params: {},
      preferences: { memories: { duration: 5 }, tags: { enabled: true } },
      user: { id: 'user-1' },
    },
    mockGetAssetInfo: vi.fn(),
    updateMemory: vi.fn(),
  }));

// Must RESOLVE, not return undefined. The bail-out $effect below wraps its `goto` in
// `handlePromiseError(...)`, which calls `.catch()` on the return value -- so a bare `vi.fn()`
// makes any test that reaches that path die with "Cannot read properties of undefined (reading
// 'catch')" instead of asserting. That is why the effect had no coverage at all.
vi.mock('$app/navigation', async () => ({
  ...(await import('#test/unit/mocks/app-navigation.ts')),
  goto: vi.fn(() => Promise.resolve()),
}));

// A REACTIVE stand-in for $app/state's `page` -- memoryManager's `current` is `$derived.by(...)`
// off `page.params.id` / `page.url.searchParams`, so a non-reactive plain object would not
// re-trigger that derivation when a test reassigns `mockPage.params`/`mockPage.url`.
vi.mock('$app/state', async () => {
  const { reactivePageMock } = await import('#lib/gallery/__mocks__/reactive-page.mock.svelte.ts');
  return {
    ...(await import('#test/unit/mocks/app-state.svelte.ts')),
    page: reactivePageMock,
    navigating: { to: null },
  };
});

vi.mock('#lib/components/shared-components/context-menu/ButtonContextMenu.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/shared-components/context-menu/MenuOption.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/shared-components/gallery-viewer/GalleryViewer.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/gallery-viewer-props.stub.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/gallery/actions/ArchiveAction.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/timeline/actions/DeleteAssetsAction.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/timeline/actions/DownloadAction.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/gallery/actions/FavoriteAction.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/timeline/actions/TagAction.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/timeline/AssetSelectControlBar.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});

vi.mock('./MemoryPhotoViewer.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});

vi.mock('./MemoryVideoViewer.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/managers/asset-multi-select-manager.svelte.js', () => ({
  assetMultiSelectManager: mockAssetMultiSelectManager,
}));

vi.mock('#lib/managers/asset-viewer-manager.svelte.js', () => ({
  assetViewerManager: mockAssetViewerManager,
}));

vi.mock('#lib/managers/auth-manager.svelte.js', () => ({
  authManager: mockAuthManager,
}));

// $lib/managers/memory-manager.svelte is intentionally left unmocked -- see the comment above.

vi.mock('#lib/services/asset.service.js', () => ({
  getAssetBulkActions: vi.fn(() => ({})),
}));

vi.mock('@immich/sdk', async () => {
  const actual = await vi.importActual<typeof import('@immich/sdk')>('@immich/sdk');
  return {
    ...actual,
    getAssetInfo: mockGetAssetInfo,
    updateMemory,
  };
});

function memory(id: string, assetIds: string[]): MemoryResponseDto {
  return {
    id,
    assets: assetIds.map((assetId) =>
      factory.asset({
        id: assetId,
        type: AssetTypeEnum.Image,
        localDateTime: '2015-08-03T00:00:00.000Z',
        fileCreatedAt: '2015-08-03T00:00:00.000Z',
      }),
    ),
    createdAt: '2020-01-01T00:00:00.000Z',
    updatedAt: '2020-01-01T00:00:00.000Z',
    deletedAt: undefined,
    ownerId: 'user-1',
    type: MemoryType.OnThisDay,
    data: { year: 2015 },
    isSaved: false,
    memoryAt: '2020-01-01T00:00:00.000Z',
    seenAt: undefined,
    showAt: '2020-01-01T00:00:00.000Z',
    hideAt: undefined,
  };
}

/**
A memory whose assets span several years, as an `on_this_day_place` card does. The plain
`memory()` helper above dates every asset the same day, which cannot distinguish "the memory's
first asset" from "the asset being viewed".
*/
function multiYearMemory(id: string, assets: { id: string; localDateTime: string }[]): MemoryResponseDto {
  return {
    ...memory(
      id,
      assets.map(({ id }) => id),
    ),
    assets: assets.map(({ id, localDateTime }) =>
      factory.asset({ id, type: AssetTypeEnum.Image, localDateTime, fileCreatedAt: localDateTime }),
    ),
    type: MemoryType.Rule,
    data: { ruleId: 'on_this_day_place', title: 'On this day in Berlin', context: { years: [2021, 2025] } },
  };
}

// The viewer reads the paged list; one page holding every memory, and no page after it.
const memoriesKey = () => memoryPagesQuery(memoryManager.filters).queryKey;
const setMemories = (memories: MemoryResponseDto[]) =>
  queryClient.setQueryData<MemoryPages>(memoriesKey(), {
    pages: [{ memories, total: memories.length }],
    pageParams: [1],
  });
const getMemories = () => flattenMemoryPages(queryClient.getQueryData<MemoryPages>(memoriesKey()));

function renderViewer() {
  return render(TestWrapper as Component<{ component: typeof MemoryViewer; componentProps: Record<string, never> }>, {
    component: MemoryViewer,
    componentProps: {},
  });
}

describe('MemoryViewer view in timeline (#1047)', () => {
  beforeEach(() => {
    setMemories([memory('memory-1', ['memory-asset-1', 'memory-asset-2'])]);
    mockPage.reset('https://gallery.test/memories/memory-1?assetId=memory-asset-1', {
      routeId: '/(user)/memories/[id]/[[photos=photos]]/[[assetId=id]]',
      params: { id: 'memory-1' },
    });
    mockGetAssetInfo.mockResolvedValue(getMemories()[0].assets[0]);

    vi.stubGlobal(
      'IntersectionObserver',
      class {
        observe = vi.fn();
        disconnect = vi.fn();
      },
    );
  });

  it('sends a photo from the viewer’s own library to the personal timeline', async () => {
    await renderViewer();

    await expect.element(page.getByLabelText('view_in_timeline')).toHaveAttribute('href', '/photos?at=memory-asset-1');
  });

  // The timeline collapses a stack to its primary asset, so a stack child has no tile of its
  // own to land on. That held for /photos before #1047 and has to keep holding for a Space.
  it('lands on the stack primary for a stacked photo in a Space', async () => {
    mockGetAssetInfo.mockResolvedValue({
      ...getMemories()[0].assets[0],
      resolvedSpaceId: 'space-1',
      stack: { id: 'stack-1', primaryAssetId: 'stack-primary', assetCount: 2 },
    });

    await renderViewer();

    await expect
      .element(page.getByLabelText('view_in_timeline'))
      .toHaveAttribute('href', '/spaces/space-1?at=stack-primary');
  });

  it('lands on the stack primary for a stacked photo in the personal library', async () => {
    mockGetAssetInfo.mockResolvedValue({
      ...getMemories()[0].assets[0],
      stack: { id: 'stack-1', primaryAssetId: 'stack-primary', assetCount: 2 },
    });

    await renderViewer();

    await expect.element(page.getByLabelText('view_in_timeline')).toHaveAttribute('href', '/photos?at=stack-primary');
  });

  // #1047: a memory can hold a photo the viewer only reaches through a Space. The personal timeline
  // skips it unless that membership is shown in the timeline, so the jump used to scroll to the
  // right date and show nothing. The server resolves the space for exactly this case
  // (`resolvedSpaceId`, set only when the viewer is not the owner), so follow it.
  it('sends a photo the viewer only has through a Space to that Space timeline', async () => {
    mockGetAssetInfo.mockResolvedValue({ ...getMemories()[0].assets[0], resolvedSpaceId: 'space-1' });

    await renderViewer();

    await expect
      .element(page.getByLabelText('view_in_timeline'))
      .toHaveAttribute('href', '/spaces/space-1?at=memory-asset-1');
  });
});

// #1193: a Space member or a partner sees memories they do not own. The server lets only the owner save or remove
// one, so those buttons always failed for everybody else.
describe('MemoryViewer buttons that change the memory (#1193)', () => {
  beforeEach(() => {
    setMemories([memory('memory-1', ['memory-asset-1'])]);
    mockPage.reset('https://gallery.test/memories/memory-1?assetId=memory-asset-1', {
      routeId: '/(user)/memories/[id]/[[photos=photos]]/[[assetId=id]]',
      params: { id: 'memory-1' },
    });
    mockGetAssetInfo.mockResolvedValue(getMemories()[0].assets[0]);

    vi.stubGlobal(
      'IntersectionObserver',
      class {
        observe = vi.fn();
        disconnect = vi.fn();
      },
    );
  });

  afterEach(() => {
    mockAuthManager.user.id = 'user-1';
  });

  it('offers them to the owner, and says that the memory was saved', async () => {
    updateMemory.mockImplementation(({ memoryUpdateDto }) =>
      Promise.resolve({ ...getMemories()[0], ...memoryUpdateDto }),
    );
    const toast = vi.spyOn(toastManager, 'primary');
    await renderViewer();

    // The next element is the menu with "Remove memory" and "Remove photo from this memory".
    await expect.element(page.getByLabelText('favorite', { exact: true })).toBeVisible();
    await page.getByLabelText('favorite', { exact: true }).click();

    await vi.waitFor(() => expect(toast).toHaveBeenCalledWith('memory_saved'));
    expect(updateMemory).toHaveBeenCalledWith({ id: 'memory-1', memoryUpdateDto: { isSaved: true } });
  });

  it('hides them from everybody else, and keeps the way to the timeline', async () => {
    mockAuthManager.user.id = 'space-member';
    await renderViewer();

    await expect.element(page.getByLabelText('view_in_timeline')).toBeVisible();
    // Neither seen, nor reached with the keyboard or a screen reader. The menu is in the same group.
    const heart = page.getByLabelText('favorite', { exact: true });
    await expect.element(heart).not.toBeVisible();
    expect(heart.element().parentElement!.querySelector('[data-testid="noop-component"]')).not.toBeNull();
    await expect.element(page.getByRole('button', { name: 'favorite', exact: true })).not.toBeInTheDocument();
  });
});

describe('MemoryViewer memory-scoped navigation (#790)', () => {
  beforeEach(() => {
    // The same asset id appears in two memories (e.g. a birthday memory and an on-this-day
    // memory). This duplication is the only reason memory-scoped navigation is observable at
    // all -- without it, any implementation (correct or regressed) resolves the same way.
    setMemories([memory('memory-1', ['dup-asset', 'm1-only']), memory('memory-2', ['dup-asset', 'm2-only'])]);

    // Route param names the memory; the query param names the asset within it -- upstream's
    // actual URL shape (Route.viewMemory -> `/memories/<id>?assetId=<assetId>`), not the fork's
    // `/memory?id=...&memoryId=...`.
    mockPage.reset('https://gallery.test/memories/memory-2?assetId=dup-asset', {
      routeId: '/(user)/memories/[id]/[[photos=photos]]/[[assetId=id]]',
      params: { id: 'memory-2' },
    });

    mockGetAssetInfo.mockResolvedValue(getMemories()[1].assets[0]);

    vi.stubGlobal(
      'IntersectionObserver',
      class {
        observe = vi.fn();
        disconnect = vi.fn();
      },
    );
  });

  it('resolves the viewer position within the memory from the url', async () => {
    const { container } = await renderViewer();

    await expect.element(page.getByTestId('gallery-viewer')).toBeInTheDocument();
    const galleryViewer = page.getByTestId('gallery-viewer');

    // `current.memory.assets` (memoryManager.current, real derivation) feeds the gallery strip.
    // If the url ever resolved `dup-asset` against the wrong memory -- e.g. a regression back to
    // a global assetId lookup that ignores the memoryId route param -- this would show memory-1's
    // assets instead.
    expect(container.querySelector('[data-testid="asset-row-m2-only"]')).not.toBeNull();
    expect(container.querySelector('[data-testid="asset-row-m1-only"]')).toBeNull();
    await expect.element(galleryViewer).toHaveAttribute('data-asset-count', '2');
  });

  // Fork feature #625 (asset grouping in the gallery viewer). Upstream's viewer does not pass
  // `enableGrouping`, so the prop defaults to `false` and the grouping headers silently vanish
  // whenever this fork delta is dropped during a rebase. Asserting on the stub's
  // `data-enable-grouping` attribute makes that loss loud instead of silent.
  it('enables asset grouping on the memory gallery strip (#625)', async () => {
    await renderViewer();

    await expect.element(page.getByTestId('gallery-viewer')).toBeInTheDocument();
    const galleryViewer = page.getByTestId('gallery-viewer');

    await expect.element(galleryViewer).toHaveAttribute('data-enable-grouping', 'true');
  });

  it('links progress bar segments to assets scoped to the current memory', async () => {
    const { container } = await renderViewer();

    await expect.element(page.getByTestId('gallery-viewer')).toBeInTheDocument();

    // The progress-bar segments (one `<a class="relative grow py-2">` per asset in
    // `current.memory.assets`) are built from `current.getAssetHref`, which always routes through
    // `Route.viewMemory({ id: memory.id, ... })` for the CURRENT memory -- distinct from the
    // previous/next-memory cards, which legitimately link to an adjacent memory.
    const hrefs = [...container.querySelectorAll('a.grow.py-2')].map((anchor) => anchor.getAttribute('href'));

    expect(hrefs.length).toBeGreaterThan(0);
    for (const href of hrefs) {
      expect(href).toMatch(/^\/memories\/memory-2(\?|$)/);
    }
  });
});

// Ported from the fork's #1029 regression suite, which was written against the fork's own memory
// viewer (deleted with `memory-viewer-source.ts`). The bug it guards is live on the adopted
// upstream viewer too: the date overlay used to read `current.memory.assets[0]`, so every asset in
// a memory showed the FIRST asset's date. That is invisible for an `on_this_day` memory (one year,
// one date) and wrong for an `on_this_day_place` memory, which covers every year the place recurs.
//
// `assetIndex` must stay memory-relative for the fix to hold -- memory-manager builds
// `assetIndexes` per memory (`memory.assets.map((asset, assetIndex) => ...)`), so an index across
// the concatenated viewer list would read another memory's asset or run off the end.
describe('MemoryViewer date overlay for a memory spanning years (#1029)', () => {
  const berlin = [
    { id: 'berlin-2021', localDateTime: '2021-08-26T13:48:33.000Z' },
    { id: 'berlin-2025', localDateTime: '2025-08-26T18:15:01.000Z' },
  ];

  const viewAsset = (memoryId: string, assetId: string) =>
    mockPage.reset(`https://gallery.test/memories/${memoryId}?assetId=${assetId}`, {
      routeId: '/(user)/memories/[id]/[[photos=photos]]/[[assetId=id]]',
      params: { id: memoryId },
    });

  beforeEach(() => {
    setMemories([multiYearMemory('memory-1', berlin)]);
    mockGetAssetInfo.mockResolvedValue(getMemories()[0].assets[0]);

    vi.stubGlobal(
      'IntersectionObserver',
      class {
        observe = vi.fn();
        disconnect = vi.fn();
      },
    );
  });

  it("shows the FIRST asset's date when it is the one being viewed", async () => {
    viewAsset('memory-1', 'berlin-2021');

    await renderViewer();

    await expect.element(page.getByText(/August 26, 2021/)).toBeInTheDocument();
    expect(page.getByText(/August 26, 2025/).query()).toBeNull();
  });

  it("shows the SECOND asset's own date, not the memory's first", async () => {
    viewAsset('memory-1', 'berlin-2025');

    await renderViewer();

    await expect.element(page.getByText(/August 26, 2025/)).toBeInTheDocument();
    expect(page.getByText(/August 26, 2021/).query()).toBeNull();
  });

  // `current` is `$derived.by()` off the reactive page mock, so reassigning the url is how the
  // viewed asset changes in production. A fresh render cannot prove the overlay reacts.
  it('updates the date when paging from the 2021 photo into the 2025 one', async () => {
    viewAsset('memory-1', 'berlin-2021');
    await renderViewer();
    await expect.element(page.getByText(/August 26, 2021/)).toBeInTheDocument();

    viewAsset('memory-1', 'berlin-2025');

    await expect.element(page.getByText(/August 26, 2025/)).toBeInTheDocument();
    await expect.element(page.getByText(/August 26, 2021/)).not.toBeInTheDocument();
  });

  it('indexes within the current memory, not across the whole viewer', async () => {
    // berlin-2025 is asset 1 of memory-2, but asset 3 counting from the start of the viewer.
    // Reading [0] gives 2021; a viewer-wide index would run off the end of memory-2.
    setMemories([
      multiYearMemory('memory-1', [
        { id: 'paris-a', localDateTime: '2019-03-14T10:00:00.000Z' },
        { id: 'paris-b', localDateTime: '2019-03-14T11:00:00.000Z' },
      ]),
      multiYearMemory('memory-2', berlin),
    ]);
    viewAsset('memory-2', 'berlin-2025');

    await renderViewer();

    await expect.element(page.getByText(/August 26, 2025/)).toBeInTheDocument();
    expect(page.getByText(/August 26, 2021/).query()).toBeNull();
    expect(page.getByText(/March 14, 2019/).query()).toBeNull();
  });
});

// The bail-out $effect: when the viewer has no `current` memory to show, it redirects back to the
// memories index. Upstream immich-31334 reduced its guard from
// `current || memoryManager.loading !== undefined` to a bare `if (current)`, which also removed
// the effect's only reactive dependency besides `current`. These tests pin the half that is
// unambiguously correct -- a mounted viewer with a resolvable memory must never navigate away --
// so a future rewrite cannot quietly reintroduce a redirect on the happy path.
//
// NOTE: the `clearCache()`-window ejection (an hourly refresh empties `memories` mid-session and
// the effect fires before the refetch returns) is a REAL open defect and is deliberately NOT
// asserted here; enshrining it would make the eventual fix look like a regression. Its regression
// test belongs with that fix.
describe('MemoryViewer bail-out effect', () => {
  beforeEach(() => {
    setMemories([memory('memory-1', ['memory-asset-1', 'memory-asset-2'])]);
    mockPage.reset('https://gallery.test/memories/memory-1?assetId=memory-asset-1', {
      routeId: '/(user)/memories/[id]/[[photos=photos]]/[[assetId=id]]',
      params: { id: 'memory-1' },
    });
    mockGetAssetInfo.mockResolvedValue(getMemories()[0].assets[0]);
    vi.stubGlobal(
      'IntersectionObserver',
      class {
        observe = vi.fn();
        disconnect = vi.fn();
      },
    );
  });

  it('does not navigate away while the memory resolves', async () => {
    await renderViewer();

    await expect.element(page.getByTestId('gallery-viewer')).toBeInTheDocument();

    expect(goto).not.toHaveBeenCalled();
  });

  it('redirects to the memories index when the url names a memory that does not exist', async () => {
    mockPage.reset('https://gallery.test/memories/does-not-exist?assetId=memory-asset-1', {
      routeId: '/(user)/memories/[id]/[[photos=photos]]/[[assetId=id]]',
      params: { id: 'does-not-exist' },
    });

    await renderViewer();

    await vi.waitFor(() =>
      expect(goto).toHaveBeenCalledWith(
        memoryManager.memoriesHref,
        expect.objectContaining({ replace: true, reset: false }),
      ),
    );
  });
});
