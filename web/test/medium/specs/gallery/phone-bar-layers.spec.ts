import { Route } from '#lib/route.ts';
import type { MockData } from '#test/common/data.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import { restoreViewport } from '#test/medium/gallery/viewport.ts';
import type { Page } from '@playwright/test';

// The phone's floating bar lies over the photos only: the side menu, the panels of the top bar and the photo
// viewer all lie over it.
const assets = (extra: object = {}) =>
  Array.from({ length: 30 }, (_, index) =>
    factory.asset({
      thumbhash: null,
      fileCreatedAt: `2025-06-${String(30 - index).padStart(2, '0')}T12:00:00.000Z`,
      ...extra,
    }),
  );

const space = {
  id: '00000000-0000-4000-8000-0000000000a1',
  name: 'Family',
  assetCount: 30,
  albumCount: 0,
  memberCount: 1,
  createdById: 'user-1',
  createdAt: '2025-01-01T00:00:00.000Z',
};

// The pages that have both the side menu and the bar.
const pages = {
  photos: (data: MockData) => {
    data.addAssets(assets());
    return Route.photos();
  },
  'recently added': (data: MockData) => {
    data.addAssets(assets());
    return Route.recentlyAdded();
  },
  favorites: (data: MockData) => {
    data.addAssets(assets({ isFavorite: true }));
    return Route.favorites();
  },
  archive: (data: MockData) => {
    data.addAssets(assets({ visibility: 'archive' }));
    return Route.archive();
  },
  trash: (data: MockData) => {
    data.addAssets(assets({ isTrashed: true }));
    return Route.trash();
  },
  space: (data: MockData) => {
    data.addAssets(assets());
    return Route.viewSpace(space);
  },
};

const bar = (page: Page) => page.getByTestId('timeline-mobile-grouping-control-shell');

// What a finger would touch at each button of the bar: is it inside `selector`, or the bar itself?
const coveredBy = async (page: Page, selector: string) => {
  const points = await bar(page)
    .locator('button')
    .evaluateAll((buttons) =>
      buttons.map((button) => {
        const { x, y, width, height } = button.getBoundingClientRect();
        return [x + width / 2, y + height / 2];
      }),
    );
  return page.evaluate(
    ([points, selector]) => points.map(([x, y]) => !!document.elementFromPoint(x, y)?.closest(selector)),
    [points, selector] as const,
  );
};

test.afterEach(restoreViewport);
test.beforeEach(async ({ page, api }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  api.on({
    getSpace: () => ({ json: space }),
    getMembers: () => ({ json: [] }),
    markSpaceViewed: () => ({ status: 204 }),
    getSharedSpaceAlbums: () => ({ json: [] }),
  });
});

for (const [name, setup] of Object.entries(pages)) {
  test(`${name}: the side menu lies over the bar`, async ({ page, data, api }) => {
    await page.goto(setup(data));
    await expect(bar(page)).toBeVisible({ timeout: 120_000 });
    const month = bar(page).getByTestId('timeline-grouping-month');
    const all = await bar(page).getByTestId('timeline-grouping-day').boundingBox();
    if (name === 'photos') {
      await month.click();
      await expect(month).toHaveAttribute('aria-pressed', 'true');
    }
    // The menu is 16 rem wide: the first buttons of the bar are under it.
    await page.locator('#top-menu-button').click();
    await expect(page.locator('#sidebar')).not.toHaveAttribute('inert');
    await page.waitForTimeout(600);
    const menu = await page.getByTestId('sidebar-panel').boundingBox();
    const first = await bar(page).locator('button').first().boundingBox();
    expect(first!.x + first!.width / 2).toBeLessThan(menu!.x + menu!.width);
    const covered = await coveredBy(page, '#sidebar');
    expect(covered[0]).toBe(true);
    // Beside the menu the bar still shows, but a tap there only closes the menu.
    if (name === 'photos') {
      expect(all!.x + all!.width / 2).toBeGreaterThan(menu!.x + menu!.width);
      await page.mouse.click(all!.x + all!.width / 2, all!.y + all!.height / 2);
      await expect(page.locator('#sidebar')).toHaveAttribute('inert');
      await expect(month).toHaveAttribute('aria-pressed', 'true');
      await expect(page.locator('#immich-asset-viewer')).toHaveCount(0);
    } else if (name === 'space') {
      expect(api.markSpaceViewed).toHaveBeenCalled();
    }
  });
}

test('the photo viewer opened from search results lies over the bar', async ({ page, data, api }) => {
  data.addAssets(assets());
  api.on({ getMlHealth: () => ({ json: { smartSearchHealthy: true } }) });
  await page.goto(Route.photos() + '?q=beach');
  const centers = await bar(page)
    .locator('button')
    .evaluateAll((buttons) =>
      buttons.map((button) => {
        const { x, y, width, height } = button.getBoundingClientRect();
        return [x + width / 2, y + height / 2];
      }),
    );
  await page.locator('[data-thumbnail-focus-container]').first().click();
  await expect(page.locator('#immich-asset-viewer')).toBeVisible();
  await expect
    .poll(() =>
      page.evaluate(
        (points) => points.every(([x, y]) => !!document.elementFromPoint(x, y)?.closest('#immich-asset-viewer')),
        centers,
      ),
    )
    .toBe(true);
});

