import TestWrapper from '#lib/components/TestWrapper.svelte';
import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { factory } from '#test/unit/factories.ts';
import { type PersonResponseDto } from '@immich/sdk';
import { toastManager } from '@immich/ui';
import type { Component } from 'svelte';
import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import PersonDetailPage from './+page.svelte';

const { afterNavigateMock, featureFlagsMock, gotoMock, invalidateAllMock, mockAssetMultiSelectManager, mockPage } =
  vi.hoisted(() => {
    return {
      afterNavigateMock: vi.fn(),
      featureFlagsMock: { value: { peopleStatistics: true } },
      gotoMock: vi.fn(),
      invalidateAllMock: vi.fn(),
      mockAssetMultiSelectManager: {
        selectionActive: false,
        assets: [] as { id: string }[],
        ownedAssets: [] as { id: string }[],
        clear: vi.fn(),
        isAllUserOwned: true,
        isAllFavorite: false,
        isAllArchived: false,
      },
      mockPage: {
        url: new URL('https://gallery.test/people/person-1'),
        route: { id: '/(user)/people/[personId]/[[photos=photos]]/[[assetId=id]]' },
        params: { personId: 'person-1' },
      },
    };
  });

vi.mock('#lib/managers/feature-flags-manager.svelte.js', () => ({
  featureFlagsManager: featureFlagsMock,
}));

vi.mock('$app/navigation', async () => ({
  ...(await import('#test/unit/mocks/app-navigation.ts')),
  afterNavigate: afterNavigateMock,
  goto: gotoMock,
  invalidateAll: invalidateAllMock,
  refreshAll: invalidateAllMock,
}));

vi.mock('$app/stores', () => ({
  page: {
    subscribe: (run: (value: typeof mockPage) => void) => {
      run(mockPage);
      return () => {};
    },
  },
  navigating: {
    subscribe: (run: (value: null) => void) => {
      run(null);
      return () => {};
    },
  },
}));

vi.mock('#lib/managers/asset-multi-select-manager.svelte.js', () => ({
  assetMultiSelectManager: mockAssetMultiSelectManager,
}));

vi.mock('@immich/ui', async (importOriginal) => {
  const original = await importOriginal<typeof import('@immich/ui')>();
  const { default: MockContextMenuButton } = await import('#lib/gallery/__mocks__/action-context-menu.stub.svelte');
  return {
    ...original,
    ContextMenuButton: MockContextMenuButton,
    modalManager: { show: vi.fn(), showDialog: vi.fn() },
    toastManager: { primary: vi.fn(), success: vi.fn(), warning: vi.fn(), danger: vi.fn() },
  };
});

