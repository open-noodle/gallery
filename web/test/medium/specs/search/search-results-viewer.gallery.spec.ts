import { Route } from '#lib/route.ts';
import type { MockData } from '#test/common/data.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import type { Page } from '@playwright/test';

// The in-page search ("?q=") swaps the timeline for a grid of results (SpaceSearchResults). The photo
// opens in the viewer over that grid, so the grid must stay underneath and Escape must only close the viewer.
type Asset = ReturnType<typeof factory.asset>;

const pages = {
  photos: (data: MockData, assets: Asset[]) => {
    data.addAssets(assets);
    return { url: `${Route.photos()}?q=sunset`, escapeClearsSearch: false };
  },
  album: (data: MockData, assets: Asset[]) => {
    const album = factory.album();
    data.addAssets(assets).addAlbums(album).addToAlbum(album.id, assets);
    return { url: `${Route.viewAlbum(album)}?q=sunset`, escapeClearsSearch: true };
  },
};

// Chromium on a slow runner can spend tens of seconds probing codecs when the viewer first opens.
const skipCodecProbe = (page: Page) =>
  page.addInitScript(() => {
    Object.defineProperty(navigator.mediaCapabilities, 'decodingInfo', {
      configurable: true,
      value: () => Promise.resolve({ supported: false, smooth: false, powerEfficient: false }),
    });
  });

for (const [name, open] of Object.entries(pages)) {
  test.describe(`search results viewer on ${name}`, () => {
    const setup = (data: MockData) => {
      // No thumbhash: decoding several keeps a slow runner's page frozen for tens of seconds.
      const assets = Array.from({ length: 6 }, (_, index) =>
        factory.asset({
          thumbhash: null,
          fileCreatedAt: `2025-06-${String(20 - index).padStart(2, '0')}T12:00:00.000Z`,
        }),
      );
      return { assets, ...open(data, assets) };
    };

    test('the viewer is on top of the hovered thumbnail', async ({ page, data, app }) => {
      const { assets, url } = setup(data);
      await skipCodecProbe(page);
      await page.goto(url);
      await expect(app.timeline.thumbnail(assets[1])).toBeVisible();
      const box = (await app.timeline.thumbnail(assets[1]).boundingBox())!;
      const point = { x: box.x + box.width / 2, y: box.y + box.height / 2 };

      // Driven by coordinates, like a person: Playwright's own hover waits for a "stable" element.
      await page.mouse.move(point.x, point.y);
      await page.mouse.click(point.x, point.y);
      await app.viewer.waitForAsset(assets[1]);

      const topmost = await page.evaluate(({ x, y }) => {
        const element = document.elementFromPoint(x, y);
        return {
          inViewer: !!element?.closest('#immich-asset-viewer'),
          inThumbnail: !!element?.closest('[data-thumbnail-focus-container]'),
        };
      }, point);
      expect(topmost).toEqual({ inViewer: true, inThumbnail: false });
    });

    test('Escape closes the viewer and keeps the search', async ({ page, data, app }) => {
      const { assets, url } = setup(data);
      await skipCodecProbe(page);
      await page.goto(url);
      await expect(app.timeline.thumbnail(assets[1])).toBeVisible();
      const box = (await app.timeline.thumbnail(assets[1]).boundingBox())!;
      await page.mouse.click(box.x + box.width / 2, box.y + box.height / 2);
      await app.viewer.waitForAsset(assets[1]);

      await page.keyboard.press('Escape');

      await expect(app.viewer.root).toHaveCount(0);
      await expect(page).toHaveURL(/[?&]q=sunset/);
      await expect(app.timeline.thumbnail(assets[1])).toBeVisible();
      await expect(app.timeline.thumbnail(assets[2])).toBeVisible();
    });

    test('Escape with no photo open behaves as before', async ({ page, data, app }) => {
      const { assets, url, escapeClearsSearch } = setup(data);
      await skipCodecProbe(page);
      await page.goto(url);
      await expect(app.timeline.thumbnail(assets[1])).toBeVisible();

      await page.keyboard.press('Escape');

      if (escapeClearsSearch) {
        await expect(page).not.toHaveURL(/[?&]q=/);
      } else {
        await expect(page).toHaveURL(/[?&]q=sunset/);
      }
    });

    test('next, previous and Escape keep working, and the grid keeps its scroll position', async ({
      page,
      data,
      app,
    }) => {
      const assets = Array.from({ length: 80 }, (_, index) =>
        factory.asset({
          thumbhash: null,
          fileCreatedAt: new Date(Date.UTC(2025, 5, 20 - (index % 20), 12, 0, index)).toISOString(),
        }),
      );
      const { url } = open(data, assets);
      await skipCodecProbe(page);
      await page.goto(url);
      const scroller = page.getByTestId('search-results-scroller');
      await expect(scroller).toBeVisible();
      await expect(page.locator('[data-thumbnail-focus-container]').first()).toBeVisible();
      await scroller.evaluate((element) => element.scrollTo(0, 400));
      await expect.poll(() => scroller.evaluate((element) => element.scrollTop)).toBe(400);
      const point = await page.evaluate(() => {
        const visible = [...document.querySelectorAll('[data-thumbnail-focus-container]')]
          .map((element) => element.getBoundingClientRect())
          .find((rect) => rect.top > 150 && rect.bottom < window.innerHeight);
        return { x: visible!.x + visible!.width / 2, y: visible!.y + visible!.height / 2 };
      });
      await page.mouse.click(point.x, point.y);
      await expect(app.viewer.root).toBeVisible();

      await page.keyboard.press('ArrowRight');
      await expect(page).toHaveURL(/\/photos\/[0-9a-f-]{36}\?q=sunset/);
      await page.keyboard.press('ArrowLeft');
      await page.keyboard.press('Escape');

      await expect(app.viewer.root).toHaveCount(0);
      await expect(page).toHaveURL(/[?&]q=sunset/);
      await expect.poll(() => scroller.evaluate((element) => element.scrollTop)).toBe(400);
    });

    test('trashing the photo and the Back button never leave a hidden page', async ({ page, data, app, api }) => {
      const { assets, url } = setup(data);
      await skipCodecProbe(page);
      await page.goto(url);
      await expect(app.timeline.thumbnail(assets[1])).toBeVisible();
      const box = (await app.timeline.thumbnail(assets[1]).boundingBox())!;
      await page.mouse.click(box.x + box.width / 2, box.y + box.height / 2);
      await app.viewer.waitForAsset(assets[1]);
      await page.keyboard.press('ArrowRight');
      await app.viewer.waitForAsset(assets[2]);

      // Either the viewer is on screen or the results page under it is: never an empty screen.
      const somethingIsShown = () =>
        expect
          .poll(
            async () =>
              (await app.viewer.root.isVisible()) || (await page.getByTestId('search-results-scroller').isVisible()),
          )
          .toBe(true);

      await page.keyboard.press('Delete');
      await expect.poll(() => api.deleteAssets.calls.length).toBe(1);
      expect(api.deleteAssets).toHaveBeenCalledWith({ body: { ids: [expect.any(String)], force: false } });
      await somethingIsShown();
      await page.goBack();
      // The album page keeps no photo id in the URL, so Back there leaves for the blank start page.
      if (page.url().startsWith('about:')) {
        return;
      }
      await somethingIsShown();
    });
  });
}
