import TestWrapper from '#lib/components/TestWrapper.svelte';
import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import SpaceLinkAlbumModal from '#lib/modals/SpaceLinkAlbumModal.svelte';
import { spaceAlbumViewSettings } from '#lib/stores/space-album-view-settings.store.ts';
import { setActiveDragPayload, writeDragPayload, type DragPayload } from '#lib/utils/space-album-folder-dnd.ts';
import { factory } from '#test/unit/factories.ts';
import {
  SharedSpaceRole,
  type AlbumResponseDto,
  type SharedSpaceAlbumFolderDto,
  type SharedSpaceLinkedAlbumDto,
  type SharedSpaceMemberResponseDto,
  type SharedSpaceResponseDto,
} from '@immich/sdk';
import type { Component } from 'svelte';
import { init, register, waitLocale } from 'svelte-i18n';
import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import { goto, invalidateAll } from '$app/navigation';
import { fireEvent } from '../../fire-event.test-helpers';
import SpaceAlbumsPage from './+page.svelte';

// A mutable holder so individual tests can point `page.url` at a `?folder=` query string before
// rendering. `$app/state`'s `page` is a plain rune-backed object (not a store — read without a
// `$` prefix), and this is the established mocking pattern for it elsewhere in this codebase
// (space-tabs.spec.ts, recent-spaces.spec.ts, global-search.spec.ts). `$app/stores` is deprecated
// in SvelteKit 2 and removed in 3; the production code under test reads `$app/state` too.
const { pageMock } = vi.hoisted(() => ({
  pageMock: { url: new URL('http://localhost/spaces/space-1/albums') },
}));

vi.mock('$app/navigation', async () => ({
  ...(await import('#test/unit/mocks/app-navigation.ts')),
  goto: vi.fn(),
  invalidateAll: vi.fn(),
}));
vi.mock('$app/state', async () => ({
  ...(await import('#test/unit/mocks/app-state.svelte.ts')),
  page: pageMock,
}));

const { modalManagerMock } = vi.hoisted(() => ({
  modalManagerMock: { show: vi.fn(), showDialog: vi.fn() },
}));

vi.mock('@immich/ui', async (importOriginal) => {
  const original = await importOriginal<typeof import('@immich/ui')>();
  const { default: MockContextMenuButton } = await import('#lib/gallery/__mocks__/action-context-menu.stub.svelte');
  return {
    ...original,
    ContextMenuButton: MockContextMenuButton,
    modalManager: modalManagerMock,
    toastManager: { primary: vi.fn(), success: vi.fn(), warning: vi.fn() },
  };
});

// The drag-and-drop suite asserts handleError was called on a failed move — mocking it here
// (rather than relying on the real implementation's toastManager.danger call, which the
// @immich/ui mock above doesn't stub) makes that assertable directly.
const { handleErrorMock } = vi.hoisted(() => ({ handleErrorMock: vi.fn() }));
vi.mock('#lib/utils/handle-error.js', () => ({ handleError: handleErrorMock }));

const BASE_SPACE: SharedSpaceResponseDto = {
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
  assetCount: 0,
  faceRecognitionEnabled: true,
  petsEnabled: true,
} as SharedSpaceResponseDto;

function makeAlbum(overrides: Partial<SharedSpaceLinkedAlbumDto> = {}): SharedSpaceLinkedAlbumDto {
  return {
    id: 'album-1',
    ownerId: 'owner-1',
    albumName: 'Vacation',
    assetCount: 5,
    albumThumbnailAssetId: null,
    folderId: null,
    showInTimeline: true,
    hiddenFromMyTimeline: false,
    addedById: null,
    linkedAt: '2026-01-01T00:00:00.000Z',
    description: '',
    createdAt: '2026-01-01T00:00:00.000Z',
    updatedAt: '2026-01-01T00:00:00.000Z',
    shared: false,
    hasSharedLink: false,
    isActivityEnabled: false,
    isPinned: false,
    ...overrides,
  };
}

function makeMember(role: SharedSpaceRole): SharedSpaceMemberResponseDto {
  return {
    userId: 'current-user-id',
    email: 'user@example.com',
    name: 'Current User',
    role,
    showInTimeline: false,
    sharePersonMetadata: true,
    joinedAt: '2026-01-01T00:00:00.000Z',
  };
}

function makeFolder(id: string, name: string, parentId: string | null = null): SharedSpaceAlbumFolderDto {
  return {
    id,
    spaceId: 'space-1',
    parentId,
    name,
    createdById: null,
    createdAt: '2026-01-01T00:00:00.000Z',
    updatedAt: '2026-01-01T00:00:00.000Z',
  };
}

function renderPage(
  albums: SharedSpaceLinkedAlbumDto[],
  role: SharedSpaceRole = SharedSpaceRole.Editor,
  options: {
    folders?: SharedSpaceAlbumFolderDto[];
    folderParam?: string;
    /** Simulates a failed folders fetch instead of resolving `options.folders`. */
    foldersRejects?: boolean;
    /** Leaves the mount reload's folders fetch pending forever, so the test observes FIRST PAINT
    only — what the page renders from its LOAD data, before any refetch lands. That window is
    where the unscoped-flash bug lived, and there is otherwise no way to assert on it. */
    foldersPending?: boolean;
    /** What the layout's initial (pre-mount-reload) linkedAlbums prop reports — defaults to
    `albums`. Set this to something different from `albums` to prove that the mount reload
    actually replaces it, rather than the assertion passing on the initial prop alone. */
    linkedAlbums?: SharedSpaceLinkedAlbumDto[];
  } = {},
) {
  const { folders = [], folderParam, foldersRejects = false, foldersPending = false, linkedAlbums = albums } = options;

  pageMock.url = new URL(`http://localhost/spaces/space-1/albums${folderParam ? `?folder=${folderParam}` : ''}`);

  // The page re-fetches linked albums and folders on mount (reload) to pick up edits made on the
  // detail page; return the same sets so the mount reload doesn't wipe the rendered cards.
  sdkMock.getSharedSpaceAlbums.mockResolvedValue(albums);
  if (foldersRejects) {
    sdkMock.getSharedSpaceAlbumFolders.mockRejectedValue(new Error('network error'));
  } else if (foldersPending) {
    sdkMock.getSharedSpaceAlbumFolders.mockReturnValue(new Promise(() => {}));
  } else {
    sdkMock.getSharedSpaceAlbumFolders.mockResolvedValue(folders);
  }
  const props = {
    data: {
      space: BASE_SPACE,
      members: [makeMember(role)],
      linkedAlbums,
      // The folder tree ships with the page load, exactly like linkedAlbums, so the first paint is
      // already scoped. `null` is the load-failed signal.
      folders: foldersRejects ? null : folders,
      meta: { title: 'Test Space - Albums' },
    },
  };

  // The page no longer renders UserPageLayout (which provided the Tooltip context); the shell layout
  // does. TestWrapper supplies the TooltipProvider the album cards' menus rely on.
  return render(TestWrapper as Component<{ component: typeof SpaceAlbumsPage; componentProps: typeof props }>, {
    component: SpaceAlbumsPage,
    componentProps: props,
  });
}

const makeFakeDataTransfer = () => {
  const store = new Map<string, string>();
  return {
    setData: (type: string, value: string) => store.set(type, value),
    getData: (type: string) => store.get(type) ?? '',
    types: [...store.keys()],
  } as unknown as DataTransfer;
};

/**
Builds a fake DataTransfer carrying `payload`, then fires dragover followed by drop on the
folder card for `targetFolderId`. space-album-folder-card's data-testid is shared across every
rendered card, so the target is matched via its data-folder-id attribute instead.

`setActiveDragPayload` is called first, matching what a real `dragstart` does — without it,
the card's `canAccept()` reads a permanently-empty active-drag slot, `ondragover` always
early-returns, and `drop` becomes the only handler doing anything (a synthetic `drop` event
does not require a prior preventDefault()'d dragover the way a real drag does), meaning the
dragover gate — and the `folders`/`albums` props it depends on — go completely untested.

`drop` only fires if dragover accepted (preventDefault() ran), exactly matching a real
browser: no accepted dragover means no `drop` event at all, not merely a `drop` that some
other guard happens to reject. Returns whether dragover accepted, so a caller can assert on it
directly (see the breadcrumb variant below and the dedicated dragover-gate test).
*/
async function dropOnFolder(payload: DragPayload, targetFolderId: string): Promise<boolean> {
  setActiveDragPayload(payload);
  const dataTransfer = makeFakeDataTransfer();
  writeDragPayload(dataTransfer, payload);

  const findCard = () =>
    page
      .getByTestId('space-album-folder-card')
      .elements()
      .find((element) => (element as HTMLElement).dataset.folderId === targetFolderId);
  await expect.poll(findCard).toBeDefined();
  const card = findCard();
  if (!card) {
    throw new Error(`dropOnFolder: no rendered folder card for target "${targetFolderId}"`);
  }

  const dragOverAccepted = !fireEvent('dragover', card, { dataTransfer });
  if (dragOverAccepted) {
    fireEvent('drop', card, { dataTransfer });
  }
  setActiveDragPayload(null);
  return dragOverAccepted;
}