vi.mock('#lib/components/OnEvents.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/timeline/Timeline.svelte', async () => {
  const { default: MockComponent } =
    await import('./../../../../spaces/[spaceId]/people/[personId]/[[photos=photos]]/[[assetId=id]]/mock-space-person-timeline.test-wrapper.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/assets/thumbnail/ImageThumbnail.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/image-thumbnail.stub.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/people/people-merge-selector.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/people-merge-selector.stub.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/modals/RepresentativeFacePickerModal.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/gallery/people/PersonSuggestionReviewModal.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});

const person: PersonResponseDto = {
  otherPeople: [],
  sharedBy: [],
  sharedWith: [],
  id: 'person-1',
  name: 'Alice',
  birthDate: null,
  thumbnailPath: '/thumb.jpg',
  isHidden: false,
  isFavorite: false,
  color: undefined,
  updatedAt: '2026-01-02T00:00:00.000Z',
  type: 'person',
  species: null,
};

const renderPage = async () => {
  authManager.setUser(factory.user({ id: 'current-user-id' }));
  authManager.setPreferences(factory.preferences());
  const props = { data: { person, statistics: { assets: 5, faces: 6 }, meta: { title: person.name } } };
  return await render(TestWrapper as Component<{ component: typeof PersonDetailPage; componentProps: typeof props }>, {
    component: PersonDetailPage,
    componentProps: props,
  });
};

// #1221: the person page's selection menu offered no rotate options while every other timeline
// menu (photos, albums, favorites, search, the space person page) does.
describe('Person detail page selection menu (#1221)', () => {
  beforeEach(() => {
    sdkMock.getAllSpaces.mockResolvedValue([]);
    mockAssetMultiSelectManager.selectionActive = true;
    mockAssetMultiSelectManager.assets = mockAssetMultiSelectManager.ownedAssets = [{ id: 'mine' }];
  });

  it('offers rotate alongside "Fix incorrect match"', async () => {
    await renderPage();

    await userEvent.click(page.getByRole('button', { name: 'menu' }));

    await expect.element(page.getByText('fix_incorrect_match')).toBeInTheDocument();
    await expect.element(page.getByText('rotate_right', { exact: true })).toBeInTheDocument();
    await expect.element(page.getByText('rotate_left', { exact: true })).toBeInTheDocument();
  });
});

// The page also shows photos of other members of a space. Only their owner can move the faces on them, and the server
// leaves them out without saying so.
describe('Fix incorrect match with photos of other people selected', () => {
  beforeEach(() => {
    sdkMock.getAllSpaces.mockResolvedValue([]);
    sdkMock.getAllPeople.mockResolvedValue({ people: [], total: 0, hidden: 0, hasNextPage: false });
    sdkMock.createPerson.mockResolvedValue({ ...person, id: 'person-2', name: '' });
    sdkMock.reassignFaces.mockResolvedValue([]);
    mockAssetMultiSelectManager.selectionActive = true;
    mockAssetMultiSelectManager.assets = [{ id: 'mine' }, { id: 'theirs' }];
  });

  it('moves and takes off the page only the photos of the user', async () => {
    mockAssetMultiSelectManager.ownedAssets = [{ id: 'mine' }];
    await renderPage();

    await userEvent.click(page.getByRole('button', { name: 'menu' }));
    await userEvent.click(page.getByText('fix_incorrect_match'));
    await userEvent.click(page.getByRole('button', { name: 'create_new_person' }).first());

    await expect.element(page.getByTestId('space-person-timeline')).toHaveAttribute('data-removed', 'mine');
    expect(sdkMock.reassignFaces).toHaveBeenCalledWith({
      id: 'person-2',
      assetFaceUpdateDto: { data: [{ assetId: 'mine', personId: 'person-1' }] },
    });
    expect(toastManager.primary).toHaveBeenCalledWith('reassigned_assets_to_new_person');
  });

  it("is not offered when none of the photos is the user's", async () => {
    mockAssetMultiSelectManager.ownedAssets = [];
    await renderPage();

    await userEvent.click(page.getByRole('button', { name: 'menu' }));

    await expect.element(page.getByText('rotate_right', { exact: true })).toBeInTheDocument();
    await expect.element(page.getByText('fix_incorrect_match')).not.toBeInTheDocument();
  });
});

describe('Fix incorrect match that fails', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    sdkMock.reassignFaces.mockReset();
    sdkMock.getAllSpaces.mockResolvedValue([]);
    sdkMock.getAllPeople.mockResolvedValue({
      people: [{ ...person, id: 'person-3', name: 'Bob' }],
      total: 1,
      hidden: 0,
      hasNextPage: false,
    });
    sdkMock.createPerson.mockResolvedValue({ ...person, id: 'person-2', name: '' });
    mockAssetMultiSelectManager.selectionActive = true;
    mockAssetMultiSelectManager.assets = mockAssetMultiSelectManager.ownedAssets = [{ id: 'mine' }];
  });

  const openPanel = async () => {
    await renderPage();
    await userEvent.click(page.getByRole('button', { name: 'menu' }));
    await userEvent.click(page.getByText('fix_incorrect_match'));
  };

  it('keeps the photos, the selection and the panel, and a second try uses the same new person', async () => {
    sdkMock.reassignFaces.mockRejectedValueOnce(new Error('offline')).mockResolvedValueOnce([]);
    await openPanel();
    const create = page.getByRole('button', { name: 'create_new_person' }).first();

    await userEvent.click(create);

    await vi.waitFor(() => expect(toastManager.danger).toHaveBeenCalled());
    await expect.element(create).toBeEnabled();
    await expect.element(page.getByTestId('space-person-timeline')).not.toHaveAttribute('data-removed', 'mine');
    expect(mockAssetMultiSelectManager.clear).not.toHaveBeenCalled();
    expect(toastManager.primary).not.toHaveBeenCalled();

    await userEvent.click(create);

    await expect.element(page.getByTestId('space-person-timeline')).toHaveAttribute('data-removed', 'mine');
    expect(sdkMock.createPerson).toHaveBeenCalledOnce();
    expect(sdkMock.reassignFaces).toHaveBeenLastCalledWith(expect.objectContaining({ id: 'person-2' }));
  });

  it('keeps them when somebody who exists was picked, too', async () => {
    sdkMock.reassignFaces.mockRejectedValueOnce(new Error('offline'));
    await openPanel();
    await userEvent.click(page.getByTestId('reassign-people-grid').getByText('Bob'));
    const reassign = page.getByRole('button', { name: 'reassign', exact: true }).first();

    await userEvent.click(reassign);

    await vi.waitFor(() => expect(toastManager.danger).toHaveBeenCalled());
    await expect.element(reassign).toBeEnabled();
    await expect.element(page.getByTestId('space-person-timeline')).not.toHaveAttribute('data-removed', 'mine');
    expect(mockAssetMultiSelectManager.clear).not.toHaveBeenCalled();
  });

  // Escape clears the selection behind the open panel.
  it('takes off the page the photos it moved, not the selection of that moment', async () => {
    sdkMock.reassignFaces.mockResolvedValue([]);
    await openPanel();
    mockAssetMultiSelectManager.ownedAssets = [];

    await userEvent.click(page.getByRole('button', { name: 'create_new_person' }).first());

    await expect.element(page.getByTestId('space-person-timeline')).toHaveAttribute('data-removed', 'mine');
  });
});
