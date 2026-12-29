import TestWrapper from '#lib/components/TestWrapper.svelte';
import { viewerSpaceKey, type ViewerSpace } from '#lib/gallery/viewer-space.ts';
import { assetViewerManager } from '#lib/managers/asset-viewer-manager.svelte.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { queryClient } from '#lib/queries/client.ts';
import { getUserConfigQuery } from '#lib/queries/config-user.query.ts';
import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import { AlbumUserRole, AssetTypeEnum, ReactionType } from '@immich/sdk';
import type { Component } from 'svelte';
import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import AssetViewer from './AssetViewer.svelte';

vi.mock('./PhotoViewer.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});

// #996. The viewer is a plain Viewer of the album, looking at their own photo in it: the server lets them comment
// (ActivityAccess.checkCreateAccess) but neither set the cover (AlbumUpdate) nor take the photo out (AlbumAssetDelete).
test.describe('AssetViewer with an album the user may only view', () => {
  const inSpace: ViewerSpace = { space: { id: 'space-1', canWrite: false } };
  const like = page.getByRole('button', { name: 'like', exact: true });

  const setup = async (viewerSpace: ViewerSpace, { isActivityEnabled = true } = {}) => {
    authManager.setUser(factory.user());
    authManager.setPreferences(factory.preferences());
    await queryClient.query(getUserConfigQuery());
    const asset = factory.asset({ ownerId: authManager.user.id, type: AssetTypeEnum.Image, originalPath: '/a/b.jpg' });
    const album = factory.album({
      isActivityEnabled,
      albumUsers: [
        { user: factory.user(), role: AlbumUserRole.Owner },
        { user: authManager.user, role: AlbumUserRole.Viewer },
      ],
    });
    const componentProps = { cursor: { current: asset }, showNavigation: false, album, isShared: true };
    await render(TestWrapper as Component<{ component: typeof AssetViewer; componentProps: typeof componentProps }>, {
      props: { component: AssetViewer, componentProps },
      context: new Map([[viewerSpaceKey, () => viewerSpace]]),
    });
    return { asset, album };
  };

  test.afterEach(() => assetViewerManager.closeActivityPanel());

  test('likes and comments on the photo in a Space album', async ({ api }) => {
    const { asset, album } = await setup(inSpace);

    await like.click();
    await page.getByRole('button', { name: 'activity', exact: true }).click();
    await page.getByPlaceholder('say_something').fill('Hello');
    await userEvent.keyboard('{Enter}');

    const target = { albumId: album.id, assetId: asset.id };
    await vi.waitFor(() => {
      expect(api.createActivity).toHaveBeenCalledWith({ body: { ...target, type: ReactionType.Like } });
      expect(api.createActivity).toHaveBeenCalledWith({
        body: { ...target, type: ReactionType.Comment, comment: 'Hello' },
      });
    });
  });

  test('shows nothing in a Space album when comments are switched off', async ({ settle }) => {
    await setup(inSpace, { isActivityEnabled: false });

    await expect.element(page.getByLabelText('more')).toBeInTheDocument();
    await settle();
    await expect.element(like).not.toBeInTheDocument();
  });

  test('offers no album action the server refuses in a Space album', async () => {
    await setup(inSpace);

    await page.getByLabelText('more').click();

    await expect.element(page.getByText('add_to_album_or_space')).toBeInTheDocument();
    await expect.element(page.getByText('set_as_album_cover')).not.toBeInTheDocument();
    await expect.element(page.getByText('remove_from_album')).not.toBeInTheDocument();
  });

  test("keeps Immich's menu on the album's own page", async () => {
    await setup({});

    await page.getByLabelText('more').click();

    await expect.element(page.getByText('set_as_album_cover')).toBeInTheDocument();
  });
});
