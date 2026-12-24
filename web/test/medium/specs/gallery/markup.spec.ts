import { Route } from '#lib/route.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import type { AssetMarkupDto, AssetResponseDto, MarkupMark } from '@immich/sdk';
import type { Page } from '@playwright/test';

// The Markup tab of the photo editor. The drawing itself is tested in src/lib/gallery/edit/markup.gallery.spec.ts, and
// what the server makes of it in native/crates/native_core/tests/markup.rs.

const photo = `<svg xmlns="http://www.w3.org/2000/svg" width="400" height="300"><rect width="400" height="300" fill="#345"/></svg>`;
const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });
const marked: MarkupMark = {
  kind: 'pen' as MarkupMark['kind'],
  color: '#e5383b',
  width: 20,
  opacity: 100,
  points: [0.2, 0.5, 0.8, 0.5],
};

/** The box around what a picture shows, as parts of it. */
const drawnBox = (page: Page, base64: string) =>
  page.evaluate(async (base64) => {
    // Not fetch: the built app's security policy blocks data: addresses.
    const bytes = Uint8Array.from(atob(base64), (character) => character.codePointAt(0)!);
    const picture = await createImageBitmap(new Blob([bytes], { type: 'image/png' }));
    const { width, height } = picture;
    const context = new OffscreenCanvas(width, height).getContext('2d')!;
    context.drawImage(picture, 0, 0);
    const { data } = context.getImageData(0, 0, width, height);
    let [left, top, right, bottom] = [1, 1, 0, 0];
    for (let i = 3; i < data.length; i += 4) {
      if (data[i] <= 100) {
        continue;
      }
      const [x, y] = [(((i - 3) / 4) % width) / width, Math.floor((i - 3) / 4 / width) / height];
      [left, top, right, bottom] = [Math.min(left, x), Math.min(top, y), Math.max(right, x), Math.max(bottom, y)];
    }
    return { width, height, left, top, right, bottom };
  }, base64);

