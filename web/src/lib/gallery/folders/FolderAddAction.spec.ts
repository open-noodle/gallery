import TreeItemThumbnails from '#lib/components/shared-components/tree/TreeItemThumbnails.svelte';
import { TreeNode } from '#lib/utils/tree-utils.ts';
import { renderWithTooltips } from '#test/unit/helpers.ts';
import { modalManager } from '@immich/ui';
import { page, userEvent } from 'vitest/browser';
import FolderAddAction from './FolderAddAction.svelte';
import FolderAddToCollectionModal from './FolderAddToCollectionModal.svelte';

describe('FolderAddAction', () => {
  beforeEach(() => {
    vi.spyOn(modalManager, 'show').mockResolvedValue(undefined as never);
  });

  it('opens the dialog for the open folder', async () => {
    const folder = TreeNode.fromPaths(['/photos/2024', '/photos/2023']).traverse('/photos/2024');
    await renderWithTooltips(FolderAddAction, { folder });

    await userEvent.click(page.getByRole('button', { name: 'folder_add_to_album_or_space' }));

    expect(modalManager.show).toHaveBeenCalledWith(FolderAddToCollectionModal, { path: folder.path, name: '2024' });
  });

  it('opens the dialog from the menu of a card, with the full path of a collapsed folder', async () => {
    const tree = TreeNode.fromPaths(['/photos/2024/summer', '/photos/2024/winter']);
    tree.collapse();
    const [folder] = tree.children;
    expect(folder.value).toContain('/');
    await renderWithTooltips(FolderAddAction, { folder, menu: true });

    await userEvent.click(page.getByRole('button', { name: 'folder_add_menu' }));
    await userEvent.click(page.getByRole('menuitem', { name: 'folder_add_to_album_or_space' }));

    expect(modalManager.show).toHaveBeenCalledWith(FolderAddToCollectionModal, { path: folder.path, name: '2024' });
  });
});

// The Tags page uses the same cards and passes no action.
it('TreeItemThumbnails renders plain links without an action', async () => {
  const items = TreeNode.fromPaths(['a', 'b']).children;
  await renderWithTooltips(TreeItemThumbnails, { items, icon: '', href: (path: string) => `/${path}` });

  await expect.element(page.getByRole('link', { name: 'a' })).toBeInTheDocument();
  expect(page.getByRole('button').query()).toBeNull();
  expect(page.getByRole('link', { name: 'a' }).element().parentElement?.className).toContain('grid');
});
