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

test('begins with music, and remembers another choice or none', async ({ page, api }) => {
  api.on({ getRecap: () => ({ json: fullRecap({ pages: ['cover', 'count', 'poster'] }) }) });
  const first = page.waitForResponse(/finish.*\.mp3/);
  await page.goto('/recaps/2025');
  await first;
  await page.getByRole('button', { name: 'pause' }).click();

  const openMusic = () => page.getByRole('button', { name: 'recap_music', exact: true }).click();
  await openMusic();
  const sheet = page.getByTestId('recap-music');
  await expect(sheet.getByRole('radio')).toHaveCount(6);
  await expect(sheet.getByRole('radio', { name: /recap_music_finish/ })).toBeChecked();

  // the arrows choose here, they do not turn the page behind it
  const other = page.waitForResponse(/stars.*\.mp3/);
  await page.keyboard.press('ArrowUp');
  const file = await other;
  expect(file.ok()).toBe(true);
  await expect(sheet.getByRole('radio', { name: /recap_music_stars/ })).toBeChecked();
  await expect(page.getByTestId('recap-page-cover')).toBeVisible();

  // Escape closes the choice, not the recap
  await page.keyboard.press('Escape');
  await expect(sheet).toBeHidden();
  await expect(page.getByTestId('recap-page-cover')).toBeVisible();

  const again = page.waitForResponse(/stars.*\.mp3/);
  await page.reload();
  await again;
  await openMusic();
  await expect(sheet.getByRole('radio', { name: /recap_music_stars/ })).toBeChecked();

  await sheet.getByText('recap_music_none', { exact: true }).click();
  await page.reload();
  await openMusic();
  await expect(sheet.getByRole('radio', { name: /recap_music_none/ })).toBeChecked();
});

test('holiday and season loops are folded away until they are looked for', async ({ page, api }) => {
  api.on({ getRecap: () => ({ json: fullRecap({ pages: ['cover', 'count', 'poster'] }) }) });
  await page.goto('/recaps/2025');
  await page.getByRole('button', { name: 'pause' }).click();
  const music = page.getByRole('button', { name: 'recap_music', exact: true });
  await music.click();
  const sheet = page.getByTestId('recap-music');
  const holidays = sheet.getByRole('button', { name: /recap_music_holidays/ });
  const seasons = sheet.getByRole('button', { name: /recap_music_seasons/ });
  await expect(holidays).toHaveAttribute('aria-expanded', 'false');
  await expect(seasons).toHaveAttribute('aria-expanded', 'false');

  await holidays.click();
  await expect(sheet.getByRole('radio')).toHaveCount(13);
  const file = page.waitForResponse(/sleigh.*\.mp3/);
  await sheet.getByText('recap_music_sleigh', { exact: true }).click();
  await file;
  await expect(sheet.getByRole('radio', { name: /recap_music_sleigh/ })).toBeChecked();
  // closed, it says what plays
  await holidays.click();
  await expect(sheet.getByRole('radio')).toHaveCount(6);
  await expect(holidays).toHaveText(/recap_music_sleigh/);

  // and it is open for the loop that was chosen
  await page.reload();
  await music.click();
  await expect(sheet.getByRole('radio', { name: /recap_music_sleigh/ })).toBeChecked();
  await expect(seasons).toHaveAttribute('aria-expanded', 'false');
});

test('waits on its page while music is chosen', async ({ page, api }) => {
  api.on({ getRecap: () => ({ json: fullRecap({ pages: ['cover', 'count', 'poster'] }) }) });
  await page.goto('/recaps/2025');
  await page.getByRole('button', { name: 'recap_music', exact: true }).click();
  await page.waitForTimeout(6000);
  await expect(page.getByTestId('recap-page-cover')).toBeVisible();
  await page.getByRole('button', { name: 'done' }).click();
  await expect(page.getByTestId('recap-page-count')).toBeVisible({ timeout: 8000 });
});

test('plays a song of one’s own, and keeps it', async ({ page, api, logger }) => {
  api.on({ getRecap: () => ({ json: fullRecap({ pages: ['cover', 'count', 'poster'] }) }) });
  await page.goto('/recaps/2025');
  await page.getByRole('button', { name: 'pause' }).click();
  await page.getByRole('button', { name: 'recap_music', exact: true }).click();
  const sheet = page.getByTestId('recap-music');
  await expect(sheet.getByRole('button', { name: /recap_music_own/ })).toBeVisible();

  // what cannot be played is not kept
  const picker = sheet.getByTestId('recap-song');
  await picker.setInputFiles({ name: 'notes.mp3', mimeType: 'audio/mpeg', buffer: Buffer.from('no music at all') });
  await expect(page.getByText('recap_music_failed')).toBeVisible();
  expect(logger.error).toHaveBeenCalledWith(/Could not load the song/);
  await expect(sheet.getByRole('radio', { name: /recap_music_finish/ })).toBeChecked();

  await picker.setInputFiles('src/lib/gallery/recap/music/daylight.mp3');
  await expect(sheet.getByRole('radio', { name: /daylight\.mp3/ })).toBeChecked();
  await expect(sheet.getByRole('radio', { name: /daylight\.mp3/ })).toBeFocused();
  await expect(sheet.getByRole('radio')).toHaveCount(7);

  await page.reload();
  await page.getByRole('button', { name: 'recap_music', exact: true }).click();
  await expect(sheet.getByRole('radio', { name: /daylight\.mp3/ })).toBeChecked();
});
