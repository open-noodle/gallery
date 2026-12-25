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

test('gives the photos a look', async ({ page, data }) => {
  const assets = addPhotos(data, 3);
  await page.goto(`/create/collage?count=3&ids=${assets.map(({ id }) => id).join(',')}`);
  await expect.poll(() => colorsOf(page)).toBeGreaterThan(4);
  /** Whether the middle of each frame is gray. */
  const areGray = () =>
    page.getByTestId('collage').evaluate((element) => {
      const canvas = element as HTMLCanvasElement;
      const page = canvas.getBoundingClientRect();
      return [...canvas.parentElement!.querySelectorAll('button[aria-label="collage_photo_number"]')].map((frame) => {
        const { x, y, width, height } = frame.getBoundingClientRect();
        const scale = canvas.width / page.width;
        const { data } = canvas
          .getContext('2d')!
          .getImageData((x - page.x + width / 4) * scale, (y - page.y + height / 4) * scale, width / 2, height / 2);
        for (let i = 0; i < data.length; i += 4) {
          if (Math.max(data[i], data[i + 1], data[i + 2]) - Math.min(data[i], data[i + 1], data[i + 2]) > 2) {
            return false;
          }
        }
        return true;
      });
    });
  expect(await areGray()).toEqual([false, false, false]);

  await page.getByRole('button', { name: 'editor_looks' }).click();
  await page.getByRole('button', { name: 'editor_look_mono' }).click();
  await expect.poll(areGray).toEqual([true, true, true]);
  await expect(page.getByLabel('editor_strength')).toHaveValue('100');

  await frames(page).nth(1).click();
  await expect(page.getByText('collage_look_one')).toBeVisible();
  await page.getByRole('button', { name: 'editor_look_original' }).click();
  await expect.poll(areGray).toEqual([true, false, true]);
  await page.getByRole('button', { name: 'all_photos' }).click();
  await expect(page.getByRole('button', { name: 'editor_look_mono' })).toHaveAttribute('aria-pressed', 'true');
});

test('draws on the collage, adds a sticker and saves both', async ({ page, data, api }) => {
  const assets = addPhotos(data, 3);
  api.on({
    uploadAsset: () => ({ status: 201, json: { id: assets[0].id, status: AssetMediaStatus.Created } }),
  });
  await page.goto(`/create/collage?count=3&ids=${assets.map(({ id }) => id).join(',')}`);
  await expect.poll(() => colorsOf(page)).toBeGreaterThan(4);
  // Keeps the picture that is saved, to look at it afterwards.
  await page.evaluate(() => {
    const { toBlob } = HTMLCanvasElement.prototype;
    Object.defineProperty(HTMLCanvasElement.prototype, 'toBlob', {
      value(this: HTMLCanvasElement, ...args: Parameters<typeof toBlob>) {
        Object.assign(globalThis, { saved: this });

        toBlob.apply(this, args);
      },
    });
  });
  /** The color that was saved at a place, given in parts of the page. */
  const savedAt = (x: number, y: number) =>
    page.evaluate(
      ([x, y]) => {
        const { saved } = globalThis as unknown as { saved: HTMLCanvasElement };
        return [...saved.getContext('2d')!.getImageData(x * saved.width, y * saved.height, 1, 1).data].slice(0, 3);
      },
      [x, y],
    );

  await page.getByRole('button', { name: 'editor_markup', exact: true }).click();
  await expect(page.getByTestId('collage-strip')).toBeHidden();
  await expect(page.getByRole('button', { name: 'editor_markup_magnifier' })).toBeHidden();
  await page.getByRole('slider', { name: 'editor_markup_thickness' }).fill('40');
  const box = (await page.getByTestId('markup-pad').boundingBox())!;
  await page.mouse.move(box.x + box.width * 0.1, box.y + box.height * 0.2);
  await page.mouse.down();
  await page.mouse.move(box.x + box.width * 0.9, box.y + box.height * 0.2, { steps: 8 });
  await page.mouse.up();
  await expect(page.getByRole('button', { name: 'undo' })).toBeEnabled();

  await page.getByRole('button', { name: 'editor_markup_sticker' }).click();
  await page.getByRole('searchbox', { name: 'editor_sticker_search' }).fill('party popper');
  await page.getByRole('button', { name: 'party popper' }).click();
  await expect(page.getByTestId('stickers')).toBeHidden();
  const sticker = (await page.getByTestId('markup-selection').boundingBox())!;
  expect(sticker.x + sticker.width / 2).toBeCloseTo(box.x + box.width / 2, -1);
  // An emoji has no words, font or color to change.
  await expect(page.getByRole('textbox', { name: 'editor_markup_text' })).toBeHidden();
  await expect(page.getByRole('button', { name: 'editor_markup_red' })).toBeHidden();

  // Its corner makes it larger.
  const handle = (await page.getByTestId('markup-handle').boundingBox())!;
  await page.mouse.move(handle.x + handle.width / 2, handle.y + handle.height / 2);
  await page.mouse.down();
  await page.mouse.move(handle.x + 40, handle.y + 40, { steps: 4 });
  await page.mouse.up();
  await expect
    .poll(async () => (await page.getByTestId('markup-selection').boundingBox())!.width)
    .toBeGreaterThan(sticker.width * 1.2);

  await page.getByRole('button', { name: 'save', exact: true }).click();
  await expect(page.getByRole('link', { name: 'collage_view' })).toBeVisible();
  expect(api.uploadAsset).toHaveBeenCalled();
  expect(await savedAt(0.5, 0.2)).toEqual([229, 56, 59]);

  // Taking a step back makes it a collage that is not saved yet.
  await page.getByRole('button', { name: 'undo' }).click();
  await expect(page.getByRole('link', { name: 'collage_view' })).toBeHidden();

  // The last sticker comes first the next time.
  await page.getByRole('button', { name: 'editor_markup_sticker' }).click();
  await expect(page.getByTestId('sticker-grid').getByRole('button')).toHaveText(['🎉']);

  await page.getByRole('button', { name: 'collage_design' }).click();
  await expect(page.getByTestId('collage-strip')).toBeVisible();
  await expect(page.getByTestId('markup-pad')).toBeHidden();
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
