import { fullRecap, recapAsset } from '#test/common/gallery/recap.ts';
import { expect, test } from '#test/medium/fixtures.ts';

const recaps = {
  years: [
    { year: 2025, count: 1302, asset: recapAsset(1) },
    { year: 2024, count: 1162, asset: null },
  ],
  allTimeCount: 2464,
  since: '2024-01-03',
};

// The recap player: the shelf on the Memories page, turning pages, and what an unknown page does.
test('opens a year from the Memories page, turns its pages and comes back', async ({ page, api }) => {
  const recap = fullRecap();
  api.on({ getRecaps: () => ({ json: recaps }), getRecap: () => ({ json: recap }) });
  await page.goto('/memories');

  const shelf = page.getByTestId('recap-shelf');
  await expect(shelf.getByRole('link')).toHaveCount(3);
  await shelf.getByRole('link', { name: '2025' }).click();
  await expect(page).toHaveURL(/\/recaps\/2025$/);

  // with the timer stopped only the arrow keys turn the pages
  await page.getByRole('button', { name: 'pause' }).click();
  for (const name of recap.pages.slice(0, -1)) {
    await expect(page.getByTestId(`recap-page-${name}`)).toBeVisible();
    await page.keyboard.press('ArrowRight');
  }
  await expect(page.getByTestId('recap-page-poster')).toBeVisible();
  await page.keyboard.press('ArrowRight');
  await expect(page.getByTestId('recap-page-poster')).toBeVisible();
  await page.keyboard.press('ArrowLeft');
  await expect(page.getByTestId('recap-page-colors')).toBeVisible();

  await page.keyboard.press('Escape');
  await expect(page).toHaveURL(/\/memories$/);
});

test('turns the page by itself until it is paused', async ({ page, api }) => {
  api.on({ getRecap: () => ({ json: fullRecap({ pages: ['cover', 'count', 'hours', 'poster'] }) }) });
  await page.goto('/recaps/2025');

  await expect(page.getByTestId('recap-page-cover')).toBeVisible();
  await expect(page.getByTestId('recap-page-count')).toBeVisible();
  await page.getByRole('button', { name: 'pause' }).click();
  await page.waitForTimeout(6000);
  await expect(page.getByTestId('recap-page-count')).toBeVisible();
});

test('grows with a tall window and fills a phone', async ({ page, api }) => {
  api.on({ getRecap: () => ({ json: fullRecap({ pages: ['count', 'poster'] }) }) });
  for (const [width, height, expected] of [
    [1920, 1400, 875],
    [1440, 900, 562.5],
    [390, 844, 390],
  ]) {
    await page.setViewportSize({ width, height });
    await page.goto('/recaps/2025');
    const box = await page.getByTestId('recap-page-count').boundingBox();
    expect(box).toMatchObject({ width: expected, height });
  }
});

test('holding a page pauses it, and letting go stays on it', async ({ page, api }) => {
  api.on({ getRecap: () => ({ json: fullRecap({ pages: ['cover', 'count', 'hours', 'poster'] }) }) });
  await page.goto('/recaps/2025');
  const next = page.getByRole('button', { name: 'next' });
  const touch = async (hold: number, ends: string[]) => {
    await next.dispatchEvent('pointerdown', { pointerType: 'touch' });
    await page.waitForTimeout(hold);
    for (const type of ends) {
      await next.dispatchEvent(type, { pointerType: 'touch' });
    }
  };

  // a finger leaves the button before its click comes, a mouse stays on it, and a long touch may end without a click
  await touch(400, ['pointerup', 'pointerleave', 'click']);
  await expect(page.getByTestId('recap-page-cover')).toBeVisible();
  await touch(400, ['pointerup', 'click']);
  await expect(page.getByTestId('recap-page-cover')).toBeVisible();
  await touch(400, ['pointerup', 'pointerleave']);
  await expect(page.getByTestId('recap-page-cover')).toBeVisible();

  await touch(0, ['pointerup', 'pointerleave', 'click']);
  await expect(page.getByTestId('recap-page-count')).toBeVisible();
  await touch(400, ['pointerup', 'pointerleave']);
  await next.press('Enter');
  await expect(page.getByTestId('recap-page-hours')).toBeVisible();
});

test('saves the last page as a picture', async ({ page, api }) => {
  api.on({ getRecap: () => ({ json: fullRecap({ pages: ['poster'] }) }) });
  await page.goto('/recaps/2025');

  // the mock matches every download to an API operation, and this picture is made in the browser
  page.removeAllListeners('download');
  const download = page.waitForEvent('download');
  await page.getByRole('button', { name: 'recap_save_poster' }).click();
  const picture = await download;
  expect(picture.suggestedFilename()).toBe('recap-2025.jpg');
});

test('leaves out a page a newer server knows and this player does not', async ({ page, api }) => {
  api.on({
    getAllTimeRecap: () => ({
      json: fullRecap({ year: null, days: [], pages: ['cover', 'from_the_future', 'poster'] }),
    }),
  });
  await page.goto('/recaps/all-time');

  await page.getByRole('button', { name: 'next' }).click();
  await expect(page.getByTestId('recap-page-poster')).toBeVisible();
});

test('shows no shelf without recaps', async ({ page }) => {
  await page.goto('/memories');
  await expect(page.getByTestId('recap-shelf')).toHaveCount(0);
});
