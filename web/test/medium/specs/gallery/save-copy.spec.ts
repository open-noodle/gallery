import { Route } from '#lib/route.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import type { AssetResponseDto } from '@immich/sdk';
import type { Page } from '@playwright/test';

// "Save a copy" beside Save in the photo editor. What the server makes of it is tested in
// server/src/gallery/services/edit-copy.service.spec.ts.

const photo = `<svg xmlns="http://www.w3.org/2000/svg" width="400" height="300"><rect width="400" height="300" fill="#7a8"/></svg>`;
const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });
const copyItem = (page: Page) => page.getByRole('menuitem', { name: 'editor_save_copy', exact: true });

test.describe('save a copy', () => {
  let asset: AssetResponseDto;
  const copyId = '7d8f6c1e-0b1c-4f3a-9d2e-5a6b7c8d9e0f';
  const adjust = expect.objectContaining({ saturation: -100 });
  const stackId = '1f0e9d8c-7b6a-4c5d-8e3f-2a1b0c9d8e7f';

  test.beforeEach(async ({ page, data, app }) => {
    asset = factory.asset({ width: 400, height: 300 });
    data.addAssets(asset);
    await page.route(/\/api\/assets\/[^/]+\/thumbnail/, (route) =>
      route.fulfill({ contentType: 'image/svg+xml', body: photo }),
    );
    await page.goto(Route.viewAsset({ id: asset.id }));
    await app.viewer.waitForAsset(asset);
    await app.viewer.editor.openButton.click();
  });

  // The page is reused by the next test, which brings its own photos.
  test.afterEach(({ page }) => page.unrouteAll());

  test('sends what the editor shows, changes nothing on the photo, and shows the stack', async ({
    page,
    api,
    app,
    data,
  }) => {
    const copy = factory.asset({ id: copyId, width: 400, height: 300 });
    data.addAssets(copy);
    api.on({
      createAssetEditCopy: () => ({ status: 201, json: { id: copyId, stackId } }),
      getStack: () => ({ json: { id: stackId, primaryAssetId: asset.id, assets: [asset, copy] } }),
    });
    await button(page, 'editor_look_noir').click();
    await button(page, 'crop').click();
    await button(page, 'editor_rotate_right').click();

    await button(page, 'editor_save_more').click();
    await copyItem(page).click();

    await expect(app.toast('editor_save_copy_stacked')).toBeVisible();
    await expect(app.viewer.editor.saveButton).toBeHidden();
    expect(api.createAssetEditCopy.calls).toHaveLength(1);
    expect(api.createAssetEditCopy).toHaveBeenCalledWith({
      params: { id: asset.id },
      body: {
        edits: [{ action: 'rotate', parameters: { angle: 90 } }],
        adjust,
      },
    });
    expect(api.updateAssetAdjust).not.toHaveBeenCalled();
    expect(api.editAsset).not.toHaveBeenCalled();

    // Not before the copy has a thumbnail.
    expect(api.getStack).not.toHaveBeenCalled();
    api.emit('on_upload_success', copy);
    await expect.poll(() => api.getStack.calls).toHaveLength(1);
  });

  test('Enter on the menu saves a copy, not the photo as well', async ({ page, api, app }) => {
    api.on({ createAssetEditCopy: () => ({ status: 201, json: { id: copyId, stackId: null } }) });
    await button(page, 'editor_look_noir').click();
    await button(page, 'editor_save_more').focus();
    await page.keyboard.press('Enter');
    await expect(copyItem(page)).toBeVisible();
    await page.keyboard.press('ArrowDown');
    await page.keyboard.press('Enter');

    await expect(app.toast('editor_save_copy_success')).toBeVisible();
    expect(api.createAssetEditCopy.calls).toHaveLength(1);
    expect(api.createAssetEditCopy).toHaveBeenCalledWith({ params: { id: asset.id }, body: { adjust } });
    expect(api.updateAssetAdjust).not.toHaveBeenCalled();
  });

  test('keeps the edits when the copy cannot be saved', async ({ page, api, app, logger }) => {
    api.on({ createAssetEditCopy: () => ({ status: 400, json: { message: 'Quota has been exceeded!' } }) });
    await button(page, 'editor_look_noir').click();
    await button(page, 'editor_save_more').click();
    await copyItem(page).click();

    await expect(app.toast('editor_save_copy_error')).toBeVisible();
    expect(api.createAssetEditCopy).toHaveBeenCalledWith({ params: { id: asset.id }, body: { adjust } });
    expect(logger.error).toHaveBeenCalledWith(/400 \(Bad Request\)/);
    expect(logger.error).toHaveBeenCalledWith(/Failed to save a copy/);
    await expect(app.viewer.editor.saveButton).toBeEnabled();
    await expect(button(page, 'editor_look_noir')).toHaveAttribute('aria-pressed', 'true');
  });
});
