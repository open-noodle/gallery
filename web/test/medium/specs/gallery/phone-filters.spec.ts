import { Route } from '#lib/route.ts';
import type { MockData } from '#test/common/data.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import { restoreViewport } from '#test/medium/gallery/viewport.ts';
import type { Locator, Page } from '@playwright/test';

// On a phone the filter panel opens over the page (it used to be a 256 px column that squeezed the photos), and the
// chosen filters are one row that scrolls sideways. From 640 px up nothing changes.
const assets = () =>
  Array.from({ length: 8 }, (_, index) =>
    factory.asset({ thumbhash: null, fileCreatedAt: `2025-06-${String(20 - index).padStart(2, '0')}T12:00:00.000Z` }),
  );

const pages = {
  photos: (data: MockData) => {
    data.addAssets(assets());
    return Route.photos();
  },
  album: (data: MockData) => {
    const list = assets();
    const album = factory.album({ albumName: 'Summer trip' });
    data.addAssets(list).addAlbums(album).addToAlbum(album.id, list);
    return Route.viewAlbum(album);
  },
};

const manyFilters = '?country=France&make=Canon&model=EOS%20R5&type=image&rating=4';

const open = async (page: Page, url: string) => {
  await page.goto(url);
  await expect(page.locator('[data-thumbnail-focus-container]').first()).toBeVisible({ timeout: 120_000 });
};

// What a desktop leaves behind when its panel is open (the default). The page lives for the whole worker: without the
// dispose, the panel would be open in every later test.
const openWithStoredPanel = async (page: Page, url: string) => {
  const stored = await page.addInitScript(() => {
    if (location.protocol.startsWith('http')) {
      localStorage.setItem('gallery-filter-collapsed', 'false');
    }
  });
  await open(page, url);
  await stored.dispose();
};

// Every thumbnail's place: the grid is the same before and after the panel opens only if it did not move.
const gridShape = (page: Page) =>
  page.evaluate(() =>
    [...document.querySelectorAll('[data-thumbnail-focus-container]')]
      .map((element) => {
        const { x, y, width } = element.getBoundingClientRect();
        return [x, y, width].map((value) => Math.round(value)).join(',');
      })
      .join(' | '),
  );

// Locator.click() keeps reporting "element was detached" on these pages in this headless Chromium while a real
// mouse click on the same spot works, so press by position.
const press = async (locator: Locator, page: Page) => {
  const box = (await locator.boundingBox())!;
  await page.mouse.click(box.x + box.width / 2, box.y + box.height / 2);
};

test.afterEach(restoreViewport);

