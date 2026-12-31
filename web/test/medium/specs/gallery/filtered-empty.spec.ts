import { Route } from '#lib/route.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';

// Filters that match nothing show the same screen on every page with the filter panel: an icon, a message, a hint
// and a "Clear filters" button that removes every filter and brings the photos back. The album page used to loop
// instead: the message replaced the timeline, which reset its manager, so the page read as not loaded and mounted
// the timeline again, forever, on a blank screen.
// Same month, so both thumbnails sit in the first screen.
const twoPhotos = () =>
  ['2026-06-20', '2026-06-10'].map((day) => factory.asset({ fileCreatedAt: `${day}T12:00:00.000Z` }));

test.describe('no photo matches the filters', () => {
  const pages = {
    photos: () => Route.photos(),
    'recently added': () => Route.recentlyAdded(),
    album: (id: string) => Route.viewAlbum({ id }),
  };

  for (const [name, route] of Object.entries(pages)) {
    test(`${name}: shows the message, and clearing the filters brings the photos back`, async ({ page, data }) => {
      const assets = twoPhotos();
      const album = factory.album();
      data.addAssets(assets).addAlbums(album).addToAlbum(album.id, assets);
      const path = route(album.id);
      const empty = page.getByTestId('empty-state-message');

      await page.goto(`${path}?favorite=true`);
      await expect(empty).toContainText('space_album_no_photos_match_filters');
      await expect(empty).toContainText('filtered_empty_clear_hint');
      // Settled: no timeline remounting behind the message.
      await page.waitForTimeout(1500);
      await expect(empty).toBeVisible();
      if (name === 'album') {
        // The album's title and date range stay above the message.
        await expect(page.getByPlaceholder('add_a_title')).toHaveValue(album.albumName);
        await expect(page.getByTestId('album-details')).toBeVisible();
      }

      await page.getByTestId('empty-state-clear').click();
      await expect(empty).toBeHidden();
      await expect(page).toHaveURL(new RegExp(`${path}$`));
      await expect(page.locator(`[data-thumbnail-focus-container][data-asset="${assets[0].id}"]`)).toBeVisible();
    });
  }

  test('album: a filter chosen in the panel', async ({ page, data, api }) => {
    api.on({
      getFilterSuggestions: () => ({
        json: {
          cameraMakes: [],
          countries: [],
          hasAssetsInAlbum: false,
          hasAssetsNotInAlbum: false,
          hasFavorites: true,
          hasUnnamedPeople: false,
          mediaTypes: [],
          people: [],
          ratings: [],
          tags: [],
        },
      }),
    });
    const assets = twoPhotos();
    const album = factory.album();
    data.addAssets(assets).addAlbums(album).addToAlbum(album.id, assets);
    const empty = page.getByTestId('empty-state-message');

    await page.goto(Route.viewAlbum(album));
    // The first opening of a page can take over a minute on a busy machine.
    await expect(page.locator(`[data-thumbnail-focus-container][data-asset="${assets[0].id}"]`)).toBeVisible({
      timeout: 120_000,
    });
    await page.getByTestId('filter-toggle-btn').click();
    await page.getByTestId('favorites-only').click();
    await expect(empty).toContainText('space_album_no_photos_match_filters');

    await page.getByTestId('empty-state-clear').click();
    await expect(empty).toBeHidden();
    await expect(page.locator(`[data-thumbnail-focus-container][data-asset="${assets[0].id}"]`)).toBeVisible();
  });

  test('recently added: an empty library still invites the first upload', async ({ page }) => {
    await page.goto(Route.recentlyAdded());
    await expect(page.getByTestId('empty-state-message')).toBeHidden();
    await expect(page.getByText('no_assets_message')).toBeVisible();
  });
});