// Everything else that opens over the page: where it reaches the bar, it is on top.
const overlays: Record<string, (page: Page) => Promise<string>> = {
  'filter drawer': async (page) => {
    await bar(page).locator('button').first().click();
    await expect(page.getByRole('dialog').last()).toBeVisible();
    return '[role="dialog"]';
  },
  'notifications panel': async (page) => {
    await page.getByRole('button', { name: 'notifications', exact: true }).click();
    return '#notification-panel';
  },
  'account panel': async (page) => {
    await page.locator('#dashboard-navbar button[title$=")"]').click();
    return '#account-info-panel';
  },
  'global search': async (page) => {
    await page.locator('#dashboard-navbar').getByRole('button', { name: 'go_to_search' }).click();
    return '[role="dialog"]';
  },
};

for (const [name, open] of Object.entries(overlays)) {
  test(`${name} lies over the bar`, async ({ page, data, api }) => {
    data.addAssets(assets());
    api.on({ getMlHealth: () => ({ json: { smartSearchHealthy: true } }) });
    await page.goto(Route.photos());
    await expect(bar(page)).toBeVisible({ timeout: 120_000 });
    const centers = await bar(page)
      .locator('button')
      .evaluateAll((buttons) =>
        buttons.map((button) => {
          const { x, y, width, height } = button.getBoundingClientRect();
          return [x + width / 2, y + height / 2];
        }),
      );
    const selector = await open(page);
    await page.waitForTimeout(600);
    const over = await page.evaluate(
      ([centers, selector]) =>
        centers.map(([x, y]) => {
          const box = [...document.querySelectorAll(selector)].at(-1)!.getBoundingClientRect();
          const reaches = x > box.left && x < box.right && y > box.top && y < box.bottom;
          const top = document.elementFromPoint(x, y)!;
          return { reaches, onTop: !!top.closest(selector), top: `${top.tagName} ${top.className}` };
        }),
      [centers, selector] as const,
    );
    console.log(name, over.filter((point) => point.reaches).length, 'of', over.length, 'buttons reached');
    expect(over.filter((point) => point.reaches && !point.onTop)).toEqual([]);
  });
}

// The still copy shown while a filtered view reloads covers the photos, not the bar.
test('the view held during a reload lies under the bar', async ({ page, data }) => {
  data.addAssets(assets());
  await page.goto(Route.photos() + '?type=image');
  await expect(bar(page)).toBeVisible({ timeout: 120_000 });
  await expect(page.locator('[data-asset]').first()).toBeVisible();
  const buckets = /\/timeline\/buckets\?/;
  const reload = Promise.withResolvers<void>();
  await page.route(buckets, async (route) => {
    await reload.promise;
    await route.fallback();
  });
  await page.getByRole('button', { name: /^clear/i }).click();
  await expect(page.locator('.gallery-held-view')).toHaveCount(1);
  expect(await coveredBy(page, '[data-testid="timeline-mobile-grouping-control-shell"]')).not.toContain(false);
  // The page is the worker's: let the reload finish, the next test needs its photos.
  reload.resolve();
  await expect(page.locator('.gallery-held-view')).toHaveCount(0);
  await page.unroute(buckets);
});

test('the side menu stays over the bar while it closes', async ({ page, data }) => {
  data.addAssets(assets());
  await page.emulateMedia({ reducedMotion: 'no-preference' });
  await page.goto(Route.photos());
  await expect(bar(page)).toBeVisible({ timeout: 120_000 });
  const first = await bar(page).locator('button').first().boundingBox();
  const point = [first!.x + first!.width / 2, first!.y + first!.height / 2] as const;
  await page.locator('#top-menu-button').click();
  await expect.poll(async () => (await page.getByTestId('sidebar-panel').boundingBox())!.width).toBe(256);
  // Every frame of the closing where the menu still reaches the button, what is painted there.
  const frames = page.evaluate(
    ([x, y]) =>
      new Promise<boolean[]>((resolve) => {
        const panel = document.querySelector('[data-testid="sidebar-panel"]')!;
        const seen: boolean[] = [];
        const read = () => {
          const { width, right } = panel.getBoundingClientRect();
          if (width < 1) {
            resolve(seen);
            return;
          }
          if (right > x && width < 256) {
            // A closing menu is inert, which hides it from hit testing but not from the screen.
            document.querySelector<HTMLElement>('#sidebar')!.inert = false;
            seen.push(!!document.elementFromPoint(x, y)?.closest('#sidebar'));
          }
          requestAnimationFrame(read);
        };
        read();
      }),
    point,
  );
  await page.keyboard.press('Escape');
  const seen = await frames;
  expect(seen.length).toBeGreaterThan(0);
  expect(seen).not.toContain(false);
  await page.emulateMedia({ reducedMotion: null });
});
