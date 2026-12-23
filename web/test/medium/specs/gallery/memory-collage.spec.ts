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
