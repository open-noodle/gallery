import type { MockData } from '#test/common/data.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import type { Locator, Page } from '@playwright/test';

// What can be changed on a collage: its title, the lines between the photos, the layout and the colors.

const open = async (page: Page, data: MockData, count: number, title = '') => {
  const assets = Array.from({ length: count }, () => factory.asset({ width: 3000, height: 4000 }));
  data.addAssets(assets);
  const ids = assets.map(({ id }) => id).join(',');
  await page.goto(`/create/collage?count=${count}&ids=${ids}&title=${encodeURIComponent(title)}`);
  await expect(page.getByRole('button', { name: 'collage_photo_number' })).toHaveCount(count);
};

const titleOnPage = (page: Page) => page.getByRole('button', { name: 'collage_move_title' });
const lines = (page: Page) => page.getByRole('slider', { name: 'collage_move_line' });
const layout = (page: Page, index: number) =>
  page.getByRole('group', { name: 'collage_layout' }).getByRole('button').nth(index);

const boxOf = async (locator: Locator) => {
  const box = await locator.boundingBox();
  return box!;
};

/** Where something is on the collage: the page can scroll under a click. */
const placeOf = async (page: Page, locator: Locator) => {
  const [collage, box] = [await boxOf(page.getByTestId('collage')), await boxOf(locator)];
  return { ...box, x: box.x - collage.x, y: box.y - collage.y };
};

const dragBy = async (page: Page, locator: Locator, x: number, y: number) => {
  const box = await boxOf(locator);
  const from = { x: box.x + box.width / 2, y: box.y + box.height / 2 };
  await page.mouse.move(from.x, from.y);
  await page.mouse.down();
  await page.mouse.move(from.x + x / 2, from.y + y / 2);
  await page.mouse.move(from.x + x, from.y + y);
  await page.mouse.up();
};

/** Color of the page's corner, where nothing but the background is drawn. */
const cornerColor = (page: Page) =>
  page.getByTestId('collage').evaluate((element) => {
    const { data } = (element as HTMLCanvasElement).getContext('2d')!.getImageData(1, 1, 1, 1);
    return [...data.slice(0, 3)];
  });

test('the title goes where it is dragged, and photos take the room it leaves', async ({ page, data }) => {
  await open(page, data, 2, 'Good days');
  const collage = await boxOf(page.getByTestId('collage'));
  const photo = page.getByRole('button', { name: 'collage_photo_number' }).last();
  const before = await placeOf(page, photo);
  const title = await placeOf(page, titleOnPage(page));
  expect(title.y).toBeGreaterThan(before.y + before.height);

  await dragBy(page, titleOnPage(page), 0, -collage.height * 0.4);

  await expect(page.getByRole('button', { name: 'collage_title_free' })).toHaveAttribute('aria-pressed', 'true');
  const moved = await placeOf(page, titleOnPage(page));
  expect(moved.y).toBeCloseTo(title.y - collage.height * 0.4, -1);
  const grown = await placeOf(page, photo);
  expect(grown.height).toBeGreaterThan(before.height + 20);

  // Keys move it too, and above the photos it has its own room again.
  await titleOnPage(page).press('ArrowDown');
  const lower = await placeOf(page, titleOnPage(page));
  expect(lower.y).toBeGreaterThan(moved.y + 5);
  await page.getByRole('button', { name: 'collage_title_above' }).click();
  await expect(async () => {
    const pushed = await placeOf(page, photo);
    expect(pushed.y).toBeGreaterThan(before.y + 20);
  }).toPass();
});

test('size and font change the title, and a tap on it goes to the text', async ({ page, data }) => {
  await open(page, data, 2, 'Good days');
  await page.getByRole('button', { name: 'collage_title_free' }).click();
  const before = await placeOf(page, titleOnPage(page));

  await page.getByRole('slider', { name: 'collage_title_size' }).fill('120');
  await expect(async () => {
    const larger = await placeOf(page, titleOnPage(page));
    expect(larger.height).toBeCloseTo(before.height * 2, 0);
  }).toPass();
  const plain = await placeOf(page, titleOnPage(page));
  await page.getByRole('button', { name: 'collage_font_typed' }).click();
  await expect(async () => {
    const typed = await placeOf(page, titleOnPage(page));
    expect(typed.width).not.toBeCloseTo(plain.width, 0);
  }).toPass();

  await titleOnPage(page).click();
  await expect(page.getByRole('textbox', { name: 'collage_title' })).toBeFocused();
  await page.getByRole('textbox', { name: 'collage_title' }).fill('');
  await expect(titleOnPage(page)).toHaveCount(0);
  await expect(page.getByRole('slider', { name: 'collage_title_size' })).toHaveCount(0);
});

test('pulling a line between photos changes their size', async ({ page, data }) => {
  await open(page, data, 2);
  const [first, second] = [0, 1].map((index) => page.getByRole('button', { name: 'collage_photo_number' }).nth(index));
  await expect(lines(page)).toHaveCount(1);
  const before = await placeOf(page, first);

  await dragBy(page, lines(page), 60, 0);

  const [wide, narrow] = [await placeOf(page, first), await placeOf(page, second)];
  expect(wide.width).toBeCloseTo(before.width + 60, -1);
  expect(narrow.width).toBeCloseTo(before.width - 60, -1);
  await lines(page).press('ArrowLeft');
  const back = await placeOf(page, first);
  expect(back.width).toBeLessThan(wide.width - 3);

  // A selected photo can be dragged up to its edge without catching the line.
  await first.click();
  await expect(lines(page)).toHaveCount(0);
});

test('a slanted photo is selected by its shape, not by the box around it', async ({ page, data }) => {
  await open(page, data, 3);
  await layout(page, 6).click();
  const photos = page.getByRole('button', { name: 'collage_photo_number' });
  await expect(lines(page)).toHaveCount(0);

  // The boxes of the first two overlap where the line between them leans.
  const [first, second] = [await boxOf(photos.nth(0)), await boxOf(photos.nth(1))];
  expect(second.y).toBeLessThan(first.y + first.height);
  const middle = (second.y + first.y + first.height) / 2;
  await page.mouse.click(first.x + 6, middle);
  const left = await photos.nth(0).getAttribute('aria-pressed');
  await page.getByRole('button', { name: 'close', exact: true }).click();
  await page.mouse.click(first.x + first.width - 6, middle);
  const right = await photos.nth(0).getAttribute('aria-pressed');

  expect(new Set([left, right])).toEqual(new Set(['false', 'true']));
});

test('any color can be the background', async ({ page, data }) => {
  await open(page, data, 2);

  await page.getByRole('group', { name: 'collage_background' }).getByLabel('collage_any_color').fill('#336699');

  await expect.poll(() => cornerColor(page)).toEqual([0x33, 0x66, 0x99]);
});

test('on a phone the collage stays in view above its controls', async ({ page, data }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await open(page, data, 4, 'Good days');
  await page.getByRole('button', { name: 'collage_title_free' }).click();
  const input = page.getByRole('textbox', { name: 'collage_title' });

  await titleOnPage(page).click();

  await expect(input).toBeFocused();
  await expect(async () => {
    const [collage, box] = [await boxOf(page.getByTestId('collage')), await boxOf(input)];
    expect(collage.y).toBeGreaterThan(60);
    expect(box.y).toBeGreaterThan(collage.y + collage.height);
  }).toPass();
});
