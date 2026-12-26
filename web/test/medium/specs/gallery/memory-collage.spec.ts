import { Route } from '#lib/route.ts';
import type { MockData } from '#test/common/data.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import { MemoryType } from '@immich/sdk';

// The collage player: photos join a page one after another, and the current one stays the photo that everything else is about.

/** A trip: a cover, three photos that share a page, and two of one moment. */
const addTrip = (data: MockData) => {
  const at = ['T10:00:00', 'T11:00:00', 'T12:00:00', 'T13:00:00', 'T15:00:00', 'T15:00:04'];
  const assets = at.map((time, index) =>
    factory.asset({
      localDateTime: `2024-06-01${time}.000Z`,
      width: index % 2 ? 4000 : 3000,
      height: index % 2 ? 3000 : 4000,
      ...(index > 3 && { width: 4000, height: 3000 }),
    }),
  );
  for (const asset of assets) {
    data.addAssets(asset);
  }
  const memory = factory.memory({
    type: MemoryType.Rule,
    data: { ruleId: 'recent_trip', context: { placeLabel: 'Iceland' } },
    assets,
  });
  data.addMemories([memory]);
  return memory;
};

test('photos share pages, and the arrows still go photo by photo', async ({ page, data }) => {
  const { id, assets } = addTrip(data);
  await page.goto(Route.viewMemory({ id, assetId: assets[0].id }));
  const viewer = page.getByTestId('memory-viewer');
  await viewer.getByRole('button', { name: 'pause_memories' }).click();
  const collage = page.getByTestId('memory-collage').last();

  await expect(collage).toHaveAttribute('data-kind', 'single');
  const kinds = ['collage', 'collage', 'collage', 'pile', 'pile'];
  const arrived = [1, 2, 3, 1, 2];
  for (const [index, kind] of kinds.entries()) {
    await page.keyboard.press('ArrowRight');
    await expect(page).toHaveURL(new RegExp(assets[index + 1].id));
    await expect(collage).toHaveAttribute('data-kind', kind);
    await expect(collage.locator('.arrived')).toHaveCount(arrived[index]);
    await expect(collage.locator('.current')).toHaveCount(1);
  }
  await page.keyboard.press('ArrowLeft');
  await expect(collage.locator('.arrived')).toHaveCount(1);
});

test('a photo that is taken out of the memory leaves its page, and so does the next', async ({ page, data, api }) => {
  const { id, assets } = addTrip(data);
  await page.goto(Route.viewMemory({ id, assetId: assets[2].id }));
  const viewer = page.getByTestId('memory-viewer');
  await viewer.getByRole('button', { name: 'pause_memories' }).click();
  const current = page.getByTestId('memory-collage').last().locator('.current img');
  await expect(current).toHaveAttribute('src', new RegExp(assets[2].id));

  for (const [removed, next] of [
    [assets[2], assets[3]],
    [assets[3], assets[4]],
  ]) {
    await page.getByRole('button', { name: 'menu' }).click();
    await page.getByRole('menuitem', { name: 'remove_photo_from_memory', exact: true }).click();
    await expect(page).toHaveURL(new RegExp(next.id));
    await expect(current).toHaveAttribute('src', new RegExp(next.id));
    await expect(page.getByTestId('memory-collage').locator(`img[src*="${removed.id}"]`)).toHaveCount(0);
    expect(api.removeMemoryAssets).toHaveBeenCalledWith({ params: { id }, body: { ids: [removed.id] } });
  }
  expect(data.getMemory(id)!.assets.map((asset) => asset.id)).toEqual([0, 1, 4, 5].map((index) => assets[index].id));
});

test('with the collage off, photos come one at a time', async ({ page, data }) => {
  const { id, assets } = addTrip(data);
  await page.goto(Route.viewMemory({ id, assetId: assets[0].id }));
  await page.evaluate(() => localStorage.setItem('memory-collages', 'false'));
  await page.goto(Route.viewMemory({ id, assetId: assets[0].id }));
  await page.getByTestId('memory-viewer').getByRole('button', { name: 'pause_memories' }).click();
  const collage = page.getByTestId('memory-collage').last();
  for (const asset of assets.slice(1)) {
    await page.keyboard.press('ArrowRight');
    await expect(collage.locator('img')).toHaveCount(1);
    await expect(collage.locator('.current img')).toHaveAttribute('src', new RegExp(asset.id));
    await expect(collage).toHaveAttribute('data-kind', 'single');
  }
  // the tests of a worker share their page
  await page.evaluate(() => localStorage.removeItem('memory-collages'));
});

test('choosing music leaves a paused memory paused, and a playing one goes on', async ({ page, data }) => {
  const { id, assets } = addTrip(data);
  await page.setViewportSize({ width: 1400, height: 800 });
  await page.goto(Route.viewMemory({ id, assetId: assets[0].id }));
  const viewer = page.getByTestId('memory-viewer');
  const pause = viewer.getByRole('button', { name: 'pause_memories' });
  const play = viewer.getByRole('button', { name: 'play_memories' });
  const sheet = page.getByTestId('recap-music');
  await expect(page.getByTestId('memory-collage').last().locator('.arrived')).toHaveCount(1);

  await viewer.getByRole('button', { name: 'recap_music' }).click();
  await expect(play).toBeVisible();
  // the whole page is darkened, so a click beside the list closes it
  await page.mouse.click(40, 400);
  await expect(sheet).toBeHidden();
  await expect(pause).toBeVisible();

  await pause.click();
  await viewer.getByRole('button', { name: 'recap_music' }).click();
  await expect(sheet).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(sheet).toBeHidden();
  await expect(play).toBeVisible();
});

test('goes on by itself, through a page and to the next', async ({ page, data }) => {
  const { id, assets } = addTrip(data);
  await page.goto(Route.viewMemory({ id, assetId: assets[1].id }));

  await expect(page).toHaveURL(new RegExp(assets[4].id), { timeout: 25_000 });
  await expect(page.getByTestId('memory-collage').last()).toHaveAttribute('data-kind', 'pile');
});

test('the music is picked for the memory until another is chosen, and that is kept', async ({ page, data }) => {
  const { id, assets } = addTrip(data);
  await page.goto(Route.viewMemory({ id, assetId: assets[0].id }));
  const music = page.getByRole('button', { name: 'recap_music' });
  await music.click();
  const sheet = page.getByTestId('recap-music');

  await expect(sheet.getByRole('radio', { name: /memory_music_picked.*recap_music_daylight/ })).toBeChecked();
  await sheet.getByText('recap_music_none', { exact: true }).click();
  await expect(sheet.getByRole('radio', { name: /recap_music_none/ })).toBeChecked();
  await page.keyboard.press('Escape');
  await expect(sheet).toBeHidden();

  await page.reload();
  await music.click();
  await expect(sheet.getByRole('radio', { name: /recap_music_none/ })).toBeChecked();
});