/**
Same idea as `dropOnFolder`, but for a breadcrumb crumb: `targetFolderId: null` targets the
root crumb (`breadcrumb-root`), anything else targets `breadcrumb-{id}`.
*/
async function dropOnCrumb(payload: DragPayload, targetFolderId: string | null): Promise<boolean> {
  setActiveDragPayload(payload);
  const dataTransfer = makeFakeDataTransfer();
  writeDragPayload(dataTransfer, payload);

  await expect
    .element(page.getByTestId(targetFolderId === null ? 'breadcrumb-root' : `breadcrumb-${targetFolderId}`))
    .toBeInTheDocument();

  const crumb = page
    .getByTestId(targetFolderId === null ? 'breadcrumb-root' : `breadcrumb-${targetFolderId}`)
    .element() as HTMLElement;

  const dragOverAccepted = !fireEvent('dragover', crumb, { dataTransfer });
  if (dragOverAccepted) {
    fireEvent('drop', crumb, { dataTransfer });
  }
  setActiveDragPayload(null);
  return dragOverAccepted;
}

describe('Space albums page', () => {
  beforeAll(async () => {
    register('en-US', () => import('#i18n/en.json'));
    await init({ fallbackLocale: 'en-US', initialLocale: 'en-US' });
    await waitLocale('en-US');
  });

  beforeEach(() => {
    vi.resetAllMocks();
    localStorage.clear();
    spaceAlbumViewSettings.reset();
    authManager.setUser(factory.user({ id: 'current-user-id' }));
    authManager.setPreferences(factory.preferences());
    sdkMock.getSharedSpaceAlbums.mockResolvedValue([]);
    sdkMock.getSharedSpaceAlbumFolders.mockResolvedValue([]);
    // pageMock is a plain object, not a vi.fn — vi.resetAllMocks() above doesn't touch it, and web
    // vitest's clearMocks does not reset it either, so a `?folder=` set by one test would otherwise leak into the next.
    pageMock.url = new URL('http://localhost/spaces/space-1/albums');
    // getActiveDragPayload is bare module state too — reset so a payload left active by one
    // test (e.g. a dropOnFolder/dropOnCrumb call that never reached its own cleanup because of
    // an assertion throwing first) can't leak into the next test's dragover check.
    setActiveDragPayload(null);
    // The album grid mounts its cards in viewport-sized chunks (lazy-chunks.svelte) and unmounts a
    // chunk the IntersectionObserver reports off screen. The test iframe is small and unstyled, so
    // cards below the fold would disappear mid-test; without an observer every chunk renders.
    vi.stubGlobal('IntersectionObserver', undefined);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('renders one card per album', async () => {
    await renderPage([makeAlbum({ id: 'a-1', albumName: 'Trip' }), makeAlbum({ id: 'a-2', albumName: 'Home' })]);
    expect(page.getByTestId('space-album-card').elements()).toHaveLength(2);
  });

  describe('first paint is already folder-scoped', () => {
    // The folder tree used to be fetched only on mount, while getFolderContents promotes any album
    // whose folderId it cannot resolve to the ROOT. With an empty tree every album in the space
    // therefore looked like a root album, so for one full round-trip the page rendered the whole
    // space unscoped — on every deep link, refresh, and back-navigation — and the albums shown were
    // clickable. Shipping the tree with the page load removes the window rather than masking it
    // with a spinner. These assert synchronously, BEFORE any refetch: that is the whole point.
    it('scopes to the deep-linked folder on the very first paint', async () => {
      await renderPage(
        [
          makeAlbum({ id: 'a-1', albumName: 'Trip', folderId: 'f-1' }),
          makeAlbum({ id: 'a-2', albumName: 'Home', folderId: null }),
        ],
        SharedSpaceRole.Owner,
        { foldersPending: true, folderParam: 'f-1', folders: [makeFolder('f-1', 'Trips')] },
      );

      expect(page.getByTestId('space-album-card').elements()).toHaveLength(1);
      await expect.element(page.getByText('Trip')).toBeInTheDocument();
      await expect.element(page.getByText('Home')).not.toBeInTheDocument();
    });

    it('keeps a foldered album out of the root level on the very first paint', async () => {
      await renderPage(
        [
          makeAlbum({ id: 'a-1', albumName: 'Trip', folderId: 'f-1' }),
          makeAlbum({ id: 'a-2', albumName: 'Home', folderId: null }),
        ],
        SharedSpaceRole.Owner,
        { foldersPending: true, folders: [makeFolder('f-1', 'Trips')] },
      );

      expect(page.getByTestId('space-album-card').elements()).toHaveLength(1);
      await expect.element(page.getByText('Home')).toBeInTheDocument();
    });

    it('renders the breadcrumb on the very first paint, not one round-trip later', async () => {
      await renderPage([makeAlbum({ id: 'a-1', albumName: 'Trip', folderId: 'f-1' })], SharedSpaceRole.Owner, {
        foldersPending: true,
        folderParam: 'f-1',
        folders: [makeFolder('f-1', 'Trips')],
      });

      await expect.element(page.getByTestId('space-album-folder-breadcrumb')).toBeInTheDocument();
    });

    // A load failure has no tree to scope by, so it must still degrade to the flat list rather
    // than hiding every foldered album. Without this the three tests above could be satisfied by
    // a page that simply refuses to render whenever folders are missing.
    it('falls back to the flat list when the page load could not fetch folders', async () => {
      await renderPage(
        [
          makeAlbum({ id: 'a-1', albumName: 'Trip', folderId: 'f-1' }),
          makeAlbum({ id: 'a-2', albumName: 'Home', folderId: null }),
        ],
        SharedSpaceRole.Owner,
        { foldersRejects: true },
      );

      expect(page.getByTestId('space-album-card').elements()).toHaveLength(2);
    });
  });

  it('renders the view toggle control', async () => {
    await renderPage([makeAlbum({ id: 'a-1', albumName: 'Trip' })]);
    await expect.element(page.getByTestId('space-albums-view-toggle')).toBeInTheDocument();
  });

  it('renders the search input when albums are present', async () => {
    await renderPage([makeAlbum({ id: 'a-1', albumName: 'Trip' })]);
    await expect.element(page.getByTestId('space-albums-search')).toBeInTheDocument();
  });

  it('editor sees the "Link album" button', async () => {
    await renderPage([makeAlbum()], SharedSpaceRole.Editor);
    await expect.element(page.getByTestId('link-album-button')).toBeInTheDocument();
  });

  it('owner sees the "Link album" button', async () => {
    await renderPage([makeAlbum()], SharedSpaceRole.Owner);
    await expect.element(page.getByTestId('link-album-button')).toBeInTheDocument();
  });

  it('viewer does NOT see the "Link album" button', async () => {
    await renderPage([makeAlbum()], SharedSpaceRole.Viewer);
    await expect.element(page.getByTestId('link-album-button')).not.toBeInTheDocument();
  });

  it('shows empty-state text when albums list is empty', async () => {
    await renderPage([], SharedSpaceRole.Viewer);
    await expect.element(page.getByTestId('empty-state-message')).toBeInTheDocument();
  });

  it('shows editor CTA when albums list is empty and user is editor', async () => {
    await renderPage([], SharedSpaceRole.Editor);
    await expect.element(page.getByTestId('empty-link-album-button')).toBeInTheDocument();
  });

  it('offers Create album alongside Link album on the empty state — a space with no albums yet is exactly where creating one is most useful', async () => {
    await renderPage([], SharedSpaceRole.Editor);
    await expect.element(page.getByTestId('empty-create-album-button')).toBeInTheDocument();
    await expect.element(page.getByTestId('empty-link-album-button')).toBeInTheDocument();
  });

  it('viewer with empty albums list sees no Create album button either', async () => {
    await renderPage([], SharedSpaceRole.Viewer);
    await expect.element(page.getByTestId('empty-create-album-button')).not.toBeInTheDocument();
  });

  // Finding: without this, a brand-new space had no way to create a folder until an album
  // existed to put in one — SpaceAlbumsControls (with its New folder button) only renders in the
  // populated arm of the page.
  it('offers New folder on the empty state for editors', async () => {
    await renderPage([], SharedSpaceRole.Editor);
    await expect.element(page.getByTestId('empty-create-folder-button')).toBeInTheDocument();
  });

  it('viewer with empty albums list sees no New folder button either', async () => {
    await renderPage([], SharedSpaceRole.Viewer);
    await expect.element(page.getByTestId('empty-create-folder-button')).not.toBeInTheDocument();
  });

  describe('interactions', () => {
    it('clicking "Link album" opens the SpaceLinkAlbumModal with the linked album ids', async () => {
      modalManagerMock.show.mockResolvedValue(undefined);
      await renderPage([makeAlbum({ id: 'album-1' })], SharedSpaceRole.Editor);

      await userEvent.click(page.getByTestId('link-album-button'));

      await vi.waitFor(() =>
        expect(modalManagerMock.show).toHaveBeenCalledWith(SpaceLinkAlbumModal, {
          spaceId: 'space-1',
          linkedAlbumIds: ['album-1'],
        }),
      );
    });

    it('reloads and invalidates layout data when the modal reports linked albums', async () => {
      modalManagerMock.show.mockResolvedValue(2);
      sdkMock.getSharedSpaceAlbums.mockResolvedValue([makeAlbum({ id: 'av-1', albumName: 'Road Trip' })]);
      await renderPage([], SharedSpaceRole.Editor);

      await userEvent.click(page.getByTestId('empty-link-album-button'));

      await vi.waitFor(() => expect(sdkMock.getSharedSpaceAlbums).toHaveBeenCalledWith({ id: 'space-1' }));
      await vi.waitFor(() => expect(invalidateAll).toHaveBeenCalled());
    });

    it('does not reload or invalidate when the modal links nothing', async () => {
      modalManagerMock.show.mockResolvedValue(0);
      await renderPage([], SharedSpaceRole.Editor);

      await userEvent.click(page.getByTestId('empty-link-album-button'));

      await vi.waitFor(() => expect(modalManagerMock.show).toHaveBeenCalled());
      // getSharedSpaceAlbums is called once on mount (reload); the no-op link must not trigger another.
      expect(sdkMock.getSharedSpaceAlbums).toHaveBeenCalledTimes(1);
      expect(invalidateAll).not.toHaveBeenCalled();
    });

    it('unlink: after confirm resolves true, calls unlinkAlbum', async () => {
      modalManagerMock.showDialog.mockResolvedValue(true);
      sdkMock.unlinkAlbum.mockResolvedValue(undefined as never);
      sdkMock.getSharedSpaceAlbums.mockResolvedValue([]);
      const album = makeAlbum({ id: 'album-1', albumName: 'Vacation' });
      await renderPage([album], SharedSpaceRole.Editor);

      // Find the card's ⋯ menu button and open it
      const menuContainer = page.getByTestId('space-album-card-menu').element() as HTMLElement;
      const menuButton = menuContainer.querySelector('button');
      expect(menuButton).not.toBeNull();
      await userEvent.click(menuButton!);

      // Wait for menu items to appear, then click "Unlink album"
      await expect.element(page.getByText('Unlink album')).toBeInTheDocument();
      const unlinkOption = page.getByText('Unlink album').element() as HTMLElement;
      await userEvent.click(unlinkOption);

      await vi.waitFor(() => expect(sdkMock.unlinkAlbum).toHaveBeenCalledWith({ id: 'space-1', albumId: 'album-1' }));
    });

    // Regression: after unlink/link the [spaceId] layout's cached linkedAlbums must be invalidated,
    // otherwise navigating away (People tab) and back (Albums tab) re-mounts the grid from the stale
    // layout data and the list is wrong until a full page refresh.
    it('unlink invalidates layout data so tab navigation reflects the change', async () => {
      modalManagerMock.showDialog.mockResolvedValue(true);
      sdkMock.unlinkAlbum.mockResolvedValue(undefined as never);
      sdkMock.getSharedSpaceAlbums.mockResolvedValue([]);
      await renderPage([makeAlbum({ id: 'album-1', albumName: 'Vacation' })], SharedSpaceRole.Editor);

      const menuButton = page.getByTestId('space-album-card-menu').element().querySelector('button');
      await userEvent.click(menuButton!);
      await userEvent.click(page.getByText('Unlink album'));

      await vi.waitFor(() => expect(sdkMock.unlinkAlbum).toHaveBeenCalled());
      await vi.waitFor(() => expect(invalidateAll).toHaveBeenCalled());
    });

    // Same regression class as the unlink case above, reached a different way: deleting a folder
    // promotes its albums one level up, so their folderId changes. The album detail page's back
    // button reads that folderId out of the layout's cached linkedAlbums, so leaving the cache
    // stale sends the user back to a folder that no longer exists.
    it('deleting a folder invalidates layout data so album placements stay current', async () => {
      modalManagerMock.showDialog.mockResolvedValue(true);
      sdkMock.deleteSharedSpaceAlbumFolder.mockResolvedValue(undefined as never);
      await renderPage([], SharedSpaceRole.Editor, { folders: [makeFolder('trips', 'Trips')] });

      // Waits for the card: `folders` starts empty and is only populated by the on-mount fetch,
      // so the card does not exist on the first paint.
      await expect.element(page.getByTestId('space-album-folder-card-menu')).toBeInTheDocument();
      const menu = page.getByTestId('space-album-folder-card-menu').element() as HTMLElement;
      await userEvent.click(menu.querySelector('button')!);
      await userEvent.click(page.getByText('Delete folder'));

      await vi.waitFor(() => expect(sdkMock.deleteSharedSpaceAlbumFolder).toHaveBeenCalled());
      await vi.waitFor(() => expect(invalidateAll).toHaveBeenCalled());
    });

    it('toggle show-in-timeline calls updateSharedSpaceAlbum and flips optimistic state', async () => {
      sdkMock.updateSharedSpaceAlbum.mockResolvedValue(undefined as never);
      modalManagerMock.show.mockResolvedValue({ confirmed: true, alsoHideFromMyTimeline: false });
      const album = makeAlbum({ id: 'album-1', albumName: 'Vacation', showInTimeline: true });
      await renderPage([album], SharedSpaceRole.Editor);

      // Open the card's ⋯ context menu
      const menuContainer = page.getByTestId('space-album-card-menu').element() as HTMLElement;
      const menuButton = menuContainer.querySelector('button');
      expect(menuButton).not.toBeNull();
      await userEvent.click(menuButton!);

      // Click "Hide this album from the space's photos" (showInTimeline=true → shows hide option;
      // this is the editor-gated shared flag, distinct from the "my timeline" item above it).
      await expect.element(page.getByText("Hide this album from the space's photos")).toBeInTheDocument();
      const toggleOption = page.getByText("Hide this album from the space's photos").element() as HTMLElement;
      await userEvent.click(toggleOption);

      await vi.waitFor(() =>
        expect(sdkMock.updateSharedSpaceAlbum).toHaveBeenCalledWith({
          id: 'space-1',
          albumId: 'album-1',
          sharedSpaceAlbumLinkUpdateDto: { showInTimeline: false },
        }),
      );

      // Optimistic flip: "hidden from the space's photos" label should now appear
      await expect.element(page.getByText(/Hidden from the space's photos/)).toBeInTheDocument();
      await vi.waitFor(() => expect(invalidateAll).toHaveBeenCalled());
    });

    // ── Owner equivalents for unlink and toggle ──────────────────────────────

    it('owner can unlink: after confirm resolves true, calls unlinkAlbum', async () => {
      modalManagerMock.showDialog.mockResolvedValue(true);
      sdkMock.unlinkAlbum.mockResolvedValue(undefined as never);
      sdkMock.getSharedSpaceAlbums.mockResolvedValue([]);
      const album = makeAlbum({ id: 'album-1', albumName: 'Vacation' });
      await renderPage([album], SharedSpaceRole.Owner);

      const menuContainer = page.getByTestId('space-album-card-menu').element() as HTMLElement;
      const menuButton = menuContainer.querySelector('button');
      expect(menuButton).not.toBeNull();
      await userEvent.click(menuButton!);

      await expect.element(page.getByText('Unlink album')).toBeInTheDocument();

      const unlinkOption = page.getByText('Unlink album').element() as HTMLElement;
      await userEvent.click(unlinkOption);

      await vi.waitFor(() => expect(sdkMock.unlinkAlbum).toHaveBeenCalledWith({ id: 'space-1', albumId: 'album-1' }));
    });

    it('owner can toggle show-in-timeline: calls updateSharedSpaceAlbum', async () => {
      sdkMock.updateSharedSpaceAlbum.mockResolvedValue(undefined as never);
      modalManagerMock.show.mockResolvedValue({ confirmed: true, alsoHideFromMyTimeline: false });
      const album = makeAlbum({ id: 'album-1', albumName: 'Vacation', showInTimeline: true });
      await renderPage([album], SharedSpaceRole.Owner);

      const menuContainer = page.getByTestId('space-album-card-menu').element() as HTMLElement;
      const menuButton = menuContainer.querySelector('button');
      expect(menuButton).not.toBeNull();
      await userEvent.click(menuButton!);

      await expect.element(page.getByText("Hide this album from the space's photos")).toBeInTheDocument();

      const toggleOption = page.getByText("Hide this album from the space's photos").element() as HTMLElement;
      await userEvent.click(toggleOption);

      await vi.waitFor(() =>
        expect(sdkMock.updateSharedSpaceAlbum).toHaveBeenCalledWith({
          id: 'space-1',
          albumId: 'album-1',
          sharedSpaceAlbumLinkUpdateDto: { showInTimeline: false },
        }),
      );
    });

    // The editor dialog's checked-by-default "also hide from my own timeline" checkbox writes
    // ONLY the actor's own row, via the member-only endpoint — never a bulk/cross-member write.
    it('the editor dialog\'s "also hide from my timeline" checkbox additionally writes the actor\'s own row', async () => {
      sdkMock.updateSharedSpaceAlbum.mockResolvedValue(undefined as never);
      sdkMock.updateAlbumTimelineForMember.mockResolvedValue(undefined as never);
      modalManagerMock.show.mockResolvedValue({ confirmed: true, alsoHideFromMyTimeline: true });
      const album = makeAlbum({ id: 'album-1', albumName: 'Vacation', showInTimeline: true });
      await renderPage([album], SharedSpaceRole.Owner);

      const menuButton = page.getByTestId('space-album-card-menu').element().querySelector('button');
      await userEvent.click(menuButton!);
      await userEvent.click(page.getByText("Hide this album from the space's photos"));

      await vi.waitFor(() =>
        expect(sdkMock.updateSharedSpaceAlbum).toHaveBeenCalledWith({
          id: 'space-1',
          albumId: 'album-1',
          sharedSpaceAlbumLinkUpdateDto: { showInTimeline: false },
        }),
      );
      await vi.waitFor(() =>
        expect(sdkMock.updateAlbumTimelineForMember).toHaveBeenCalledWith({
          id: 'space-1',
          albumId: 'album-1',
          sharedSpaceAlbumMemberTimelineDto: { showInTimeline: false },
        }),
      );
    });

    // Partial failure: the shared flag write SUCCEEDED, so the server state has already changed.
    // If the follow-up own-row write throws, the page must still reconcile with the server —
    // otherwise the row keeps rendering "Hide from the space's photos" for a flag that is already
    // off, and only a manual reload fixes it.
    it('still reconciles with the server when the second (own-row) write fails', async () => {
      sdkMock.updateSharedSpaceAlbum.mockResolvedValue(undefined as never);
      sdkMock.updateAlbumTimelineForMember.mockRejectedValue(new Error('boom') as never);
      modalManagerMock.show.mockResolvedValue({ confirmed: true, alsoHideFromMyTimeline: true });
      const album = makeAlbum({ id: 'album-1', albumName: 'Vacation', showInTimeline: true });
      await renderPage([album], SharedSpaceRole.Owner);

      const menuButton = page.getByTestId('space-album-card-menu').element().querySelector('button');
      await userEvent.click(menuButton!);
      await userEvent.click(page.getByText("Hide this album from the space's photos"));

      await vi.waitFor(() => expect(sdkMock.updateAlbumTimelineForMember).toHaveBeenCalled());
      await vi.waitFor(() => expect(invalidateAll).toHaveBeenCalled());
    });

    it('leaving the "also hide from my timeline" checkbox unticked writes only the shared flag', async () => {
      sdkMock.updateSharedSpaceAlbum.mockResolvedValue(undefined as never);
      modalManagerMock.show.mockResolvedValue({ confirmed: true, alsoHideFromMyTimeline: false });
      const album = makeAlbum({ id: 'album-1', albumName: 'Vacation', showInTimeline: true });
      await renderPage([album], SharedSpaceRole.Owner);

      const menuButton = page.getByTestId('space-album-card-menu').element().querySelector('button');
      await userEvent.click(menuButton!);
      await userEvent.click(page.getByText("Hide this album from the space's photos"));

      await vi.waitFor(() => expect(sdkMock.updateSharedSpaceAlbum).toHaveBeenCalled());
      expect(sdkMock.updateAlbumTimelineForMember).not.toHaveBeenCalled();
    });

    it('the editor dialog: does nothing when dismissed', async () => {
      modalManagerMock.show.mockResolvedValue(undefined);
      const album = makeAlbum({ id: 'album-1', albumName: 'Vacation', showInTimeline: true });
      await renderPage([album], SharedSpaceRole.Owner);

      const menuButton = page.getByTestId('space-album-card-menu').element().querySelector('button');
      await userEvent.click(menuButton!);
      await userEvent.click(page.getByText("Hide this album from the space's photos"));

      await vi.waitFor(() => expect(modalManagerMock.show).toHaveBeenCalled());
      expect(sdkMock.updateSharedSpaceAlbum).not.toHaveBeenCalled();
      expect(sdkMock.updateAlbumTimelineForMember).not.toHaveBeenCalled();
    });

    it('create: creates an album, links it, and navigates to the space album route', async () => {
      sdkMock.createAlbum.mockResolvedValue({ id: 'new-1', albumName: '' } as AlbumResponseDto);
      sdkMock.linkAlbum.mockResolvedValue(undefined as never);
      await renderPage([makeAlbum({ id: 'a' })], SharedSpaceRole.Owner);
      await userEvent.click(page.getByTestId('create-album-button'));
      await vi.waitFor(() => expect(sdkMock.linkAlbum).toHaveBeenCalledWith({ id: BASE_SPACE.id, albumId: 'new-1' }));
      expect(goto).toHaveBeenCalledWith(`/spaces/${BASE_SPACE.id}/albums/new-1`);
    });

    it('empty-state create: creates an album, links it, and navigates to the space album route', async () => {
      sdkMock.createAlbum.mockResolvedValue({ id: 'new-1', albumName: '' } as AlbumResponseDto);
      sdkMock.linkAlbum.mockResolvedValue(undefined as never);
      await renderPage([], SharedSpaceRole.Editor);

      await userEvent.click(page.getByTestId('empty-create-album-button'));

      await vi.waitFor(() => expect(sdkMock.linkAlbum).toHaveBeenCalledWith({ id: BASE_SPACE.id, albumId: 'new-1' }));
      expect(goto).toHaveBeenCalledWith(`/spaces/${BASE_SPACE.id}/albums/new-1`);
    });

    it('empty-state New folder opens the folder-name modal and creates the folder at the root', async () => {
      modalManagerMock.show.mockResolvedValue('Trips');
      sdkMock.createSharedSpaceAlbumFolder.mockResolvedValue(makeFolder('trips', 'Trips'));
      await renderPage([], SharedSpaceRole.Editor);

      await userEvent.click(page.getByTestId('empty-create-folder-button'));

      await vi.waitFor(() =>
        expect(sdkMock.createSharedSpaceAlbumFolder).toHaveBeenCalledWith({
          id: 'space-1',
          sharedSpaceAlbumFolderCreateDto: { name: 'Trips', parentId: null },
        }),
      );
    });

    it('create succeeds but link fails → toast, no navigation, reload', async () => {
      sdkMock.createAlbum.mockResolvedValue({ id: 'new-1', albumName: '' } as AlbumResponseDto);
      sdkMock.linkAlbum.mockRejectedValue(new Error('nope'));
      await renderPage([makeAlbum({ id: 'a' })], SharedSpaceRole.Owner);
      await userEvent.click(page.getByTestId('create-album-button'));
      await vi.waitFor(() => expect(sdkMock.linkAlbum).toHaveBeenCalled());
      expect(goto).not.toHaveBeenCalled();
      expect(sdkMock.getSharedSpaceAlbums).toHaveBeenCalled(); // reload
    });

    it('viewer sees no Create/Link buttons', async () => {
      await renderPage([makeAlbum({ id: 'a' })], SharedSpaceRole.Viewer);
      await expect.element(page.getByTestId('create-album-button')).not.toBeInTheDocument();
      await expect.element(page.getByTestId('link-album-button')).not.toBeInTheDocument();
    });
  });

  describe('album link/unlink events', () => {
    it('emits SpaceUnlinkAlbum after a confirmed unlink', async () => {
      const emitSpy = vi.spyOn(eventManager, 'emit');
      modalManagerMock.showDialog.mockResolvedValue(true);
      sdkMock.unlinkAlbum.mockResolvedValue(undefined as never);
      sdkMock.getSharedSpaceAlbums.mockResolvedValue([]);
      const album = makeAlbum({ id: 'album-1', albumName: 'Vacation' });
      await renderPage([album], SharedSpaceRole.Editor);

      const menuContainer = page.getByTestId('space-album-card-menu').element() as HTMLElement;
      const menuButton = menuContainer.querySelector('button');
      expect(menuButton).not.toBeNull();
      await userEvent.click(menuButton!);

      await expect.element(page.getByText('Unlink album')).toBeInTheDocument();

      const unlinkOption = page.getByText('Unlink album').element() as HTMLElement;
      await userEvent.click(unlinkOption);

      await vi.waitFor(() => expect(emitSpy).toHaveBeenCalledWith('SpaceUnlinkAlbum', { spaceId: 'space-1' }));
      emitSpy.mockRestore();
    });

    it('emits SpaceLinkAlbum after creating and linking a new album', async () => {
      const emitSpy = vi.spyOn(eventManager, 'emit');
      sdkMock.createAlbum.mockResolvedValue({ id: 'new-1', albumName: '' } as AlbumResponseDto);
      sdkMock.linkAlbum.mockResolvedValue(undefined as never);
      await renderPage([makeAlbum({ id: 'a' })], SharedSpaceRole.Owner);

      await userEvent.click(page.getByTestId('create-album-button'));

      await vi.waitFor(() => expect(emitSpy).toHaveBeenCalledWith('SpaceLinkAlbum', { spaceId: BASE_SPACE.id }));
      emitSpy.mockRestore();
    });
  });

  describe('folders', () => {
    // W-02
    it('W-02: opening a folder pushes ?folder= onto the URL', async () => {
      await renderPage([], SharedSpaceRole.Editor, { folders: [makeFolder('trips', 'Trips')] });

      await expect.element(page.getByTestId('space-album-folder-card-open')).toBeInTheDocument();

      const openButton = page.getByTestId('space-album-folder-card-open').element() as HTMLElement;
      await userEvent.click(openButton);

      expect(goto).toHaveBeenCalledWith(expect.stringContaining('folder=trips'));
    });

    // W-03
    it('W-03: a breadcrumb crumb navigates up one level', async () => {
      await renderPage([], SharedSpaceRole.Editor, {
        folders: [makeFolder('trips', 'Trips'), makeFolder('y2026', '2026', 'trips')],
        folderParam: 'y2026',
      });

      await expect.element(page.getByTestId('breadcrumb-trips')).toBeInTheDocument();

      const crumb = page.getByTestId('breadcrumb-trips').element() as HTMLElement;
      await userEvent.click(crumb);

      expect(goto).toHaveBeenCalledWith(expect.stringContaining('folder=trips'));
    });

    // W-04: the drill-in is a real navigation, so browser back is free — this asserts we use
    // goto() with history rather than a replaceState navigation (which would collapse browser
    // back). Reads the mock call directly rather than toHaveBeenCalledWith, since that matcher
    // is arity-sensitive and navigateToFolder() calls goto() with a single argument. Asserting
    // goto was called at all first matters: `.mock.calls.at(-1) ?? []` silently destructures to
    // `options: undefined` if it never fired, and `expect(undefined).not.toEqual(objectContaining
    // (...))` passes — a click that does nothing would pass this test without that assertion.
    it('W-04: drill-in uses history navigation so browser back works', async () => {
      await renderPage([], SharedSpaceRole.Editor, { folders: [makeFolder('trips', 'Trips')] });

      await expect.element(page.getByTestId('space-album-folder-card-open')).toBeInTheDocument();

      const openButton = page.getByTestId('space-album-folder-card-open').element() as HTMLElement;
      await userEvent.click(openButton);

      expect(goto).toHaveBeenCalled();
      const [, options] = vi.mocked(goto).mock.calls.at(-1) ?? [];
      expect(options).not.toEqual(expect.objectContaining({ replaceState: true }));
    });

    // W-05: a space with no folders must be pixel-identical to today.
    it('W-05: renders no breadcrumb when the space has no folders', async () => {
      await renderPage([makeAlbum({ id: 'a1', albumName: 'Rome' })], SharedSpaceRole.Editor, { folders: [] });

      await expect.element(page.getByText('Rome')).toBeInTheDocument();
      await expect.element(page.getByTestId('space-album-folder-breadcrumb')).not.toBeInTheDocument();
    });

    // W-06: another editor deleting the folder you have open must not break your page.
    it('W-06: falls back to the root and strips an unknown ?folder=', async () => {
      await renderPage([makeAlbum({ id: 'a1', albumName: 'Rome' })], SharedSpaceRole.Editor, {
        folders: [makeFolder('trips', 'Trips')],
        folderParam: 'deleted',
      });

      await expect.element(page.getByText('Rome')).toBeInTheDocument();
      await vi.waitFor(() =>
        expect(goto).toHaveBeenCalledWith(expect.not.stringContaining('folder='), { replaceState: true }),
      );
    });

    // Finding: `folders.length > 0` can't distinguish "haven't loaded yet" from "genuinely zero
    // folders" — a space whose last folder was just deleted left a dangling ?folder= forever.
    it('strips ?folder= when the space has been emptied down to zero folders', async () => {
      await renderPage([makeAlbum({ id: 'a1', albumName: 'Rome' })], SharedSpaceRole.Editor, {
        folders: [],
        folderParam: 'trips',
      });

      await expect.element(page.getByText('Rome')).toBeInTheDocument();
      await vi.waitFor(() =>
        expect(goto).toHaveBeenCalledWith(expect.not.stringContaining('folder='), { replaceState: true }),
      );
    });

    // W-10: search is not folder state — clearing it must restore where you were.
    it('W-10: clearing the search returns to the folder you were in', async () => {
      await renderPage([makeAlbum({ id: 'a1', albumName: 'Rome', folderId: 'trips' })], SharedSpaceRole.Editor, {
        folders: [makeFolder('trips', 'Trips')],
        folderParam: 'trips',
      });

      await expect.element(page.getByTestId('space-album-folder-breadcrumb')).toBeInTheDocument();
      const search = page.getByTestId('space-albums-search').element() as HTMLElement;

      fireEvent('input', search, { target: { value: 'zzz' } });
      await expect.element(page.getByText('Rome')).not.toBeInTheDocument();

      fireEvent('input', search, { target: { value: '' } });

      await expect.element(page.getByText('Rome')).toBeInTheDocument();
      await expect.element(page.getByTestId('space-album-folder-breadcrumb')).toBeInTheDocument();
    });

    // A search hides the breadcrumb AND every folder row, but leaves "New folder" and "Link album"
    // enabled — and both still target `currentFolderId`. So creating a folder while searching
    // inside "Trips" puts it under Trips, with nothing on screen saying so, and nothing visible
    // afterwards because search hides folders. The user's only feedback is the name-conflict 400
    // they get when they try again. Clearing the query on success is what makes the result appear
    // where it actually landed.
    it('clears an active search after creating a folder, so the new folder is visible', async () => {
      modalManagerMock.show.mockResolvedValue('Rome 2026');
      sdkMock.createSharedSpaceAlbumFolder.mockResolvedValue({} as SharedSpaceAlbumFolderDto);
      await renderPage([makeAlbum({ id: 'a1', albumName: 'Rome', folderId: 'trips' })], SharedSpaceRole.Editor, {
        folders: [makeFolder('trips', 'Trips')],
        folderParam: 'trips',
      });

      await expect.element(page.getByTestId('space-album-folder-breadcrumb')).toBeInTheDocument();
      const search = page.getByTestId('space-albums-search').element() as HTMLElement;
      fireEvent('input', search, { target: { value: 'zzz' } });
      await expect.element(page.getByTestId('space-album-folder-breadcrumb')).not.toBeInTheDocument();

      await userEvent.click(page.getByTestId('create-folder-button'));

      // Back out of search: the breadcrumb returns, so the user can see the level the folder
      // was created in.
      await expect.element(page.getByTestId('space-album-folder-breadcrumb')).toBeInTheDocument();
      expect((search as HTMLInputElement).value).toBe('');
    });

    it('clears an active search after linking an album', async () => {
      modalManagerMock.show.mockResolvedValue(1);
      await renderPage([makeAlbum({ id: 'a1', albumName: 'Rome', folderId: 'trips' })], SharedSpaceRole.Editor, {
        folders: [makeFolder('trips', 'Trips')],
        folderParam: 'trips',
      });

      await expect.element(page.getByTestId('space-album-folder-breadcrumb')).toBeInTheDocument();
      const search = page.getByTestId('space-albums-search').element() as HTMLElement;
      fireEvent('input', search, { target: { value: 'zzz' } });

      await userEvent.click(page.getByTestId('link-album-button'));

      await vi.waitFor(() => expect((search as HTMLInputElement).value).toBe(''));
    });

    // The control: a create with no search active must not disturb anything, and in particular
    // must not be the reason the two tests above pass.
    it('leaves the search box alone when creating a folder with no search active', async () => {
      modalManagerMock.show.mockResolvedValue('Rome 2026');
      sdkMock.createSharedSpaceAlbumFolder.mockResolvedValue({} as SharedSpaceAlbumFolderDto);
      await renderPage([makeAlbum({ id: 'a1', albumName: 'Rome' })], SharedSpaceRole.Editor);

      await userEvent.click(page.getByTestId('create-folder-button'));

      await vi.waitFor(() => expect(sdkMock.createSharedSpaceAlbumFolder).toHaveBeenCalled());
      expect((page.getByTestId('space-albums-search').element() as HTMLInputElement).value).toBe('');
    });

    // W-16: one request, not link-then-move.
    it('W-16: creating an album inside a folder links it straight into that folder', async () => {
      sdkMock.createAlbum.mockResolvedValue({ id: 'new-1', albumName: '' } as AlbumResponseDto);
      sdkMock.linkAlbum.mockResolvedValue(undefined as never);
      await renderPage([], SharedSpaceRole.Editor, {
        folders: [makeFolder('trips', 'Trips')],
        folderParam: 'trips',
      });

      await expect.element(page.getByTestId('create-album-button')).toBeInTheDocument();

      const createButton = page.getByTestId('create-album-button').element() as HTMLElement;
      await userEvent.click(createButton);

      await vi.waitFor(() =>
        expect(sdkMock.linkAlbum).toHaveBeenCalledWith(expect.objectContaining({ folderId: 'trips' })),
      );
    });

    // Finding: the breadcrumb was gated only on folders.length > 0, so it stayed visible during a
    // search — showing e.g. "Albums › Trips" while the results underneath are actually
    // space-wide, misrepresenting where they come from.
    it('W-09: hides the breadcrumb while searching', async () => {
      await renderPage([makeAlbum({ id: 'a1', albumName: 'Rome', folderId: 'trips' })], SharedSpaceRole.Editor, {
        folders: [makeFolder('trips', 'Trips')],
        folderParam: 'trips',
      });

      await expect.element(page.getByTestId('space-album-folder-breadcrumb')).toBeInTheDocument();
      const search = page.getByTestId('space-albums-search').element() as HTMLElement;
      fireEvent('input', search, { target: { value: 'rom' } });

      await expect.element(page.getByTestId('space-album-folder-breadcrumb')).not.toBeInTheDocument();
    });

    // Finding: reload() used an atomic Promise.all, so a folders-fetch failure also prevented the
    // albums refresh from ever landing (the destructuring assignment never runs when either
    // promise rejects) — and, without foldersUnavailable threaded through, any album that lives
    // in a folder was invisible forever since root-level filtering only shows folderId === null.
    it('a folders-fetch failure still refreshes albums and degrades to a flat, unscoped list', async () => {
      // linkedAlbums: [] at mount — only the reload's resolved albums (below) contain Rome/
      // Venice, so a passing assertion proves the reload actually landed despite the rejection.
      await renderPage(
        [makeAlbum({ id: 'a1', albumName: 'Rome' }), makeAlbum({ id: 'a2', albumName: 'Venice', folderId: 'trips' })],
        SharedSpaceRole.Editor,
        { foldersRejects: true, linkedAlbums: [] },
      );

      await expect.element(page.getByText('Rome')).toBeInTheDocument();
      await expect.element(page.getByText('Venice')).toBeInTheDocument();
    });

    // Finding: `foldersUnavailable` was driven off "most recent fetch failed" alone. Once a
    // folders fetch has succeeded at least once, a LATER reload (e.g. from creating a folder)
    // deliberately keeps the stale-but-usable `folders` list on a failure — but the breadcrumb
    // and currentFolderId are derived from that same stale list, so if the flat-list fallback also
    // fires here, the breadcrumb keeps saying "you are in Trips" while the content underneath
    // flattens to every album in the space. Content must keep agreeing with the breadcrumb: still
    // scoped to Trips (Rome, which lives there) and NOT showing Venice (which lives at the root).
    it('a folder-fetch failure after a prior success keeps scoping by the stale tree instead of flattening', async () => {
      const folders = [makeFolder('trips', 'Trips')];
      const albums = [
        makeAlbum({ id: 'a1', albumName: 'Rome', folderId: 'trips' }),
        makeAlbum({ id: 'a2', albumName: 'Venice', folderId: null }),
      ];
      modalManagerMock.show.mockResolvedValue('Souvenirs');
      sdkMock.createSharedSpaceAlbumFolder.mockResolvedValue(makeFolder('souvenirs', 'Souvenirs', 'trips'));

      await renderPage(albums, SharedSpaceRole.Editor, { folders, folderParam: 'trips' });

      await expect.element(page.getByTestId('space-album-folder-breadcrumb')).toBeInTheDocument();
      await expect.element(page.getByText('Rome')).toBeInTheDocument();
      await expect.element(page.getByText('Venice')).not.toBeInTheDocument();

      // The NEXT folders fetch (triggered by creating a folder, which reload()s afterward) fails;
      // the albums half of that same reload still succeeds.
      sdkMock.getSharedSpaceAlbumFolders.mockRejectedValueOnce(new Error('network error'));

      await userEvent.click(page.getByTestId('create-folder-button'));

      await vi.waitFor(() => expect(sdkMock.createSharedSpaceAlbumFolder).toHaveBeenCalled());
      await vi.waitFor(() => expect(sdkMock.getSharedSpaceAlbumFolders).toHaveBeenCalledTimes(2));

      // Still "inside Trips" per the breadcrumb, and the content underneath must still agree —
      // Rome (scoped to Trips) visible, Venice (root-level) still hidden, not flattened.
      await expect.element(page.getByTestId('space-album-folder-breadcrumb')).toMatchTextContent('Trips');
      await expect.element(page.getByText('Rome')).toBeInTheDocument();
      await expect.element(page.getByText('Venice')).not.toBeInTheDocument();
    });
  });

  describe('drag and drop', () => {
    // W-12
    it('W-12: dropping an album on a folder calls the move endpoint', async () => {
      await renderPage([makeAlbum({ id: 'a1', albumName: 'Rome' })], SharedSpaceRole.Editor, {
        folders: [makeFolder('trips', 'Trips')],
      });

      const accepted = await dropOnFolder({ kind: 'album', id: 'a1' }, 'trips');

      // dragover accepted the drop (preventDefault ran) — a real browser only lets `drop` fire
      // at all when this is true, so this is what actually gates the request, not merely
      // handleDropItem's own after-the-fact canDrop re-check.
      expect(accepted).toBe(true);
      await vi.waitFor(() =>
        expect(sdkMock.setSharedSpaceAlbumFolder).toHaveBeenCalledWith(
          expect.objectContaining({ albumId: 'a1', sharedSpaceAlbumFolderMoveAlbumDto: { folderId: 'trips' } }),
        ),
      );
    });

    // The [spaceId] layout caches linkedAlbums, and each row's folderId is what the album detail
    // page's back button navigates to. Refreshing only this page's state leaves that cache stale,
    // so a just-moved album sends you back to the folder it used to live in.
    it('invalidates the layout cache after moving an album, so back lands in the new folder', async () => {
      await renderPage([makeAlbum({ id: 'a1', albumName: 'Rome' })], SharedSpaceRole.Editor, {
        folders: [makeFolder('trips', 'Trips')],
      });

      await dropOnFolder({ kind: 'album', id: 'a1' }, 'trips');

      await vi.waitFor(() => expect(sdkMock.setSharedSpaceAlbumFolder).toHaveBeenCalled());
      await vi.waitFor(() => expect(invalidateAll).toHaveBeenCalled());
    });

    // W-12, folder variant: dropping a folder onto another folder calls the folder-move endpoint.
    it('W-12: dropping a folder on another folder calls the folder move endpoint', async () => {
      await renderPage([], SharedSpaceRole.Editor, {
        folders: [makeFolder('trips', 'Trips'), makeFolder('family', 'Family')],
      });

      const accepted = await dropOnFolder({ kind: 'folder', id: 'trips' }, 'family');

      expect(accepted).toBe(true);
      await vi.waitFor(() =>
        expect(sdkMock.updateSharedSpaceAlbumFolder).toHaveBeenCalledWith({
          id: 'space-1',
          folderId: 'trips',
          sharedSpaceAlbumFolderUpdateDto: { parentId: 'family' },
        }),
      );
    });

    // W-13: a folder cannot be dropped onto its own descendant. Standing inside "Trips" so its
    // children actually render as folder cards to drop onto — at the space root, "2026" and
    // "Italy" are nested under "Trips" and never appear in the grid at all.
    it('W-13: fires no request for a folder dropped onto its own descendant, and proves the handler ran via a legal drop in the same view', async () => {
      await renderPage([makeAlbum({ id: 'a1', albumName: 'Rome', folderId: 'italy' })], SharedSpaceRole.Editor, {
        folders: [
          makeFolder('trips', 'Trips'),
          makeFolder('y2026', '2026', 'trips'),
          makeFolder('italy', 'Italy', 'trips'),
        ],
        folderParam: 'trips',
      });

      // Invalid: "y2026" is a descendant of "trips" — dropping trips onto it must be a no-op.
      // dragover never accepts (never preventDefault()s), so — matching a real browser — `drop`
      // never even fires.
      const invalidAccepted = await dropOnFolder({ kind: 'folder', id: 'trips' }, 'y2026');
      expect(invalidAccepted).toBe(false);
      expect(sdkMock.setSharedSpaceAlbumFolder).not.toHaveBeenCalled();
      expect(sdkMock.updateSharedSpaceAlbumFolder).not.toHaveBeenCalled();

      // Prove the drop handler actually ran (rather than the event never reaching it at all): a
      // legal drop in the very same view — moving Rome from Italy into 2026 — does fire a request.
      const validAccepted = await dropOnFolder({ kind: 'album', id: 'a1' }, 'y2026');
      expect(validAccepted).toBe(true);
      await vi.waitFor(() =>
        expect(sdkMock.setSharedSpaceAlbumFolder).toHaveBeenCalledWith(
          expect.objectContaining({ albumId: 'a1', sharedSpaceAlbumFolderMoveAlbumDto: { folderId: 'y2026' } }),
        ),
      );
    });

    // W-14: dropping onto the parent it already has is a no-op, so no request should fire.
    it('W-14: fires no request for an album dropped onto the folder it already sits in, and proves the handler ran via a legal drop in the same view', async () => {
      await renderPage(
        [makeAlbum({ id: 'a1', albumName: 'Rome', folderId: 'trips' }), makeAlbum({ id: 'a2', albumName: 'Venice' })],
        SharedSpaceRole.Editor,
        { folders: [makeFolder('trips', 'Trips')] },
      );

      // Invalid: a1 already sits in "trips".
      const invalidAccepted = await dropOnFolder({ kind: 'album', id: 'a1' }, 'trips');
      expect(invalidAccepted).toBe(false);
      expect(sdkMock.setSharedSpaceAlbumFolder).not.toHaveBeenCalled();

      // Prove the handler ran: a2, which does NOT already sit in "trips", legally drops there.
      const validAccepted = await dropOnFolder({ kind: 'album', id: 'a2' }, 'trips');
      expect(validAccepted).toBe(true);
      await vi.waitFor(() =>
        expect(sdkMock.setSharedSpaceAlbumFolder).toHaveBeenCalledWith(
          expect.objectContaining({ albumId: 'a2', sharedSpaceAlbumFolderMoveAlbumDto: { folderId: 'trips' } }),
        ),
      );
    });

    // W-14, folder variant: dropping a folder onto the parent it already has is also a no-op.
    // Rendered at the space root (not inside "trips") so "trips" itself — the target — actually
    // renders as a folder card; "y2026" being dragged is a synthesized payload, not something
    // read off the DOM, so it need not be visible itself.
    it('W-14: fires no request for a folder dropped onto the parent it already has', async () => {
      await renderPage([], SharedSpaceRole.Editor, {
        folders: [makeFolder('trips', 'Trips'), makeFolder('y2026', '2026', 'trips')],
      });

      const accepted = await dropOnFolder({ kind: 'folder', id: 'y2026' }, 'trips');

      expect(accepted).toBe(false);
      expect(sdkMock.setSharedSpaceAlbumFolder).not.toHaveBeenCalled();
      expect(sdkMock.updateSharedSpaceAlbumFolder).not.toHaveBeenCalled();
    });

    // Mutation coverage: handleDropItem's OWN canDrop guard (+page.svelte) had zero coverage of
    // its own — every "invalid drop" test above goes through dropOnFolder, which only fires
    // `drop` when the preceding dragover accepted, so those `not.toHaveBeenCalled()` assertions
    // only ever run in a branch where no drop event fired at all. The folder card's own `ondrop`
    // (space-album-folder-card.svelte) has no canDrop check of its own — it forwards straight to
    // onDropItem — so handleDropItem's guard is the only thing standing between an illegal drop
    // and the SDK once dragover is bypassed. Dispatching `drop` directly, with no dragover at
    // all, exercises exactly that: a synthetic `drop` event does not require a prior
    // preventDefault()'d dragover the way a real drag does, so this reaches the guard even
    // though a real browser never would have let the drop fire in the first place.
    it("handleDropItem's own canDrop guard rejects an invalid drop even without a preceding dragover", async () => {
      await renderPage([makeAlbum({ id: 'a1', albumName: 'Rome', folderId: 'trips' })], SharedSpaceRole.Editor, {
        folders: [makeFolder('trips', 'Trips')],
      });

      const dataTransfer = makeFakeDataTransfer();
      // a1 already sits in "trips" — an illegal, no-op drop per canDrop.
      writeDragPayload(dataTransfer, { kind: 'album', id: 'a1' });

      await expect.element(page.getByTestId('space-album-folder-card')).toBeInTheDocument();

      const card = page.getByTestId('space-album-folder-card').element() as HTMLElement;
      fireEvent('drop', card, { dataTransfer }); // no preceding dragover

      expect(sdkMock.setSharedSpaceAlbumFolder).not.toHaveBeenCalled();
      expect(sdkMock.updateSharedSpaceAlbumFolder).not.toHaveBeenCalled();
    });

    // W-15
    it('W-15: rolls the optimistic move back and toasts when the request fails', async () => {
      sdkMock.setSharedSpaceAlbumFolder.mockRejectedValueOnce(new Error('boom'));
      await renderPage([makeAlbum({ id: 'a1', albumName: 'Rome' })], SharedSpaceRole.Editor, {
        folders: [makeFolder('trips', 'Trips')],
      });
      await expect.element(page.getByTestId('space-album-folder-card')).toBeInTheDocument();

      // The reload triggered by the failed move ALSO fails on its albums half. Without this, the
      // reload's own (successful) re-fetch of the never-actually-changed server state would make
      // "Rome still at the root" true even if the manual rollback assignment were deleted —
      // isolating that failure is what makes the assertion below actually exercise the rollback.
      sdkMock.getSharedSpaceAlbums.mockRejectedValueOnce(new Error('network error'));

      await dropOnFolder({ kind: 'album', id: 'a1' }, 'trips');

      // The request was actually attempted (proves the optimistic-apply branch ran)...
      await vi.waitFor(() =>
        expect(sdkMock.setSharedSpaceAlbumFolder).toHaveBeenCalledWith(
          expect.objectContaining({ albumId: 'a1', sharedSpaceAlbumFolderMoveAlbumDto: { folderId: 'trips' } }),
        ),
      );
      // The move-specific message, not merely "handleError fired at all" — reload()'s own
      // (also-rejected, for the isolation reason above) albums refetch fires its OWN handleError
      // call with a different message ("Failed to load albums"), so a bare toHaveBeenCalled()
      // would stay green even with the move's own handleError call deleted entirely.
      await vi.waitFor(() => expect(handleErrorMock).toHaveBeenCalledWith(expect.anything(), 'Unable to move'));
      // ...but rolled back: still visible at the root, where it started, not stranded in "trips".
      await expect.element(page.getByText('Rome')).toBeInTheDocument();
    });

    // W-15, folder variant: the same optimistic-apply-then-rollback behaviour applies to a
    // failed folder move, not just an album move.
    it('W-15: rolls back a failed folder move and toasts', async () => {
      sdkMock.updateSharedSpaceAlbumFolder.mockRejectedValueOnce(new Error('boom'));
      await renderPage([], SharedSpaceRole.Editor, {
        folders: [makeFolder('trips', 'Trips'), makeFolder('family', 'Family')],
      });
      page.getByTestId('space-album-folder-card').elements();

      // Isolates the manual rollback from reload()'s own re-fetch, exactly as the album variant
      // above does — without this, reload's successful (unrelated) refetch of the
      // never-actually-changed server state would make "still at the root" true regardless of
      // whether the rollback assignment itself ran.
      sdkMock.getSharedSpaceAlbumFolders.mockRejectedValueOnce(new Error('network error'));

      await dropOnFolder({ kind: 'folder', id: 'trips' }, 'family');

      await vi.waitFor(() =>
        expect(sdkMock.updateSharedSpaceAlbumFolder).toHaveBeenCalledWith({
          id: 'space-1',
          folderId: 'trips',
          sharedSpaceAlbumFolderUpdateDto: { parentId: 'family' },
        }),
      );
      // Same reasoning as the album variant above: the specific move message, not a bare
      // "something called handleError" that reload()'s own rejected folders refetch would
      // also satisfy on its own.
      await vi.waitFor(() => expect(handleErrorMock).toHaveBeenCalledWith(expect.anything(), 'Unable to move'));
      // Rolled back: "Trips" is still a root-level folder card, not moved under "Family".
      await expect.element(page.getByText('Trips')).toBeInTheDocument();
    });

    // W-19: the folder was deleted by another editor between our render and this drop. Same
    // failure path as any other rejection — rollback plus toast, then it vanishes on reload.
    it('W-19: handles a drop onto a folder deleted server-side', async () => {
      sdkMock.setSharedSpaceAlbumFolder.mockRejectedValueOnce(new Error('Folder not found'));
      await renderPage([makeAlbum({ id: 'a1', albumName: 'Rome' })], SharedSpaceRole.Editor, {
        folders: [makeFolder('trips', 'Trips')],
      });
      await expect.element(page.getByTestId('space-album-folder-card')).toBeInTheDocument();

      // The reload triggered by the failed move: the folders half discovers the target is gone
      // (W-19's actual scenario) — queued AFTER the initial render so it doesn't also swallow the
      // mount-time fetch. The albums half is made to fail too, isolating the manual rollback from
      // reload()'s own re-fetch (see the W-15 comment above for why that distinction matters).
      sdkMock.getSharedSpaceAlbumFolders.mockResolvedValueOnce([]);
      sdkMock.getSharedSpaceAlbums.mockRejectedValueOnce(new Error('network error'));

      await dropOnFolder({ kind: 'album', id: 'a1' }, 'trips');

      // The move-specific message — see the W-15 comment above for why a bare toHaveBeenCalled()
      // can't tell "the move's own handleError call ran" apart from "only reload's unrelated,
      // deliberately-rejected albums refetch called handleError".
      await vi.waitFor(() => expect(handleErrorMock).toHaveBeenCalledWith(expect.anything(), 'Unable to move'));
      await expect.element(page.getByText('Rome')).toBeInTheDocument();
      // The stale folder disappears from the grid once the reload lands.
      await expect.element(page.getByTestId('space-album-folder-card')).not.toBeInTheDocument();
    });

    // Page-level proof that `folders`/`albums`/`canManage`/`onDropItem` are actually threaded
    // through to SpaceAlbumFolderBreadcrumb (not just to the folder-card grid) — before this
    // suite had no page-level drop assertion against the breadcrumb at all.
    it('W-12: dropping an album on the root breadcrumb crumb calls the move endpoint', async () => {
      await renderPage([makeAlbum({ id: 'a1', albumName: 'Rome', folderId: 'trips' })], SharedSpaceRole.Editor, {
        folders: [makeFolder('trips', 'Trips')],
        folderParam: 'trips',
      });
      await expect.element(page.getByTestId('space-album-folder-breadcrumb')).toBeInTheDocument();

      const accepted = await dropOnCrumb({ kind: 'album', id: 'a1' }, null);

      expect(accepted).toBe(true);
      await vi.waitFor(() =>
        expect(sdkMock.setSharedSpaceAlbumFolder).toHaveBeenCalledWith(
          expect.objectContaining({ albumId: 'a1', sharedSpaceAlbumFolderMoveAlbumDto: { folderId: null } }),
        ),
      );
    });

    // The kebab "Move to folder..." is the accessible route — HTML5 drag-and-drop works on
    // neither touch nor keyboard, so this is the PRIMARY way to move an album, not a fallback.
    // Was previously uncovered at the page level: handleMoveAlbum and the onMove threading at
    // all three SpaceAlbumCard render sites could be deleted with the suite green.
    // No `folders` fixture here: SpaceAlbumFolderPickerModal is mocked out via modalManagerMock,
    // so no real folder list needs to render — and a real rendered folder card would ALSO offer
    // a "Move to folder..." option in its own kebab (same i18n key), making a text query ambiguous.
    it('kebab "Move to folder..." opens the picker and calls the move endpoint', async () => {
      modalManagerMock.show.mockResolvedValue({ folderId: 'trips' });
      const album = makeAlbum({ id: 'a1', albumName: 'Rome', folderId: null });
      await renderPage([album], SharedSpaceRole.Editor);

      const menuButton = page.getByTestId('space-album-card-menu').element().querySelector('button');
      expect(menuButton).not.toBeNull();
      await userEvent.click(menuButton!);
      await userEvent.click(page.getByText('Move to folder...'));

      await vi.waitFor(() =>
        expect(modalManagerMock.show).toHaveBeenCalledWith(
          expect.anything(),
          expect.objectContaining({ excludeFolderId: null, currentFolderId: null }),
        ),
      );
      await vi.waitFor(() =>
        expect(sdkMock.setSharedSpaceAlbumFolder).toHaveBeenCalledWith(
          expect.objectContaining({ albumId: 'a1', sharedSpaceAlbumFolderMoveAlbumDto: { folderId: 'trips' } }),
        ),
      );
    });

    it('kebab "Move to folder...": dismissing the picker fires no request', async () => {
      modalManagerMock.show.mockResolvedValue(undefined);
      await renderPage([makeAlbum({ id: 'a1', albumName: 'Rome' })], SharedSpaceRole.Editor);

      const menuButton = page.getByTestId('space-album-card-menu').element().querySelector('button');
      await userEvent.click(menuButton!);
      await userEvent.click(page.getByText('Move to folder...'));

      await vi.waitFor(() => expect(modalManagerMock.show).toHaveBeenCalled());
      expect(sdkMock.setSharedSpaceAlbumFolder).not.toHaveBeenCalled();
    });

    it('viewer cannot drag: the album card is not draggable', async () => {
      await renderPage([makeAlbum({ id: 'a1', albumName: 'Rome' })], SharedSpaceRole.Viewer);

      await expect.element(page.getByTestId('space-album-card')).toHaveAttribute('draggable', 'false');
    });

    it('viewer cannot drag: the folder card is not draggable', async () => {
      await renderPage([], SharedSpaceRole.Viewer, { folders: [makeFolder('trips', 'Trips')] });

      await expect.element(page.getByTestId('space-album-folder-card')).toHaveAttribute('draggable', 'false');
    });
  });

  // ── Viewer gating: card menu and empty CTA ──────────────────────────────────

  // The card menu itself is no longer editor-gated — a viewer needs it too, to hide the album
  // from their OWN timeline (#1041 §2, a personal preference, not an editor action). Only the
  // editor-only items inside it (space-photos toggle, unlink) are gated.
  it('viewer with a linked album sees the card menu, with only the my-timeline item', async () => {
    await renderPage([makeAlbum()], SharedSpaceRole.Viewer);
    await expect.element(page.getByTestId('space-album-card-menu')).toBeInTheDocument();

    const menuButton = page.getByTestId('space-album-card-menu').element().querySelector('button');
    await userEvent.click(menuButton!);

    await expect.element(page.getByText('Hide this album from my timeline')).toBeInTheDocument();
    await expect.element(page.getByText("Hide this album from the space's photos")).not.toBeInTheDocument();
    await expect.element(page.getByText('Unlink album')).not.toBeInTheDocument();
  });

  it('viewer clicking "Hide this album from my timeline" surfaces the preview count and calls the member-only endpoint', async () => {
    sdkMock.getAlbumTimelineHidePreview.mockResolvedValue({ hiddenAssetCount: 4 });
    sdkMock.updateAlbumTimelineForMember.mockResolvedValue(undefined as never);
    modalManagerMock.show.mockResolvedValue(true);
    const album = makeAlbum({ id: 'album-1', albumName: 'Vacation', hiddenFromMyTimeline: false });
    await renderPage([album], SharedSpaceRole.Viewer);

    const menuButton = page.getByTestId('space-album-card-menu').element().querySelector('button');
    await userEvent.click(menuButton!);
    await userEvent.click(page.getByText('Hide this album from my timeline'));

    await vi.waitFor(() =>
      expect(sdkMock.getAlbumTimelineHidePreview).toHaveBeenCalledWith({ id: 'space-1', albumId: 'album-1' }),
    );
    expect(modalManagerMock.show).toHaveBeenCalledWith(
      expect.anything(),
      expect.objectContaining({ albumName: 'Vacation', count: 4 }),
    );
    await vi.waitFor(() =>
      expect(sdkMock.updateAlbumTimelineForMember).toHaveBeenCalledWith({
        id: 'space-1',
        albumId: 'album-1',
        sharedSpaceAlbumMemberTimelineDto: { showInTimeline: false },
      }),
    );
    // Never the editor-only endpoint — a viewer has no permission to call it.
    expect(sdkMock.updateSharedSpaceAlbum).not.toHaveBeenCalled();
    // The member-toggle handler was never audited for this before #1041 slice 12 — it must
    // invalidate the [spaceId] layout's cached linkedAlbums, same as the editor toggle does.
    await vi.waitFor(() => expect(invalidateAll).toHaveBeenCalled());
  });

  it('cancelling the "my timeline" confirm dialog changes nothing', async () => {
    sdkMock.getAlbumTimelineHidePreview.mockResolvedValue({ hiddenAssetCount: 4 });
    modalManagerMock.show.mockResolvedValue(false);
    const album = makeAlbum({ id: 'album-1', albumName: 'Vacation', hiddenFromMyTimeline: false });
    await renderPage([album], SharedSpaceRole.Viewer);

    const menuButton = page.getByTestId('space-album-card-menu').element().querySelector('button');
    await userEvent.click(menuButton!);
    await userEvent.click(page.getByText('Hide this album from my timeline'));

    await vi.waitFor(() => expect(modalManagerMock.show).toHaveBeenCalled());
    expect(sdkMock.updateAlbumTimelineForMember).not.toHaveBeenCalled();
  });

  it('viewer with empty albums list sees no empty-link-album-button', async () => {
    await renderPage([], SharedSpaceRole.Viewer);
    await expect.element(page.getByTestId('empty-link-album-button')).not.toBeInTheDocument();
  });
});