test.describe('phone', () => {
  // The page and its context are shared by the worker: size the window by hand.
  test.beforeEach(async ({ page }) => page.setViewportSize({ width: 390, height: 844 }));

  for (const [name, setup] of Object.entries(pages)) {
    test.describe(name, () => {
      test('the panel opens over the page and closes by its button, a touch outside and Escape', async ({
        page,
        data,
      }) => {
        const url = setup(data);
        // A desktop that left the panel open must not open it on a phone.
        await openWithStoredPanel(page, url);
        await expect(page.getByTestId('filter-drawer-overlay')).toHaveCount(0);
        await page.waitForTimeout(1500);
        const before = await gridShape(page);

        for (const close of ['button', 'touch', 'escape'] as const) {
          const toggle = page.getByTestId('filter-toggle-btn');
          await press(toggle, page);
          const panel = page.getByTestId('discovery-panel');
          await expect(panel).toBeVisible();
          // Over the page: the photos did not move or shrink.
          expect(await gridShape(page)).toEqual(before);
          // Over its bar at the top too: nothing of the page can be touched.
          expect(await page.getByTestId('filter-drawer-overlay').boundingBox()).toEqual({
            x: 0,
            y: 0,
            width: 390,
            height: 844,
          });
          expect(
            await page.evaluate(
              () => !!document.elementFromPoint(360, 30)?.closest('[data-testid="filter-drawer-overlay"]'),
            ),
          ).toBe(true);
          const box = await panel.boundingBox();
          expect(box!.width).toBeLessThanOrEqual(288);

          if (close === 'button') {
            await press(page.getByTestId('collapse-panel-btn'), page);
          } else if (close === 'touch') {
            await page.mouse.click(360, 500);
          } else {
            await page.keyboard.press('Escape');
          }
          await expect(page.getByTestId('filter-drawer-overlay')).toHaveCount(0);
          await expect(toggle).toBeFocused();
        }
        // Nothing was saved as "collapsed" by closing the drawer.
        expect(await page.evaluate(() => localStorage.getItem('gallery-filter-collapsed'))).toBe('false');
      });

      test('the bottom bar holds the filters button and Years / Months / All, and the top holds no button', async ({
        page,
        data,
      }) => {
        await open(page, setup(data));
        const shell = page.getByTestId('timeline-mobile-grouping-control-shell');
        const filters = shell.getByTestId('filter-toggle-btn');
        const pill = shell.getByTestId('timeline-grouping-control');
        const [f, p] = await Promise.all([filters.boundingBox(), pill.boundingBox()]);
        expect(f!.x + f!.width).toBeLessThanOrEqual(p!.x);
        // 44 px, a comfortable touch.
        expect(Math.round(p!.height)).toBe(44);
        expect(Math.round(f!.height)).toBe(44);
        // Both fit in the window.
        expect(f!.x).toBeGreaterThanOrEqual(0);
        expect(p!.x + p!.width).toBeLessThanOrEqual(390);
        // No room left for the size buttons: pinch does it.
        await expect(page.getByTestId('overview-size-control')).toBeHidden();
        // Nowhere else on the page, and no search of its own: the bar at the top is the only one.
        await expect(page.getByTestId('filter-toggle-btn')).toHaveCount(1);
        await expect(shell.getByTestId('scoped-search-button')).toHaveCount(0);
      });

      test('several filters stay on one row that scrolls, with the count and Clear all reachable', async ({
        page,
        data,
      }) => {
        const url = setup(data);
        await open(page, url + (url.includes('?') ? '&' : '?') + manyFilters.slice(1));
        const bar = page.getByTestId('active-filters-bar');
        await expect(bar).toBeVisible();
        const count = page.getByTestId('result-count');
        const clear = page.getByTestId('clear-all-btn');
        await expect(count).toBeVisible();
        const chips = bar.locator('button[aria-label]');
        expect(await chips.count()).toBeGreaterThanOrEqual(3);

        // One row: every chip, the count and Clear all share a line, and the row is wider than the screen.
        const tops = await bar
          .locator('> *, > * > *')
          .evaluateAll((nodes) =>
            nodes
              .filter((n) => n.getBoundingClientRect().width > 0)
              .map((n) => Math.round(n.getBoundingClientRect().top)),
          );
        const barBox = (await bar.boundingBox())!;
        expect(barBox.height).toBeLessThan(48);
        expect(await bar.evaluate((el) => el.scrollWidth > el.clientWidth)).toBe(true);
        // It scrolls from edge to edge (8 px, as the bar above it), not inside a narrower box.
        const row = (await bar.boundingBox())!;
        expect(row.x).toBeLessThanOrEqual(16);
        expect(row.x + row.width).toBeGreaterThanOrEqual(390 - 16);
        expect(tops.length).toBeGreaterThan(4);

        await clear.evaluate((element) => element.scrollIntoView({ inline: 'center' }));
        await press(clear, page);
        await expect(bar).toHaveCount(0);
      });
    });
  }

  // The row of chosen filters keeps its place while it is empty.
  for (const kind of ['album', 'space', 'space album'] as const) {
    test(`${kind}: choosing a filter does not move the title and the photos`, async ({ page, data, api }) => {
      const list = assets();
      const space = {
        id: '00000000-0000-4000-8000-0000000000a1',
        name: 'Family',
        assetCount: list.length,
        albumCount: 1,
        memberCount: 1,
        createdById: 'user-1',
        createdAt: '2025-01-01T00:00:00.000Z',
      };
      const album = factory.album({ albumName: 'Summer trip' });
      data.addAssets(list).addAlbums(album).addToAlbum(album.id, list);
      api.on({
        getSpace: () => ({ json: space }),
        getMembers: () => ({ json: [] }),
        markSpaceViewed: () => ({ status: 204 }),
        getSharedSpaceAlbums: () => ({ json: [{ ...album, folderId: null }] }),
      });
      const url = {
        album: Route.viewAlbum(album),
        space: Route.viewSpace(space),
        'space album': Route.viewSpaceAlbum({ spaceId: space.id, albumId: album.id }),
      }[kind];
      await open(page, url);
      await page.waitForTimeout(1500);
      const before = await gridShape(page);
      await open(page, url + '?type=image');
      await expect(page.getByTestId('active-filters-bar')).toBeVisible();
      await page.waitForTimeout(1500);
      expect(await gridShape(page)).toEqual(before);
      if (kind === 'space') {
        expect(api.markSpaceViewed).toHaveBeenCalled();
      }
    });
  }

  test('shared album: the bottom bar does not cover the like and comment buttons', async ({ page, data }) => {
    const list = assets();
    const album = factory.album({
      albumName: 'Summer trip',
      albumUsers: factory.albumUsers({ owner: data.user, viewers: [factory.user()] }),
    });
    data.addAssets(list).addAlbums(album).addToAlbum(album.id, list);
    await open(page, Route.viewAlbum(album));
    const shell = page.getByTestId('timeline-mobile-grouping-control-shell');
    const [like, activity, bar] = await Promise.all([
      page.getByRole('button', { name: /^like$/i }).boundingBox(),
      page.getByRole('button', { name: /^activity$/i }).boundingBox(),
      shell.getByTestId('timeline-grouping-control').boundingBox(),
    ]);
    expect(like!.y + like!.height).toBeLessThanOrEqual(bar!.y);
    expect(activity!.y + activity!.height).toBeLessThanOrEqual(bar!.y);
  });

  test('person page: the filters button is in the bottom bar and opens the drawer', async ({ page, data }) => {
    const person = factory.person({ name: 'Alice' });
    data.addAssets(assets()).addPeople([person]);
    await open(page, Route.viewPerson(person));
    const shell = page.getByTestId('timeline-mobile-grouping-control-shell');
    await expect(page.getByTestId('filter-toggle-btn')).toHaveCount(1);
    await press(shell.getByTestId('filter-toggle-btn'), page);
    await expect(page.getByTestId('filter-drawer-overlay')).toBeVisible();
  });

  test('adding photos to an album: the filters button is in reach and opens the filters', async ({ page, data }) => {
    await open(page, pages.album(data));
    await page.getByRole('button', { name: /^add[ _]photos$/i }).click();
    await expect(page.getByTestId('timeline-mobile-grouping-control-shell')).toBeVisible();
    await page.waitForTimeout(1000);
    const toggle = page.getByTestId('filter-toggle-btn');
    await expect(toggle).toHaveCount(1);
    // Nothing lies over it.
    const box = (await toggle.boundingBox())!;
    expect(
      await page.evaluate(
        ([x, y]) => !!document.elementFromPoint(x, y)?.closest('[data-testid="filter-toggle-btn"]'),
        [box.x + box.width / 2, box.y + box.height / 2],
      ),
    ).toBe(true);
    await press(toggle, page);
    await expect(page.getByTestId('filter-drawer-overlay')).toBeVisible();
    await expect(page.getByTestId('discovery-panel')).toBeVisible();
  });

  for (const kind of ['photos', 'album', 'space', 'space album'] as const) {
    test(`${kind}: "Add all results" is there after a search, the panel still closed`, async ({ page, data, api }) => {
      const list = assets();
      const space = {
        id: '00000000-0000-4000-8000-0000000000a1',
        name: 'Family',
        assetCount: list.length,
        albumCount: 1,
        memberCount: 1,
        createdById: 'user-1',
        createdAt: '2025-01-01T00:00:00.000Z',
      };
      const album = factory.album({ albumName: 'Summer trip' });
      data.addAssets(list).addAlbums(album).addToAlbum(album.id, list);
      api.on({
        getSpace: () => ({ json: space }),
        getMembers: () => ({ json: [] }),
        markSpaceViewed: () => ({ status: 204 }),
        getSharedSpaceAlbums: () => ({ json: [{ ...album, folderId: null }] }),
        searchSmartFacets: () => ({
          json: {
            total: 36,
            timeBuckets: [],
            countries: [],
            cities: [],
            cameraMakes: [],
            cameraModels: [],
            tags: [],
            people: [],
            ratings: [],
            mediaTypes: [],
            hasUnnamedPeople: false,
          },
        }),
      });
      const url = {
        photos: Route.photos(),
        album: Route.viewAlbum(album),
        space: Route.viewSpace(space),
        'space album': Route.viewSpaceAlbum({ spaceId: space.id, albumId: album.id }),
      }[kind];
      // The count is in the translated text. The page lives for the whole worker: give it its keys back.
      const english = await page.addInitScript(() => {
        if (location.protocol.startsWith('http')) {
          localStorage.setItem('lang', 'en');
        }
      });
      await page.goto(url + '?q=beach');
      await english.dispose();
      await expect(page.getByTestId('add-all-to-collection')).toContainText('36');
      await expect(page.getByTestId('discovery-panel')).toHaveCount(0);
      if (kind === 'space') {
        expect(api.markSpaceViewed).toHaveBeenCalled();
      }
    });
  }

  test('the map keeps its own drawer', async ({ page }) => {
    await page.goto(Route.map());
    await press(page.getByTestId('map-mobile-filter-toggle'), page);
    const overlay = page.getByTestId('map-mobile-filter-overlay');
    await expect(overlay).toBeVisible();
    await expect(page.getByTestId('discovery-panel')).toBeVisible();
    await page.keyboard.press('Escape');
    await expect(overlay).toHaveCount(0);
  });
});

