import { Route } from '#lib/route.ts';
import type { MockData } from '#test/common/data.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import { AssetVisibility, MemoryType } from '@immich/sdk';
import { devices } from '@playwright/test';

// Now and then two or three photos of a memory share a slide: they come together, and one step leads past them.

/** Three photos that come one at a time, three that share a slide in a wide window, and one more. */
const addTrip = (data: MockData) => {
  const portrait = { width: 3000, height: 4000 };
  const landscape = { width: 4000, height: 3000 };
  const assets = [landscape, landscape, landscape, portrait, landscape, landscape, landscape].map((size, index) =>
    factory.asset({ localDateTime: `2024-06-0${index + 1}T10:00:00.000Z`, ...size }),
  );
  for (const asset of assets) {
    data.addAssets(asset);
  }
  const memory = factory.memory({
    type: MemoryType.Rule,
    data: { ruleId: 'recent_trip', context: { placeLabel: 'Iceland' } },
    assets,
  });
  data.addMemories(memory);
  return memory;
};

test.beforeEach(async ({ page }) => {
  await page.setViewportSize({ width: 1400, height: 900 });
});

// the tests of a worker share their page
test.afterEach(async ({ page }) => {
  await page.setViewportSize(devices['Desktop Chrome'].viewport);
});

test('a collage is one slide: one step leads to it and one past it, either way', async ({ page, data, app }) => {
  const { id, assets } = addTrip(data);
  await page.goto(Route.viewMemory({ id, assetId: assets[0].id }));
  await expect(app.memory.progressSteps).toHaveCount(5);
  await app.memory.root.getByRole('button', { name: 'pause_memories' }).click();
  const collage = page.getByTestId('memory-collage');

  for (const index of [1, 2]) {
    await page.keyboard.press('ArrowRight');
    await expect(page).toHaveURL(new RegExp(assets[index].id));
    await expect(collage).toHaveCount(0);
  }
  await page.keyboard.press('ArrowRight');
  await expect(collage.getByRole('img')).toHaveCount(3);
  for (const asset of assets.slice(3, 6)) {
    await expect(collage.locator(`img[src*="${asset.id}"]`)).toBeVisible();
  }
  await page.keyboard.press('ArrowRight');
  await expect(page).toHaveURL(new RegExp(assets[6].id));
  await expect(collage).toHaveCount(0);
  await page.keyboard.press('ArrowLeft');
  await expect(collage.getByRole('img')).toHaveCount(3);
  await page.keyboard.press('ArrowLeft');
  await expect(page).toHaveURL(new RegExp(assets[2].id));
});

test('a link to any of its photos opens the collage, and it goes on by itself', async ({ page, data }) => {
  const { id, assets } = addTrip(data);
  await page.goto(Route.viewMemory({ id, assetId: assets[4].id }));
  await expect(page.getByTestId('memory-collage').getByRole('img')).toHaveCount(3);
  await expect(page).toHaveURL(new RegExp(assets[6].id), { timeout: 15_000 });
});

test('pointing at a photo shows its own buttons, and they are about that photo', async ({ page, data, api }) => {
  const { id, assets } = addTrip(data);
  await page.goto(Route.viewMemory({ id, assetId: assets[3].id }));
  const collage = page.getByTestId('memory-collage');
  const buttons = collage.getByTestId('collage-photo-buttons');
  await expect(collage.getByRole('img')).toHaveCount(3);
  await page.getByRole('button', { name: 'pause_memories' }).click();

  await collage.getByRole('img').nth(1).hover();
  await expect(buttons.nth(1)).toHaveCSS('opacity', '1');
  await expect(buttons.nth(0)).toHaveCSS('opacity', '0');
  await expect(buttons.nth(1).getByRole('link', { name: 'view_in_timeline' })).toHaveAttribute(
    'href',
    new RegExp(assets[4].id),
  );
  // none of them is "the" photo, so what is about one of them is on it alone
  await expect(page.getByTestId('memory-viewer').getByRole('link', { name: 'view_in_timeline' })).toHaveCount(3);
  await expect(page.getByTestId('memory-viewer').getByRole('button', { name: 'menu' })).toHaveCount(3);

  await buttons.nth(1).getByRole('button', { name: 'to_favorite' }).click();
  await expect(buttons.nth(1).getByRole('button', { name: 'unfavorite' })).toBeVisible();
  expect(api.updateAssetFavorites).toHaveBeenCalledWith({ body: { ids: [assets[4].id], isFavorite: true } });
});

