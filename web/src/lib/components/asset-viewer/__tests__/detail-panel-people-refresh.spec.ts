import { assetFacesOf } from '#lib/gallery/__mocks__/asset-faces.ts';
import { renderInViewerSpace } from '#lib/gallery/viewer-space.test-helpers.ts';
import { factory } from '#test/unit/factories.ts';
import { AssetTypeEnum } from '@immich/sdk';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { page } from 'vitest/browser';
import DetailPanel from '../DetailPanel.svelte';

// Closes the Slice 8 wiring gap: `canEditSpacePeople` made the People-row edit affordances
// VISIBLE to a space editor, but DetailPanel.svelte:563 unconditionally rendered the OWNER'S
// `PersonSidePanel` when the edit-faces panel opened — which calls owner-only endpoints
// (reassignFacesById, createPerson, deleteFace, createFace) that 403/404 for a non-owner. This
// pins that the side panel now SPLITS on `canEditSpacePeople` vs `isOwner`, and the two paths are
// mutually exclusive.

const { authManagerMock, faceManagerMock, getAllAlbumsMock, getAssetInfoMock, zoomImageToBase64Mock } = vi.hoisted(
  () => ({
    authManagerMock: {
      authenticated: true,
      user: { id: 'owner-1' },
      isSharedLink: false,
      params: {},
      preferences: { tags: { enabled: false }, ratings: { enabled: false } },
    },
    faceManagerMock: {
      data: [] as unknown[],
      facesByPersonId: new Map<string, unknown[]>(),
      people: [] as unknown[],
      clear: vi.fn(),
      getAssetFaces: vi.fn().mockResolvedValue(undefined),
    },
    getAllAlbumsMock: vi.fn(),
    getAssetInfoMock: vi.fn(),
    zoomImageToBase64Mock: vi.fn(),
  }),
);

const eventManagerMock = vi.hoisted(() => ({ emit: vi.fn(), on: vi.fn(), off: vi.fn() }));

const assetViewerManagerMock = vi.hoisted(() => ({
  closeDetailPanel: vi.fn(),
  closeEditFacesPanel: vi.fn(),
  clearHighlightedFaces: vi.fn(),
  highlightedFaces: [] as unknown[],
  isEditFacesPanelOpen: true,
  isShowAssetPath: false,
  openEditFacesPanel: vi.fn(),
  setHighlightedFaces: vi.fn(),
  toggleAssetPath: vi.fn(),
  toggleFaceEditMode: vi.fn(),
}));

vi.mock('@immich/sdk', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@immich/sdk')>();
  return {
    ...actual,
    getAllAlbums: getAllAlbumsMock,
    getAssetInfo: getAssetInfoMock,
  };
});

vi.mock('$app/navigation', async () => ({
  ...(await import('#test/unit/mocks/app-navigation.ts')),
  goto: vi.fn().mockResolvedValue(undefined),
}));

vi.mock('#lib/utils/people-utils.js', () => ({ zoomImageToBase64: zoomImageToBase64Mock }));

vi.mock('#lib/managers/auth-manager.svelte.js', () => ({ authManager: authManagerMock }));

vi.mock('#lib/managers/asset-viewer-manager.svelte.js', () => ({ assetViewerManager: assetViewerManagerMock }));

vi.mock('#lib/managers/feature-flags-manager.svelte.js', () => ({
  featureFlagsManager: { value: { map: false, smartSearch: false } },
}));

vi.mock('#lib/components/asset-viewer/DetailPanelDate.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});
vi.mock('#lib/components/asset-viewer/DetailPanelDescription.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});
vi.mock('#lib/components/asset-viewer/DetailPanelLocation.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});
vi.mock('#lib/components/asset-viewer/DetailPanelStarRating.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});
vi.mock('#lib/components/asset-viewer/DetailPanelTags.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});
vi.mock('#lib/components/OnEvents.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});
vi.mock('#lib/components/shared-components/UserAvatar.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});
vi.mock('#lib/components/asset-viewer/AlbumListItemDetails.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});
vi.mock('#lib/components/shared-components/LoadingSpinner.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/faces-page/PersonSidePanel.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/person-side-panel.stub.svelte');
  return { default: MockComponent };
});
vi.mock('#lib/gallery/asset-viewer/SpacePersonSidePanel.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/space-person-side-panel-refresh.stub.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/managers/event-manager.svelte.js', () => ({ eventManager: eventManagerMock }));

describe('DetailPanel people refresh propagates to the asset viewer', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    authManagerMock.user = { id: 'anna' };
    authManagerMock.preferences.tags.enabled = false;
    authManagerMock.preferences.ratings.enabled = false;
    faceManagerMock.data = [];
    faceManagerMock.facesByPersonId = new Map();
    faceManagerMock.people = [];
    assetViewerManagerMock.isEditFacesPanelOpen = true;
    getAllAlbumsMock.mockResolvedValue([]);
    zoomImageToBase64Mock.mockResolvedValue(null);
  });

  /**
  The stale-panel bug: `asset` is a plain prop and AssetViewer derives it from `cursor.current`,
  so DetailPanel assigning `asset = await getAssetInfo(...)` only updated its OWN copy. Closing
  and reopening the info panel re-read the parent's untouched asset and showed the pre-edit
  people again, until a full page reload.
  
  Emitting `AssetUpdate` is the existing route back to the parent (AssetViewer's `onAssetUpdate`
  replaces `cursor.current`). Asserting the emit -- rather than anything rendered inside
  DetailPanel -- is the point: a local-only assignment renders identically here and would pass a
  DOM assertion while leaving the parent stale.
  */
  it('emits AssetUpdate with the refetched asset after a space face edit', async () => {
    const asset = factory.asset({
      id: 'asset-1',
      ownerId: 'someone-else',
      canEdit: true,
      type: AssetTypeEnum.Image,
    });
    const refreshed = { ...asset, people: [] };
    getAssetInfoMock.mockResolvedValue(refreshed);

    await renderInViewerSpace(
      DetailPanel,
      { assetFaces: assetFacesOf(faceManagerMock), asset, currentAlbum: null },
      { spaceId: 'space-1' },
    );

    await page.getByTestId('trigger-refresh').click();

    expect(getAssetInfoMock).toHaveBeenCalledWith({ id: 'asset-1', spaceId: 'space-1' });
    expect(eventManagerMock.emit).toHaveBeenCalledWith('AssetUpdate', refreshed);
  });

  // The space panel applies each action as it happens, so the refresh after one action must leave
  // it open for the next. Closing it here meant reopening the panel once per face named.
  it('keeps the space panel open after a face edit refreshes the people row', async () => {
    const asset = factory.asset({
      id: 'asset-1',
      ownerId: 'someone-else',
      canEdit: true,
      type: AssetTypeEnum.Image,
    });
    getAssetInfoMock.mockResolvedValue({ ...asset, people: [] });

    await renderInViewerSpace(
      DetailPanel,
      { assetFaces: assetFacesOf(faceManagerMock), asset, currentAlbum: null },
      { spaceId: 'space-1' },
    );

    await page.getByTestId('trigger-refresh').click();

    await vi.waitFor(() => expect(eventManagerMock.emit).toHaveBeenCalledWith('AssetUpdate', expect.anything()));
    expect(assetViewerManagerMock.closeEditFacesPanel).not.toHaveBeenCalled();
  });
});
