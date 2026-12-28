import { Route } from '#lib/route.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';

test.describe('folders', () => {
  test('trashing the only asset in a folder closes the viewer on the folder', async ({ page, data, api, app }) => {
    const asset = factory.asset({ originalPath: '/library/trip/beach.jpg', originalFileName: 'beach.jpg' });
    data.addAssets(asset);
    const folderUrl = Route.folders({ path: '/library/trip' });
    await page.goto(folderUrl);
    await app.timeline.thumbnail(asset).click();
    await app.viewer.waitForAsset(asset);

    await app.viewer.deleteButton.click();

    await expect(page).toHaveURL(folderUrl);
    await expect(app.viewer.root).toHaveCount(0);
    expect(api.deleteAssets).toHaveBeenCalledWith({ body: { ids: [asset.id], force: false } });
  });

  test('trashing an asset from the viewer removes it from the folder', async ({ page, data, api, app }) => {
    const asset = factory.asset({ originalPath: '/library/trip/a.jpg', originalFileName: 'a.jpg' });
    const next = factory.asset({ originalPath: '/library/trip/b.jpg', originalFileName: 'b.jpg' });
    data.addAssets([asset, next]);
    await page.goto(Route.folders({ path: '/library/trip' }));
    await app.timeline.thumbnail(asset).click();
    await app.viewer.waitForAsset(asset);

    await app.viewer.deleteButton.click();
    await app.viewer.waitForAsset(next);
    await app.viewer.backButton.click();

    await expect(app.timeline.thumbnail(next)).toBeVisible();
    await expect(app.timeline.thumbnail(asset)).toHaveCount(0);
    expect(api.deleteAssets).toHaveBeenCalledWith({ body: { ids: [asset.id], force: false } });
  });

  test('back from the viewer restores the folder scroll position', async ({ page, data, app }) => {
    const assets = data.addTimeline({ years: 1 });
    const asset = assets[200];
    await page.goto(Route.folders({ path: '/photos' }));
    await app.timeline.thumbnail(asset).scrollIntoViewIfNeeded();
    const scrollTopBefore = await app.folders.scrollTop();
    await app.timeline.thumbnail(asset).click();
    await app.viewer.waitForAsset(asset);

    await app.viewer.backButton.click();

    await expect(app.viewer.root).toBeHidden();
    await expect.poll(app.folders.currentScrollTop).toBe(scrollTopBefore);
  });

  test('a card menu adds the folder and its subfolders to an album', async ({ page, data, api }) => {
    const album = factory.album({ albumName: 'Holidays' });
    data.addAlbums(album);
    const inside = [
      factory.asset({ originalPath: '/library/trip/a.jpg' }),
      factory.asset({ originalPath: '/library/trip/day 1/b.jpg' }),
    ];
    data.addAssets([...inside, factory.asset({ originalPath: '/library/trips/c.jpg' })]);
    api.on({
      getAlbumAddTargets: ({ body }) => ({
        json: {
          albums: body.albumIds.map((albumId) => ({ albumId, acceptedAssetCount: inside.length })),
          shareableAssetCount: inside.length,
        },
      }),
    });
    await page.goto(Route.folders({ path: '/library' }));

    await page.getByRole('button', { name: 'folder_add_menu' }).first().click();
    await page.getByRole('menuitem', { name: 'folder_add_to_album_or_space' }).click();
    await page
      .getByRole('button', { name: /Holidays/ })
      .first()
      .click();

    await expect.poll(() => api.addAssetsToAlbum.calls).toHaveLength(1);
    const [{ body }] = api.addAssetsToAlbum.calls;
    expect(body.ids.toSorted()).toEqual(inside.map(({ id }) => id).toSorted());
    expect(api.addAssetsToAlbum).toHaveBeenCalledWith({ params: { id: album.id }, body });
  });

  test('New Album creates an album right away and adds the folder to it', async ({ page, data, api }) => {
    const inside = [factory.asset({ originalPath: '/library/trip/a.jpg' })];
    const created = factory.album({ albumName: 'Summer trip' });
    data.addAssets(inside);
    // The album the server will return exists in the mock data once created.
    data.addAlbums(created);
    api.on({
      getAlbumAddTargets: () => ({ json: { albums: [], shareableAssetCount: inside.length } }),
      createAlbum: () => ({ json: created }),
    });
    await page.goto(Route.folders({ path: '/library' }));

    await page.getByRole('button', { name: 'folder_add_menu' }).first().click();
    await page.getByRole('menuitem', { name: 'folder_add_to_album_or_space' }).click();
    await page.getByPlaceholder('search').last().fill('Summer trip');
    await page.getByTestId('new-album-row').click();

    await expect.poll(() => api.createAlbum.calls).toHaveLength(1);
    expect(api.createAlbum).toHaveBeenCalledWith({ body: expect.objectContaining({ albumName: 'Summer trip' }) });
    await expect.poll(() => api.addAssetsToAlbum.calls).toHaveLength(1);
    expect(api.addAssetsToAlbum).toHaveBeenCalledWith({
      params: { id: created.id },
      body: { ids: inside.map(({ id }) => id) },
    });
  });
});
