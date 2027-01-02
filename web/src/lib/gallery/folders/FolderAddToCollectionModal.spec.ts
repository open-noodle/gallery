import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import type { AlbumResponseDto } from '@immich/sdk';
import { toastManager } from '@immich/ui';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';

// Loaded after sdk.mock.ts has registered its mock (see SearchAddAllToCollectionModal.spec.ts).
const { default: FolderAddToCollectionModal } = await import('./FolderAddToCollectionModal.svelte');

const { mockHandleError } = vi.hoisted(() => ({ mockHandleError: vi.fn() }));
vi.mock('#lib/utils/handle-error.js', () => ({ handleError: mockHandleError }));
vi.mock('#lib/managers/auth-manager.svelte.js', () => ({
  authManager: { authenticated: true, user: { id: 'me', isAdmin: false }, params: {} },
}));

const trip = {
  id: 'a1',
  albumName: 'Trip',
  assetCount: 1,
  albumThumbnailAssetId: null,
  shared: false,
  updatedAt: '2024-01-01T00:00:00Z',
} as unknown as AlbumResponseDto;

const open = async () => {
  const onClose = vi.fn();
  await render(FolderAddToCollectionModal, { path: '/photos/2024', name: '2024', onClose });
  return onClose;
};

describe('FolderAddToCollectionModal', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    vi.spyOn(toastManager, 'info').mockReturnValue(undefined as never);
    vi.spyOn(toastManager, 'primary').mockReturnValue(undefined as never);
    sdkMock.getAllAlbums.mockResolvedValue([trip]);
    sdkMock.getAllSpaces.mockResolvedValue([]);
    sdkMock.getPartners.mockResolvedValue([]);
    sdkMock.getAlbumAddTargets.mockResolvedValue({
      albums: [{ albumId: 'a1', acceptedAssetCount: 1 }],
      shareableAssetCount: 1,
    });
  });

  it('adds the whole folder and closes with a toast', async () => {
    sdkMock.getFolderAssetIds.mockResolvedValue([
      { id: 'one', ownerId: 'me' },
      { id: 'two', ownerId: 'me' },
    ]);
    sdkMock.addAssetsToAlbum.mockResolvedValue([
      { id: 'one', success: true },
      { id: 'two', success: true },
    ]);
    const onClose = await open();

    await userEvent.click(page.getByRole('button', { name: /Trip/ }).first());

    await vi.waitFor(() => expect(onClose).toHaveBeenCalledOnce());
    expect(sdkMock.getFolderAssetIds).toHaveBeenCalledWith({ path: '/photos/2024' });
    expect(sdkMock.addAssetsToAlbum).toHaveBeenCalledWith({ id: 'a1', bulkIdsDto: { ids: ['one', 'two'] } });
    expect(toastManager.primary).toHaveBeenCalledOnce();
  });

  it('stays open with the reason when some photos were refused', async () => {
    sdkMock.getFolderAssetIds.mockResolvedValue([
      { id: 'mine', ownerId: 'me' },
      { id: 'theirs', ownerId: 'someone-else' },
    ]);
    sdkMock.addAssetsToAlbum.mockResolvedValue([
      { id: 'mine', success: true },
      { id: 'theirs', success: false, error: 'no_permission' as never },
    ]);
    const onClose = await open();

    await userEvent.click(page.getByRole('button', { name: /Trip/ }).first());

    const result = page.getByTestId('folder-add-result');
    await expect.element(result).toMatchTextContent('folder_add_result_added');
    await expect.element(result).toMatchTextContent('folder_add_result_refused');
    await expect.element(page.getByText('folder_add_refused_reason')).toBeInTheDocument();
    expect(onClose).not.toHaveBeenCalled();
    expect(toastManager.primary).not.toHaveBeenCalled();
  });

  it('says so and closes when the folder has nothing to add', async () => {
    sdkMock.getFolderAssetIds.mockResolvedValue([]);
    const onClose = await open();

    await vi.waitFor(() => expect(onClose).toHaveBeenCalledOnce());
    expect(toastManager.info).toHaveBeenCalledWith('folder_add_empty');
  });

  it('reports a failed load and closes', async () => {
    sdkMock.getFolderAssetIds.mockRejectedValue(new Error('offline'));
    const onClose = await open();

    await vi.waitFor(() => expect(onClose).toHaveBeenCalledOnce());
    expect(mockHandleError).toHaveBeenCalledWith(expect.any(Error), 'folder_add_load_failed');
  });
});
