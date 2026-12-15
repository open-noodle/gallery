import { Route } from '#lib/route.ts';
import type { MockData } from '#test/common/data.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import { DateTime } from 'luxon';

// Explore and the Memories page used to load every memory with every photo in one response
// (1,196 memories, 12 MB on a real library), because applying the memory preferences dropped
// the page size. Explore asks for its 12, the Memories page and the viewer load page by page.

const addMemories = (data: MockData, count: number) => {
  const memories = Array.from({ length: count }, (_, index) => {
    const asset = factory.asset();
    data.addAssets(asset);
    return factory.memory({
      assets: [asset],
      memoryAt: DateTime.utc(2025, 12, 1)
        .minus({ days: index + 1 })
        .toISO()!,
    });
  });
  data.addMemories(memories);
  return data.memoryList({ size: count });
};

// The page size of every list request; a lookup of one memory by id is not a list.
const sizes = (calls: Array<{ params?: { id?: string; size?: number } }>) =>
  calls.filter(({ params }) => params?.id === undefined).map(({ params }) => params?.size);

test('Explore asks for its first 12 memories, not all of them', async ({ page, data, api }) => {
  addMemories(data, 20);

  await page.goto(Route.explore());

  await expect(page.getByTestId('memory-card').first()).toBeVisible();
  await expect(page.getByTestId('memory-card')).toHaveCount(12);
  expect(sizes(api.searchMemories.calls)).toEqual([12]);
});

test('the Memories page loads the next page as it scrolls', async ({ page, data, api }) => {
  addMemories(data, 60);

  await page.goto(Route.memories());

  const cards = page.getByTestId('memory-card');
  await expect(cards).toHaveCount(48);
  await expect(page.getByText('(60)')).toBeVisible();

  await cards.last().scrollIntoViewIfNeeded();
  await expect(cards).toHaveCount(60);
  expect(api.searchMemories).toHaveBeenCalledWith({ params: expect.objectContaining({ size: 48, page: 2 }) });
  expect(sizes(api.searchMemories.calls).every((size) => size === 48)).toBe(true);
});

test('the viewer continues past the last loaded memory', async ({ page, data }) => {
  const memories = addMemories(data, 50);
  const lastOfFirstPage = memories[47];
  const firstOfSecondPage = memories[48];

  await page.goto(Route.viewMemory({ id: lastOfFirstPage.id, assetId: lastOfFirstPage.assets[0].id }));

  const next = page.getByTestId('memory-viewer').getByRole('link', { name: 'next_memory', exact: true });
  await expect(next).toBeVisible();
  await next.click();

  await expect(page).toHaveURL(new RegExp(`/memories/${firstOfSecondPage.id}`));
});

test('a link to a memory beyond the loaded pages opens it without loading every memory', async ({
  page,
  data,
  api,
}) => {
  const memories = addMemories(data, 120);
  const old = memories[110];

  await page.goto(Route.viewMemory({ id: old.id, assetId: old.assets[0].id }));

  await expect(page.getByTestId('memory-viewer')).toBeVisible();
  await expect(page).toHaveURL(new RegExp(`/memories/${old.id}`));
  expect(sizes(api.searchMemories.calls).filter((size) => size === undefined || size > 48)).toEqual([]);

  // It sits among its real neighbours, not after the last memory loaded so far: the pages up to it
  // are loaded, rather than only guessing its place.
  const viewer = page.getByTestId('memory-viewer');
  await expect(viewer.getByRole('link', { name: 'previous_memory', exact: true })).toHaveAttribute(
    'href',
    new RegExp(memories[109].id),
  );
  await expect(viewer.locator(`a[href^="/memories/${memories[111].id}"]`).first()).toBeVisible();
});
