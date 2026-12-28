import { Route } from '#lib/route.ts';
import type { MockData } from '#test/common/data.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import type { Mock } from '#test/medium/mocks/mock.ts';
import type { Page } from '@playwright/test';

// The magnifier beside Years / Months / All grows in place into a search field for the page: it names the
// scope, suggests only what the page itself can narrow to, and leaves Ctrl+K as the general search.
const suggestions = {
  cameraMakes: [],
  countries: ['France', 'Spain'],
  hasAssetsInAlbum: false,
  hasAssetsNotInAlbum: false,
  hasFavorites: false,
  hasUnnamedPeople: false,
  mediaTypes: [],
  people: [{ id: 'person-alice', name: 'Alice' }],
  ratings: [],
  tags: [{ id: 'tag-beach', name: 'Beach', value: 'Beach' }],
};

const pages = {
  album: {
    scope: 'Search in “Summer trip”',
    open: (data: MockData) => {
      const assets = Array.from({ length: 6 }, (_, index) =>
        factory.asset({
          thumbhash: null,
          fileCreatedAt: `2025-06-${String(20 - index).padStart(2, '0')}T12:00:00.000Z`,
        }),
      );
      const album = factory.album({ albumName: 'Summer trip' });
      data.addAssets(assets).addAlbums(album).addToAlbum(album.id, assets);
      return { url: Route.viewAlbum(album), scopeParam: `albumId=${album.id}` };
    },
  },
};

const recordRequests = (page: Page) => {
  const urls: string[] = [];
  page.on('request', (request) => {
    if (request.url().includes('/api/')) {
      urls.push(new URL(request.url()).pathname + new URL(request.url()).search);
    }
  });
  return urls;
};