test.describe('markup', () => {
  let asset: AssetResponseDto;

  test.beforeEach(async ({ page, data, api }) => {
    asset = factory.asset({ width: 400, height: 300 });
    data.addAssets(asset);
    api.on({ updateAssetMarkup: ({ body }) => ({ json: { marks: body.marks } }) });
    await page.route(/\/api\/assets\/[^/]+\/thumbnail/, (route) =>
      route.fulfill({ contentType: 'image/svg+xml', body: photo }),
    );
  });

  // The page is reused by the next test, which brings its own photos.
  test.afterEach(({ page }) => page.unrouteAll());

  const open = async (page: Page, app: Parameters<Parameters<typeof test>[2]>[0]['app']) => {
    await page.goto(Route.viewAsset({ id: asset.id }));
    await app.viewer.waitForAsset(asset);
    await app.viewer.editor.openButton.click();
    await button(page, 'editor_markup').click();
    await expect(page.getByTestId('markup-pad')).toBeVisible();
  };
  const at = async (page: Page, [x, y]: [number, number]) => {
    const box = (await page.getByTestId('markup-pad').boundingBox())!;
    return [box.x + x * box.width, box.y + y * box.height] as const;
  };
  const drag = async (page: Page, places: [number, number][]) => {
    await page.mouse.move(...(await at(page, places[0])));
    await page.mouse.down();
    for (const place of places.slice(1)) {
      await page.mouse.move(...(await at(page, place)), { steps: 6 });
    }
    await page.mouse.up();
  };

  test('saves lines where they were drawn, with pictures of them', async ({ page, api, app }) => {
    await open(page, app);
    await drag(page, [
      [0.25, 0.25],
      [0.75, 0.25],
    ]);
    await button(page, 'editor_markup_highlighter').click();
    await button(page, 'editor_markup_yellow').click();
    await drag(page, [
      [0.25, 0.75],
      [0.75, 0.75],
    ]);
    await app.viewer.editor.saveButton.click();
    await expect.poll(() => api.updateAssetMarkup.calls).toHaveLength(1);

    const body = api.updateAssetMarkup.calls[0].body as AssetMarkupDto;
    expect(api.updateAssetMarkup).toHaveBeenCalledWith({ params: { id: asset.id }, body });
    expect(body.marks.map(({ kind, color }) => [kind, color])).toEqual([
      ['pen', '#e5383b'],
      ['highlighter', '#ffd23f'],
    ]);
    const [x, y] = body.marks[0].points;
    expect(x).toBeCloseTo(0.25, 1);
    expect(y).toBeCloseTo(0.25, 1);

    const highlight = await drawnBox(page, body.highlight!);
    expect(highlight.width / highlight.height).toBeCloseTo(400 / 300, 1);
    expect(highlight.top).toBeGreaterThan(0.65);
    expect(highlight.bottom).toBeLessThan(0.85);
    const ink = await drawnBox(page, body.ink!);
    expect(ink.top).toBeCloseTo(0.25, 1);

    expect(api.updateAssetAdjust).not.toHaveBeenCalled();
    expect(api.removeAssetEdits).not.toHaveBeenCalled();
  });

  test('draws on the right place of a photo that is turned and mirrored', async ({ page, api, app }) => {
    api.on({ editAsset: ({ body }) => ({ json: { assetId: asset.id, edits: body.edits as never } }) });
    await open(page, app);
    await button(page, 'editor_flip_horizontal').click();
    await button(page, 'editor_rotate_right').click();
    // Its bounds follow the turn, which is animated.
    await expect
      .poll(async () => {
        const box = (await page.getByTestId('markup-pad').boundingBox())!;
        return box.height > box.width;
      })
      .toBe(true);
    await page.waitForTimeout(400);
    // Along the top of what is on screen: the left of the photo, mirrored to its right.
    await drag(page, [
      [0.3, 0.1],
      [0.7, 0.1],
    ]);
    await app.viewer.editor.saveButton.click();

    await expect.poll(() => api.updateAssetMarkup.calls).toHaveLength(1);
    const body = api.updateAssetMarkup.calls[0].body as AssetMarkupDto;
    expect(api.updateAssetMarkup).toHaveBeenCalledWith({ params: { id: asset.id }, body });
    const ink = await drawnBox(page, body.ink!);
    expect(ink.width).toBeGreaterThan(ink.height);
    expect(ink.left).toBeCloseTo(0.9, 1);
    expect(ink.right).toBeCloseTo(0.9, 1);
    expect(ink.bottom - ink.top).toBeCloseTo(0.4, 1);

    api.emit('AssetEditReadyV2', { asset: { id: asset.id } as never, edit: [] });
    await expect.poll(() => api.editAsset.calls).toHaveLength(1);
    expect(api.editAsset).toHaveBeenCalledWith({ params: { id: asset.id }, body: expect.anything() });
  });

  test('puts a sticker on the photo', async ({ page, api, app }) => {
    await open(page, app);
    await button(page, 'editor_markup_sticker').click();
    await button(page, 'editor_sticker_animals').click();
    await page.getByRole('button', { name: 'dog face' }).click();
    await expect(page.getByTestId('markup-selection')).toBeVisible();
    await app.viewer.editor.saveButton.click();

    await expect.poll(() => api.updateAssetMarkup.calls).toHaveLength(1);
    const body = api.updateAssetMarkup.calls[0].body as AssetMarkupDto;
    expect(api.updateAssetMarkup).toHaveBeenCalledWith({ params: { id: asset.id }, body });
    expect(body.marks).toMatchObject([{ kind: 'text', text: '🐶', points: [0.5, 0.5] }]);
    const { left, right } = await drawnBox(page, body.ink!);
    expect((left + right) / 2).toBeCloseTo(0.5, 1);
    expect(right - left).toBeGreaterThan(0.1);
  });

  test('erases, undoes, and changes what is drawn already', async ({ page, api, app }) => {
    api.on({ getAssetMarkup: () => ({ json: { marks: [marked] } }) });
    await open(page, app);
    const undo = button(page, 'undo');
    await expect(undo).toBeDisabled();

    await button(page, 'editor_markup_eraser').click();
    await page.mouse.click(...(await at(page, [0.5, 0.5])));
    await expect(undo).toBeEnabled();
    await undo.click();
    await expect(undo).toBeDisabled();

    await button(page, 'editor_markup_select').click();
    await page.mouse.click(...(await at(page, [0.5, 0.5])));
    await expect(page.getByTestId('markup-selection')).toBeVisible();
    await button(page, 'editor_markup_green').click();
    await page.getByTestId('markup-pad').press('ArrowDown');
    await app.viewer.editor.saveButton.click();

    await expect.poll(() => api.updateAssetMarkup.calls).toHaveLength(1);
    const body = api.updateAssetMarkup.calls[0].body as AssetMarkupDto;
    expect(api.updateAssetMarkup).toHaveBeenCalledWith({ params: { id: asset.id }, body });
    expect(body.marks).toHaveLength(1);
    expect(body.marks[0]).toMatchObject({ kind: 'pen', color: '#2fa84f', width: 20 });
    expect(body.marks[0].points[0]).toBeCloseTo(0.2, 3);
    expect(body.marks[0].points[1]).toBeGreaterThan(0.5);
  });

  test('removes the last drawing with the Delete key', async ({ page, api, app }) => {
    api.on({
      getAssetMarkup: () => ({ json: { marks: [marked] } }),
      removeAssetMarkup: () => ({ status: 204 }),
    });
    await open(page, app);
    await button(page, 'editor_markup_select').click();
    await page.mouse.click(...(await at(page, [0.5, 0.5])));
    await page.keyboard.press('Delete');
    await expect(page.getByTestId('markup-selection')).toBeHidden();
    await app.viewer.editor.saveButton.click();

    await expect.poll(() => api.removeAssetMarkup.calls).toHaveLength(1);
    expect(api.removeAssetMarkup).toHaveBeenCalledWith({ params: { id: asset.id } });
    expect(api.updateAssetMarkup).not.toHaveBeenCalled();
  });

  test('writes text, where Enter starts a line and does not save', async ({ page, api, app }) => {
    await open(page, app);
    await button(page, 'editor_markup_text').click();
    const input = page.getByRole('textbox', { name: 'editor_markup_text', exact: true });
    await expect(input).toBeFocused();
    await page.keyboard.type('Our');
    await page.keyboard.press('Enter');
    await page.keyboard.type('dog');
    await expect(app.viewer.editor.saveButton).toBeVisible();
    await button(page, 'editor_markup_font_serif').click();
    await app.viewer.editor.saveButton.click();

    await expect.poll(() => api.updateAssetMarkup.calls).toHaveLength(1);
    const body = api.updateAssetMarkup.calls[0].body as AssetMarkupDto;
    expect(api.updateAssetMarkup).toHaveBeenCalledWith({ params: { id: asset.id }, body });
    expect(body.marks).toEqual([expect.objectContaining({ kind: 'text', text: 'Our\ndog', font: 'serif' })]);
  });

  test('leaves nothing behind of a text without a word', async ({ page, app }) => {
    await open(page, app);
    await button(page, 'editor_markup_text').click();
    await page.getByRole('textbox', { name: 'editor_markup_text', exact: true }).fill('');
    await button(page, 'editor_markup_pen').click();
    // Nothing is left to compare.
    await expect(button(page, 'editor_compare')).toBeDisabled();
  });

  test('keeps a signature on this device for the next photo', async ({ page, api, app }) => {
    await open(page, app);
    await button(page, 'editor_markup_signature').click();
    const pad = page.getByTestId('signature-pad');
    await expect(button(page, 'editor_markup_signature_use')).toBeDisabled();
    await pad.scrollIntoViewIfNeeded();
    const box = (await pad.boundingBox())!;
    await page.mouse.move(box.x + 30, box.y + 40);
    await page.mouse.down();
    await page.mouse.move(box.x + 100, box.y + 80, { steps: 5 });
    await page.mouse.move(box.x + 160, box.y + 30, { steps: 5 });
    await page.mouse.up();
    await button(page, 'editor_markup_signature_use').click();
    await expect(page.getByTestId('markup-selection')).toBeVisible();

    // A second one does not have to be signed.
    await button(page, 'editor_markup_signature').click();
    await expect(pad).toBeHidden();
    await app.viewer.editor.saveButton.click();
    await expect.poll(() => api.updateAssetMarkup.calls).toHaveLength(1);
    const body = api.updateAssetMarkup.calls[0].body as AssetMarkupDto;
    expect(api.updateAssetMarkup).toHaveBeenCalledWith({ params: { id: asset.id }, body });
    expect(body.marks.map(({ kind, strokes }) => [kind, strokes?.length])).toEqual([
      ['signature', 1],
      ['signature', 1],
    ]);
  });

  test('goes into a copy, and leaves the photo as it is', async ({ page, api, app }) => {
    api.on({ createAssetEditCopy: () => ({ status: 201, json: { id: asset.id, stackId: null } }) });
    await open(page, app);
    await button(page, 'editor_markup_arrow').click();
    await button(page, 'editor_save_more').click();
    await page.getByRole('menuitem', { name: 'editor_save_copy', exact: true }).click();

    await expect(app.toast('editor_save_copy_success')).toBeVisible();
    expect(api.createAssetEditCopy.calls).toHaveLength(1);
    const { body } = api.createAssetEditCopy.calls[0];
    expect(api.createAssetEditCopy).toHaveBeenCalledWith({ params: { id: asset.id }, body });
    expect(body.markup).toMatchObject({ marks: [{ kind: 'arrow' }], ink: expect.any(String) });
    expect(api.updateAssetMarkup).not.toHaveBeenCalled();
  });

  test('is not offered when the server does not say what is drawn already', async ({ page, api, app, logger }) => {
    api.on({ getAssetMarkup: () => ({ status: 404, json: { message: 'Not found' } }) });
    await page.goto(Route.viewAsset({ id: asset.id }));
    await app.viewer.waitForAsset(asset);
    await app.viewer.editor.openButton.click();
    await expect(button(page, 'crop')).toBeVisible();
    await expect(button(page, 'editor_markup')).toBeHidden();
    expect(logger.error).toHaveBeenCalledWith(/404 \(Not Found\)/);
    expect(logger.error).toHaveBeenCalledWith(/Failed to load what is drawn on the photo/);
  });
});
