import type { MockData } from '#test/common/data.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import { servePhotosFromStorage } from '#test/medium/gallery/storage-host.ts';
import { AssetMediaStatus, DescribePartKind } from '@immich/sdk';
import type { Page } from '@playwright/test';

// Create: a sentence or a selection becomes a collage, which is saved as a new photo.

const addPhotos = (data: MockData, count: number) => {
  const assets = Array.from({ length: count }, (_, index) =>
    factory.asset({ width: index % 2 ? 4000 : 3000, height: index % 2 ? 3000 : 4000 }),
  );
  data.addAssets(assets);
  return assets;
};

/** How many different colors the collage shows: 1 is an empty page. */
const colorsOf = (page: Page) =>
  page.getByTestId('collage').evaluate((element) => {
    const canvas = element as HTMLCanvasElement;
    const { data } = canvas.getContext('2d')!.getImageData(0, 0, canvas.width, canvas.height);
    const colors = new Set<number>();
    for (let index = 0; index < data.length; index += 4 * 97) {
      colors.add((data[index] << 16) | (data[index + 1] << 8) | data[index + 2]);
    }
    return colors.size;
  });

const frames = (page: Page) => page.getByRole('button', { name: 'collage_photo_number' });

test('makes a collage from a sentence and saves it', async ({ page, data, api }) => {
  const assets = addPhotos(data, 8);
  api.on({
    describePhotos: () => ({
      json: {
        title: 'Ben, summer 2026',
        parts: [
          { kind: DescribePartKind.Person, text: 'Ben', label: 'Ben', isUsed: true },
          { kind: DescribePartKind.Time, text: 'last summer', label: 'Summer 2026', isUsed: true },
          { kind: DescribePartKind.Search, text: 'beach', label: 'beach', isUsed: false },
        ],
        assets,
      },
    }),
    uploadAsset: () => ({ status: 201, json: { id: assets[0].id, status: AssetMediaStatus.Created } }),
  });
  await page.goto('/create');
  await page.getByRole('textbox', { name: 'create_describe' }).fill('Ben at the beach last summer');
  await page.getByRole('button', { name: 'create_describe_find' }).click();

  await expect(page.getByTestId('describe-parts').getByRole('listitem')).toHaveText([
    'Ben',
    'Summer 2026',
    'create_describe_unused',
  ]);
  await expect(page.getByTestId('describe-photos').getByRole('presentation')).toHaveCount(8);
  await page.getByRole('button', { name: 'create_collage' }).click();

  await expect(page).toHaveURL(/\/create\/collage\?ids=/);
  await expect(frames(page)).toHaveCount(4);
  await expect(page.getByRole('textbox', { name: 'collage_title' })).toHaveValue('Ben, summer 2026');
  await expect.poll(() => colorsOf(page)).toBeGreaterThan(4);

  await page.getByRole('button', { name: 'save', exact: true }).click();
  await expect(page.getByRole('link', { name: 'collage_view' })).toBeVisible();
  expect(api.uploadAsset).toHaveBeenCalled();

  // The sentence and its photos are still there on the way back.
  await page.goBack();
  await expect(page.getByRole('textbox', { name: 'create_describe' })).toHaveValue('Ben at the beach last summer');
  await expect(page.getByTestId('describe-parts')).toBeVisible();
});

test('asks which person is meant', async ({ page, api }) => {
  const asked: string[] = [];
  api.on({
    describePhotos: ({ body }) => {
      asked.push(body.text);
      const isClear = body.text.includes('Birch');
      return {
        json: {
          title: '',
          parts: [
            {
              kind: DescribePartKind.Person,
              text: isClear ? 'Max Birch' : 'Max',
              label: isClear ? 'Max Birch' : 'Max',
              isUsed: isClear,
              ...(!isClear && { options: ['Max Alder', 'Max Birch'] }),
            },
          ],
          assets: [],
        },
      };
    },
  });
  await page.goto('/create?describe=Max+in+Paris');
  await page.getByRole('button', { name: 'Max Birch' }).click();

  await expect(page.getByText('create_describe_which')).toBeHidden();
  await expect(page.getByText('create_describe_nothing')).toBeVisible();
  expect(asked).toEqual(['Max in Paris', 'Max Birch in Paris']);
});