test('a photo is taken out of the memory from the collage, also the one the link names', async ({
  page,
  data,
  api,
}) => {
  const { id, assets } = addTrip(data);
  await page.goto(Route.viewMemory({ id, assetId: assets[3].id }));
  const collage = page.getByTestId('memory-collage');
  await expect(collage.getByRole('img')).toHaveCount(3);
  await page.getByRole('button', { name: 'pause_memories' }).click();

  await collage.getByRole('img').nth(0).hover();
  await collage.getByRole('button', { name: 'menu' }).nth(0).click();
  await collage.getByRole('menuitem', { name: 'remove_photo_from_memory', exact: true }).nth(0).click();

  await expect(page).toHaveURL(new RegExp(assets[4].id));
  await expect(page.getByTestId('memory-viewer').locator(`img[src*="${assets[3].id}"]`)).toHaveCount(0);
  expect(api.removeMemoryAssets).toHaveBeenCalledWith({ params: { id }, body: { ids: [assets[3].id] } });
  expect(data.getMemory(id)!.assets.map((asset) => asset.id)).not.toContain(assets[3].id);
});

test('the others stay together when the one between them is taken out', async ({ page, data, api }) => {
  const { id, assets } = addTrip(data);
  await page.goto(Route.viewMemory({ id, assetId: assets[3].id }));
  const collage = page.getByTestId('memory-collage');
  await expect(collage.getByRole('img')).toHaveCount(3);
  await page.getByRole('button', { name: 'pause_memories' }).click();

  await collage.getByRole('img').nth(1).hover();
  await collage.getByRole('button', { name: 'menu' }).nth(1).click();
  await collage.getByRole('menuitem', { name: 'remove_photo_from_memory', exact: true }).nth(1).click();

  // the slide begins where it did, with another photo on it
  for (const asset of [assets[3], assets[5], assets[6]]) {
    await expect(collage.locator(`img[src*="${asset.id}"]`)).toBeVisible();
  }
  await expect(collage.getByRole('img')).toHaveCount(3);
  expect(api.removeMemoryAssets).toHaveBeenCalledWith({ params: { id }, body: { ids: [assets[4].id] } });
});

test('a photo that is archived from the grid below leaves its collage', async ({ page, data, api, app }) => {
  const { id, assets } = addTrip(data);
  await page.goto(Route.viewMemory({ id, assetId: assets[3].id }));
  const collage = page.getByTestId('memory-collage');
  await expect(collage.getByRole('img')).toHaveCount(3);
  await page.getByRole('button', { name: 'pause_memories' }).click();

  await app.memory.gallery.open(assets[4]);
  await app.viewer.archive();
  await app.viewer.waitForAsset(assets[5]);
  expect(api.updateAsset).toHaveBeenCalledWith({
    params: { id: assets[4].id },
    body: { visibility: AssetVisibility.Archive },
  });
  await app.viewer.backButton.click();
  await expect(app.memory.gallery.thumbnail(assets[4])).toHaveCount(0);

  // the next photo takes its place, and nothing is seen that is gone
  await expect(page.getByTestId('memory-viewer').locator(`img[src*="${assets[4].id}"]`)).toHaveCount(0);
  await expect(app.memory.progressSteps).toHaveCount(4);
  for (const asset of [assets[3], assets[5], assets[6]]) {
    await expect(collage.locator(`img[src*="${asset.id}"]`)).toBeAttached();
  }
});

test('a narrow window puts other photos together, and with collages off none are', async ({ page, data, app }) => {
  const { id, assets } = addTrip(data);
  await page.goto(Route.viewMemory({ id, assetId: assets[4].id }));
  await expect(page.getByTestId('memory-collage').getByRole('img')).toHaveCount(3);

  await page.evaluate(() => localStorage.setItem('memory-collages', 'false'));
  await page.reload();
  await expect(app.memory.progressSteps).toHaveCount(7);
  await expect(app.memory.root.locator(`.main-view img[src*="${assets[4].id}"]`)).toBeVisible();
  await expect(page.getByTestId('memory-collage')).toHaveCount(0);
  await page.evaluate(() => localStorage.removeItem('memory-collages'));

  await page.setViewportSize({ width: 500, height: 1000 });
  await page.reload();
  await expect(page.getByTestId('memory-collage').getByRole('img')).toHaveCount(2);
});
