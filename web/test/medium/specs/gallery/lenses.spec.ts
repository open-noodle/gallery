import { Route } from '#lib/route.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import type { AssetMarkupDto, AssetResponseDto, MarkupMark } from '@immich/sdk';
import type { Page } from '@playwright/test';

// The Lenses tab of the photo editor, and uploaded stickers. How they are drawn is tested in
// src/lib/gallery/edit/lenses.gallery.svelte.spec.ts, and who may use a sticker in the server's medium tests.

const photo = `<svg xmlns="http://www.w3.org/2000/svg" width="400" height="300"><rect width="400" height="300" fill="#345"/></svg>`;
const sticker = '00000000-0000-4000-8000-000000000001';
// One red pixel.
const png = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFBQIAX8jx0gAAAABJRU5ErkJggg==',
  'base64',
);
const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });

test.describe('lenses', () => {
  let asset: AssetResponseDto;

  test.beforeEach(async ({ page, data, api }) => {
    asset = factory.asset({ width: 400, height: 300, localDateTime: '2026-06-01T17:07:00.000Z' });
    data.addAssets(asset);
    api.on({
      updateAssetMarkup: ({ body }) => ({ json: { marks: body.marks } }),
      getAssetMarkupFaces: () => ({
        json: { faces: [{ eyes: [0.3, 0.4, 0.4, 0.4] }, { eyes: [0.6, 0.4, 0.7, 0.4] }] },
      }),
    });
    await page.route(/\/api\/assets\/[^/]+\/thumbnail/, (route) =>
      route.fulfill({ contentType: 'image/svg+xml', body: photo }),
    );
    await page.route(/\/api\/stickers\/[^/]+$/, (route) =>
      route.request().method() === 'GET' ? route.fulfill({ contentType: 'image/png', body: png }) : route.fallback(),
    );
  });

  // The page is reused by the next test, which brings its own photos.
  test.afterEach(({ page }) => page.unrouteAll());

  const open = async (page: Page, app: Parameters<Parameters<typeof test>[2]>[0]['app'], tab = 'editor_lenses') => {
    await page.goto(Route.viewAsset({ id: asset.id }));
    await app.viewer.waitForAsset(asset);
    await app.viewer.editor.openButton.click();
    await button(page, tab).click();
    await expect(page.getByTestId('markup-pad')).toBeVisible();
  };

  test('puts one lens on every face, and saves it with pictures of it', async ({ page, api, app }) => {
    await open(page, app);
    await button(page, 'editor_lens_cat').click();
    await expect(button(page, 'editor_lens_cat')).toHaveAttribute('aria-pressed', 'true');
    await expect(page.getByTestId('markup-selection')).toBeHidden();
    await button(page, 'editor_lens_freckles').click();
    await page.getByRole('slider', { name: 'editor_strength' }).fill('60');
    await app.viewer.editor.saveButton.click();

    await expect.poll(() => api.updateAssetMarkup.calls).toHaveLength(1);
    const body = api.updateAssetMarkup.calls[0].body as AssetMarkupDto;
    expect(api.updateAssetMarkup).toHaveBeenCalledWith({ params: { id: asset.id }, body });
    expect(body.marks).toMatchObject([
      { kind: 'lens', lens: 'freckles', opacity: 60, points: [0.3, 0.4, 0.4, 0.4], bends: [] },
      { kind: 'lens', lens: 'freckles', opacity: 60, points: [0.6, 0.4, 0.7, 0.4], bends: [] },
    ]);
    expect(body.ink).toBeTruthy();
    expect(body.highlight).toBeTruthy();
  });

  test('says when the photo was taken, or something else', async ({ page, api, app }) => {
    await open(page, app);
    await button(page, 'editor_lens_time').click();
    const text = page.getByRole('textbox', { name: 'editor_markup_text', exact: true });
    await expect(text).toHaveValue(/0?5:07.PM/);
    await text.fill('Home');
    await page.keyboard.press('Enter');
    await app.viewer.editor.saveButton.click();
    await expect.poll(() => api.updateAssetMarkup.calls).toHaveLength(1);
    const body = api.updateAssetMarkup.calls[0].body as AssetMarkupDto;
    expect(api.updateAssetMarkup).toHaveBeenCalledWith({ params: { id: asset.id }, body });
    expect(body.marks.map(({ text }) => text)).toEqual(['Home', 'Home']);
  });

  test('tells the server what a lens bends', async ({ page, api, app }) => {
    await open(page, app);
    await button(page, 'editor_lens_big_eyes').click();
    await app.viewer.editor.saveButton.click();
    await expect.poll(() => api.updateAssetMarkup.calls).toHaveLength(1);
    const body = api.updateAssetMarkup.calls[0].body as AssetMarkupDto;
    expect(api.updateAssetMarkup).toHaveBeenCalledWith({ params: { id: asset.id }, body });
    expect(body.marks.map(({ bends }) => bends?.length)).toEqual([2, 2]);
  });

  test('without a face, waits in the middle to be pulled onto the eyes', async ({ page, api, app }) => {
    api.on({ getAssetMarkupFaces: () => ({ json: { faces: [] } }) });
    await open(page, app);
    await expect(page.getByRole('status').filter({ hasText: 'editor_lens_no_face' })).toBeVisible();
    await button(page, 'editor_lens_shades').click();
    await expect(page.getByTestId('markup-selection')).toBeVisible();

    // The left eye goes to the left.
    const box = (await page.getByTestId('markup-pad').boundingBox())!;
    const eye = Math.min(box.width, box.height) * 0.08;
    await page.mouse.move(box.x + box.width / 2 - eye, box.y + box.height / 2);
    await page.mouse.down();
    await page.mouse.move(box.x + box.width * 0.2, box.y + box.height * 0.5, { steps: 6 });
    await page.mouse.up();
    await app.viewer.editor.saveButton.click();

    await expect.poll(() => api.updateAssetMarkup.calls).toHaveLength(1);
    const body = api.updateAssetMarkup.calls[0].body as AssetMarkupDto;
    expect(api.updateAssetMarkup).toHaveBeenCalledWith({ params: { id: asset.id }, body });
    const [x0, , x1] = body.marks[0].points;
    expect(x0).toBeCloseTo(0.2, 1);
    expect(x1).toBeCloseTo(0.56, 1);
  });

  test('is not touched in Markup, and comes off again', async ({ page, api, app }) => {
    const mark = {
      kind: 'lens',
      lens: 'cat',
      color: '#ffffff',
      width: 1,
      opacity: 100,
      points: [0.45, 0.5, 0.55, 0.5],
    };
    api.on({
      getAssetMarkup: () => ({ json: { marks: [mark as MarkupMark] } }),
      removeAssetMarkup: () => ({ status: 204 }),
    });
    await open(page, app, 'editor_markup');
    await button(page, 'editor_markup_select').click();
    await page.getByTestId('markup-pad').click();
    await expect(page.getByTestId('markup-selection')).toBeHidden();

    await button(page, 'editor_lenses').click();
    await expect(button(page, 'editor_lens_cat')).toHaveAttribute('aria-pressed', 'true');
    await page.getByTestId('markup-pad').click();
    await expect(page.getByTestId('markup-selection')).toBeVisible();
    await button(page, 'none').click();
    await app.viewer.editor.saveButton.click();
    await expect.poll(() => api.removeAssetMarkup.calls).toHaveLength(1);
    expect(api.removeAssetMarkup).toHaveBeenCalledWith({ params: { id: asset.id } });
  });

  test('leaves a drawing with a lens from a newer Gallery alone', async ({ page, api, app }) => {
    const mark = {
      kind: 'lens',
      lens: 'newer',
      color: '#ffffff',
      width: 1,
      opacity: 100,
      points: [0.4, 0.5, 0.5, 0.5],
    };
    api.on({ getAssetMarkup: () => ({ json: { marks: [mark as MarkupMark] } }) });
    await page.goto(Route.viewAsset({ id: asset.id }));
    await app.viewer.waitForAsset(asset);
    await app.viewer.editor.openButton.click();
    await expect(button(page, 'crop')).toBeVisible();
    await expect(button(page, 'editor_lenses')).toBeHidden();
    await expect(button(page, 'editor_markup')).toBeHidden();
  });

  test('uploads a sticker, puts it on the photo and deletes it', async ({ page, api, app }) => {
    let stickers: { id: string }[] = [];
    api.on({
      getStickers: () => ({ json: stickers as never }),
      createSticker: () => {
        stickers = [{ id: sticker }];
        return { status: 201, json: stickers[0] as never };
      },
      deleteSticker: () => ({ status: 204 }),
    });
    await open(page, app, 'editor_markup');
    await button(page, 'editor_markup_sticker').click();
    await page.getByTestId('sticker-file').setInputFiles({ name: 'dog.png', mimeType: 'image/png', buffer: png });
    await expect(page.getByTestId('markup-selection')).toBeVisible();
    expect(api.createSticker).toHaveBeenCalledWith({ body: { picture: expect.any(String) } });

    await button(page, 'editor_markup_sticker').click();
    await page.getByTestId('own-stickers').getByRole('button', { name: 'edit', exact: true }).click();
    await page.getByRole('button', { name: 'delete: editor_sticker_own_number' }).click();
    await expect.poll(() => api.deleteSticker.calls).toHaveLength(1);
    expect(api.deleteSticker).toHaveBeenCalledWith({ params: { id: sticker } });

    await app.viewer.editor.saveButton.click();
    await expect.poll(() => api.updateAssetMarkup.calls).toHaveLength(1);
    const body = api.updateAssetMarkup.calls[0].body as AssetMarkupDto;
    expect(api.updateAssetMarkup).toHaveBeenCalledWith({ params: { id: asset.id }, body });
    expect(body.marks).toMatchObject([{ kind: 'picture', picture: sticker, points: [0.5, 0.5] }]);
    expect(body.ink).toBeTruthy();
  });
});
