import type { MockData } from '#test/common/data.ts';
import { factory } from '#test/common/factories.ts';
import { fullRecap } from '#test/common/gallery/recap.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import { MemoryType, type MemoryResponseDto } from '@immich/sdk';
import { DateTime } from 'luxon';

const now = DateTime.utc().startOf('day');
/** The card of 2025's recap, opened before unless a test says otherwise. */
const newRecap = (data: MockData, overrides: Partial<MemoryResponseDto> = {}) => {
  const asset = factory.asset();
  data.addAssets(asset);
  const memory = factory.memory({
    type: MemoryType.Rule,
    data: { ruleId: 'year_recap', dedupeKey: 'year_recap:2025', context: { year: 2025, count: 1302 } },
    memoryAt: '2025-12-31T00:00:00.000Z',
    showAt: now.minus({ days: 2 }).toISO()!,
    seenAt: now.toISO()!,
    assets: [asset],
    ...overrides,
  });
  data.addMemories(memory);
  return memory;
};
const newMemory = (data: MockData, showAt: DateTime) => {
  const asset = factory.asset();
  data.addAssets(asset);
  const memory = factory.memory({ assets: [asset], data: { year: 2020 }, showAt: showAt.toISO()! });
  data.addMemories(memory);
  return memory;
};

// A year recap is a card among the memories: it opens the recap's pages, never the memory viewer.
test('opens from its card, turns its pages, is marked as seen and comes back', async ({ page, api, data }) => {
  const memory = newRecap(data, { seenAt: undefined });
  const recap = fullRecap();
  api.on({ getRecap: () => ({ json: recap }) });
  await page.goto('/memories');

  const card = page.getByTestId('memory-card');
  await expect(card).toHaveCount(1);
  expect(api.updateMemory.calls).toHaveLength(0);
  await card.click();
  await expect(page).toHaveURL(new RegExp(`/recaps/${memory.id}$`));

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
  expect(api.updateMemory).toHaveBeenCalledWith({
    params: { id: memory.id },
    body: { seenAt: expect.any(String) },
  });
  expect(api.updateMemory.calls).toHaveLength(1);

  await page.keyboard.press('Escape');
  await expect(page).toHaveURL(/\/memories$/);
});

test('an opened one is not marked again', async ({ page, api, data }) => {
  const memory = newRecap(data);
  api.on({ getRecap: () => ({ json: fullRecap() }) });
  await page.goto(`/recaps/${memory.id}`);
  await expect(page.getByTestId('recap-page-cover')).toBeVisible();
  expect(api.updateMemory.calls).toHaveLength(0);
});

test('is saved from its pages, so that it is kept', async ({ page, api, data }) => {
  const memory = newRecap(data);
  api.on({ getRecap: () => ({ json: fullRecap() }) });
  await page.goto(`/recaps/${memory.id}`);

  await page.getByRole('button', { name: 'favorite', exact: true }).click();
  await expect(page.getByRole('button', { name: 'unfavorite', exact: true })).toBeVisible();
  expect(api.updateMemory).toHaveBeenCalledWith({ params: { id: memory.id }, body: { isSaved: true } });
});

test('the memory viewer leads to it from a link, and passes over it between two others', async ({
  page,
  api,
  data,
}) => {
  const recap = newRecap(data, { memoryAt: '2025-06-15T00:00:00.000Z' });
  const newer = newMemory(data, now);
  const older = newMemory(data, now.minus({ days: 1 }));
  data.addMemories([
    { ...newer, memoryAt: '2025-06-20T00:00:00.000Z' },
    { ...older, memoryAt: '2025-06-10T00:00:00.000Z' },
  ]);
  api.on({ getRecap: () => ({ json: fullRecap() }) });
  await page.goto(`/memories/${recap.id}`);
  await expect(page).toHaveURL(new RegExp(`/recaps/${recap.id}$`));

  await page.goto(`/memories/${newer.id}`);
  await expect(page).toHaveURL(new RegExp(newer.assets[0].id));
  await page.keyboard.press('ArrowRight');
  await expect(page).toHaveURL(new RegExp(`/memories/${older.id}`));
});

test('goes back to the memories when it is gone', async ({ page }) => {
  await page.goto('/recaps/00000000-0000-4000-8000-000000000000');
  await expect(page).toHaveURL(/\/memories$/);
  await page.goto('/recaps/2025');
  await expect(page).toHaveURL(/\/memories$/);
});

test('turns the page by itself until it is paused', async ({ page, api, data }) => {
  api.on({ getRecap: () => ({ json: fullRecap({ pages: ['cover', 'count', 'hours', 'poster'] }) }) });
  await page.goto(`/recaps/${newRecap(data).id}`);

  await expect(page.getByTestId('recap-page-cover')).toBeVisible();
  await expect(page.getByTestId('recap-page-count')).toBeVisible();
  await page.getByRole('button', { name: 'pause' }).click();
  await page.waitForTimeout(6000);
  await expect(page.getByTestId('recap-page-count')).toBeVisible();
});

test('grows with a tall window and fills a phone', async ({ page, api, data }) => {
  api.on({ getRecap: () => ({ json: fullRecap({ pages: ['count', 'poster'] }) }) });
  for (const [width, height, expected] of [
    [1920, 1400, 875],
    [1440, 900, 562.5],
    [390, 844, 390],
  ]) {
    await page.setViewportSize({ width, height });
    await page.goto(`/recaps/${newRecap(data).id}`);
    const box = await page.getByTestId('recap-page-count').boundingBox();
    expect(box).toMatchObject({ width: expected, height });
  }
});

test('holding a page pauses it, and letting go stays on it', async ({ page, api, data }) => {
  api.on({ getRecap: () => ({ json: fullRecap({ pages: ['cover', 'count', 'hours', 'poster'] }) }) });
  await page.goto(`/recaps/${newRecap(data).id}`);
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

test('saves the last page as a picture', async ({ page, api, data }) => {
  api.on({ getRecap: () => ({ json: fullRecap({ pages: ['poster'] }) }) });
  await page.goto(`/recaps/${newRecap(data).id}`);

  // the mock matches every download to an API operation, and this picture is made in the browser
  page.removeAllListeners('download');
  const download = page.waitForEvent('download');
  await page.getByRole('button', { name: 'recap_save_poster' }).click();
  const picture = await download;
  expect(picture.suggestedFilename()).toBe('recap-2025.jpg');
});

test('leaves out a page a newer server knows and this player does not', async ({ page, api, data }) => {
  api.on({ getRecap: () => ({ json: fullRecap({ pages: ['cover', 'from_the_future', 'poster'] }) }) });
  await page.goto(`/recaps/${newRecap(data).id}`);

  await page.getByRole('button', { name: 'next' }).click();
  await expect(page.getByTestId('recap-page-poster')).toBeVisible();
});