test('saves a collage of photos that a storage host serves', async ({ page, data, api }) => {
  await using storage = await servePhotosFromStorage(page);
  const assets = addPhotos(data, 3);
  api.on({
    uploadAsset: () => ({ status: 201, json: { id: assets[0].id, status: AssetMediaStatus.Created } }),
  });
  await page.goto(`/create/collage?count=3&ids=${assets.map(({ id }) => id).join(',')}`);
  await expect.poll(() => colorsOf(page)).toBeGreaterThan(4);

  await page.getByRole('button', { name: 'save', exact: true }).click();

  await expect(page.getByRole('link', { name: 'collage_view' })).toBeVisible();
  expect(api.uploadAsset).toHaveBeenCalled();
  expect(storage.requests.some(({ hasOrigin }) => hasOrigin)).toBe(true);
});

test('offers a name once when two people share it', async ({ page, api }) => {
  api.on({
    describePhotos: () => ({
      json: {
        title: '',
        parts: [
          {
            kind: DescribePartKind.Person,
            text: 'Lena',
            label: 'Lena',
            isUsed: false,
            options: ['Lena Meyer', 'Lena Meyer', 'Lena Schmidt'],
          },
        ],
        assets: [],
      },
    }),
  });
  await page.goto('/create?describe=Lena');

  await expect(page.getByRole('button', { name: /^Lena/ })).toHaveText(['Lena Meyer', 'Lena Schmidt']);
  await expect(page.getByRole('button', { name: 'create_describe_find' })).toBeEnabled();
});

test('changes the layout, moves, replaces and removes photos', async ({ page, data }) => {
  const assets = addPhotos(data, 7);
  await page.goto(`/create/collage?count=4&ids=${assets.map(({ id }) => id).join(',')}`);
  const strip = page.getByTestId('collage-strip').getByRole('button');
  await expect(strip).toHaveCount(7);
  await expect(frames(page)).toHaveCount(4);
  await expect.poll(() => colorsOf(page)).toBeGreaterThan(4);

  await strip.nth(6).click();
  await expect(frames(page)).toHaveCount(5);

  await frames(page).first().click();
  await expect(frames(page).first()).toHaveAttribute('aria-pressed', 'true');
  await expect(page.getByLabel('collage_zoom')).toHaveValue('1');
  await page.getByRole('button', { name: 'remove' }).click();
  await expect(frames(page)).toHaveCount(4);

  // Dragging selects the photo and moves it, and letting go does not deselect it again.
  const before = await page.getByTestId('collage').evaluate((canvas) => (canvas as HTMLCanvasElement).toDataURL());
  const box = (await frames(page).nth(1).boundingBox())!;
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
  await page.mouse.down();
  await page.mouse.move(box.x + box.width / 2 + 60, box.y + box.height / 2 + 60, { steps: 5 });
  await page.mouse.up();
  await expect(frames(page).nth(1)).toHaveAttribute('aria-pressed', 'true');
  await page.getByLabel('collage_zoom').fill('2');
  await expect
    .poll(() => page.getByTestId('collage').evaluate((canvas) => (canvas as HTMLCanvasElement).toDataURL()))
    .not.toBe(before);

  for (const layout of await page.getByRole('group', { name: 'collage_layout' }).getByRole('button').all()) {
    await layout.click();
    await expect(layout).toHaveAttribute('aria-pressed', 'true');
    await expect(frames(page)).toHaveCount(4);
  }
});

test('starts from the photos selected on the Photos page', async ({ page, data, app }) => {
  const [first, second] = data.addTimeline({ years: 1 });
  await page.goto('/photos');
  await app.timeline.select(first);
  await app.timeline.select(second);
  await page.getByLabel('menu', { exact: true }).click();
  await page.getByRole('menuitem', { name: 'create_collage' }).click();

  await expect(page).toHaveURL(new RegExp(String.raw`/create/collage\?ids=.*${second.id}`));
  await expect(frames(page)).toHaveCount(2);
});

test('says what is missing when there are too few photos', async ({ page, data }) => {
  const [only] = addPhotos(data, 1);
  await page.goto(`/create/collage?ids=${only.id}`);

  await expect(page.getByText('collage_too_few')).toBeVisible();
  await expect(page.getByRole('button', { name: 'save', exact: true })).toBeHidden();
});