test.describe('tablet', () => {
  test.beforeEach(async ({ page }) => page.setViewportSize({ width: 700, height: 900 }));
  test('from 640 px up the buttons stay at the top, once, and the pill keeps its size buttons', async ({
    page,
    data,
  }) => {
    const url = pages.photos(data);
    await openWithStoredPanel(page, url);
    await press(page.getByTestId('collapse-panel-btn'), page);
    await expect(page.getByTestId('filter-toggle-btn')).toHaveCount(1);
    await expect(
      page.getByTestId('timeline-mobile-grouping-control-shell').getByTestId('filter-toggle-btn'),
    ).toHaveCount(0);
    await expect(
      page.getByTestId('timeline-mobile-grouping-control-shell').getByTestId('overview-size-control'),
    ).toBeVisible();
  });
});

test.describe('computer', () => {
  test.beforeEach(async ({ page }) => page.setViewportSize({ width: 1440, height: 900 }));
  test('the magnifier beside Years / Months / All opens the one search', async ({ page, data, api }) => {
    api.on({ getMlHealth: () => ({ json: { smartSearchHealthy: true } }) });
    await open(page, pages.album(data));
    await press(page.getByTestId('scoped-search-button'), page);
    await expect(page.getByRole('dialog').getByRole('combobox')).toBeFocused();
  });

  test('the panel stays beside the photos', async ({ page, data }) => {
    const url = pages.photos(data);
    await openWithStoredPanel(page, url + manyFilters);
    await expect(page.getByTestId('discovery-panel')).toBeVisible();
    await expect(page.getByTestId('filter-drawer-overlay')).toHaveCount(0);
    await expect(page.getByTestId('filter-toggle-btn')).toHaveCount(0);
    await press(page.getByTestId('collapse-panel-btn'), page);
    await expect(page.getByTestId('filter-toggle-btn')).toBeVisible();
    await press(page.getByTestId('filter-toggle-btn'), page);
    await expect(page.getByTestId('discovery-panel')).toBeVisible();
    await expect(page.getByTestId('filter-drawer-overlay')).toHaveCount(0);
  });
});