for (const [name, config] of Object.entries(pages)) {
  test.describe(`search in place on ${name}`, () => {
    const setup = async ({ page, data, api }: { page: Page; data: MockData; api: Mock['api'] }) => {
      // The mock server's pages show translation keys unless a language is chosen.
      await page.context().addInitScript(() => {
        if (location.protocol.startsWith('http')) {
          localStorage.setItem('lang', 'en');
        }
      });
      const opened = config.open(data);
      api.on({
        getFilterSuggestions: () => ({ json: suggestions }),
        // The general search (Ctrl+K) asks whether smart search is up.
        getMlHealth: () => ({ json: { smartSearchHealthy: true } }),
      });
      await page.goto(opened.url);
      await expect(page.getByTestId('scoped-search-button')).toBeVisible();
      return opened;
    };

    test('the magnifier opens a field in place that names where it searches', async ({ page, data, api, app }) => {
      await setup({ page, data, api });

      await page.getByTestId('scoped-search-button').click();

      const input = page.getByTestId('scoped-search-input');
      await expect(input).toBeFocused();
      await expect(input).toHaveAttribute('placeholder', config.scope);
      await expect(page.getByTestId('filter-toolbar-root').getByTestId('scoped-search-input')).toBeVisible();
      await expect(app.dialog).toHaveCount(0);
    });

    test('suggestions are the page’s own and nothing from outside is requested', async ({ page, data, api }) => {
      const { scopeParam } = await setup({ page, data, api });
      const requests = recordRequests(page);
      await page.getByTestId('scoped-search-button').click();

      await page.getByTestId('scoped-search-input').fill('a');

      const options = page.getByTestId('scoped-search-option');
      await expect(options).toHaveText([/Alice/, /France/, /Spain/, /Beach/]);
      await expect(page.getByTestId('scoped-search-suggestions')).not.toContainText(/everywhere/i);
      const suggestionRequests = requests.filter((url) => url.includes('/search/suggestions/filters'));
      expect(suggestionRequests.length).toBeGreaterThan(0);
      for (const url of suggestionRequests) {
        expect(url).toContain(scopeParam);
      }
      expect(
        requests.filter((url) =>
          /\/search\/(smart|person|places|metadata|statistics)|^\/api\/spaces|\/albums\?/.test(url),
        ),
      ).toEqual([]);
    });

    test('Enter runs the page search', async ({ page, data, api }) => {
      await setup({ page, data, api });
      await page.getByTestId('scoped-search-button').click();

      await page.getByTestId('scoped-search-input').fill('sunset');
      await page.keyboard.press('Enter');

      await expect(page).toHaveURL(/[?&]q=sunset/);
      await expect(page.getByTestId('scoped-search-input')).toHaveCount(0);
      await expect(page.getByTestId('scoped-search-button')).toBeFocused();
    });

    test('the results keep the side margins of the page', async ({ page, data, api }) => {
      await setup({ page, data, api });
      const thumbnail = page.locator('[data-thumbnail-focus-container]').first();
      const title = page.getByRole('textbox', { name: 'Edit title' });
      const left = async () => ({
        thumbnail: Math.round((await thumbnail.boundingBox())!.x),
        title: (await title.count()) > 0 ? Math.round((await title.boundingBox())!.x) : undefined,
      });
      await expect(thumbnail).toBeVisible();
      const before = await left();

      await page.getByTestId('scoped-search-button').click();
      await page.getByTestId('scoped-search-input').fill('sunset');
      await page.keyboard.press('Enter');

      await expect(page.getByTestId('result-count')).toBeVisible();
      await expect(thumbnail).toBeVisible();
      expect(await left()).toEqual(before);
    });

    test('a picked suggestion becomes a filter of the page', async ({ page, data, api }) => {
      await setup({ page, data, api });
      await page.getByTestId('scoped-search-button').click();
      await page.getByTestId('scoped-search-input').fill('beach');

      await page.keyboard.press('ArrowDown');
      await page.keyboard.press('Enter');

      await expect(page).toHaveURL(/tag-beach/);
      await expect(page.getByTestId('scoped-search-input')).toHaveCount(0);
    });

    test('Escape closes the field, keeps the search already run and returns focus to the magnifier', async ({
      page,
      data,
      api,
    }) => {
      const { url } = await setup({ page, data, api });
      await page.goto(`${url}?q=sunset`);
      await page.getByTestId('scoped-search-button').click();
      await page.getByTestId('scoped-search-input').fill('another');

      await page.keyboard.press('Escape');

      await expect(page.getByTestId('scoped-search-input')).toHaveCount(0);
      await expect(page).toHaveURL(/[?&]q=sunset/);
      await expect(page.getByTestId('scoped-search-button')).toBeFocused();
    });

    test('a click outside closes the field and keeps the search already run', async ({ page, data, api }) => {
      const { url } = await setup({ page, data, api });
      await page.goto(`${url}?q=sunset`);
      await page.getByTestId('scoped-search-button').click();
      await expect(page.getByTestId('scoped-search-input')).toBeVisible();

      await page.mouse.click(700, 500);

      await expect(page.getByTestId('scoped-search-input')).toHaveCount(0);
      await expect(page).toHaveURL(/[?&]q=sunset/);
    });

    test('Ctrl+K is still the general search', async ({ page, data, api, app }) => {
      await setup({ page, data, api });

      await app.commandPalette.open();

      await expect(app.dialog).toBeVisible();
      await expect(app.dialog.locator('input').first()).toBeFocused();
      await expect(page.getByTestId('scoped-search-input')).toHaveCount(0);
    });
  });
}

test('the photos page has no magnifier of its own: the bar at the top already searches the whole library', async ({
  page,
  data,
}) => {
  data.addAssets([factory.asset({ thumbhash: null })]);
  await page.goto(Route.photos());
  await expect(page.locator('[data-thumbnail-focus-container]').first()).toBeVisible();
  await expect(page.getByTestId('timeline-desktop-grouping-control')).toBeVisible();
  await expect(page.getByTestId('scoped-search-button')).toHaveCount(0);
});
