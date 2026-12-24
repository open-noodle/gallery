import { Route } from '#lib/route.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import type { Page } from '@playwright/test';

// The editor's looks, sliders and history. The arithmetic is tested in src/lib/gallery/edit/image-adjust.gallery.spec.ts.

const neutral = {
  exposure: 0,
  contrast: 0,
  saturation: 0,
  invert: false,
  highlights: 0,
  shadows: 0,
  warmth: 0,
  tint: 0,
  vibrance: 0,
  fade: 0,
  vignette: 0,
  straighten: 0,
};

/** The drawn preview's color in the middle of its left half. */
const previewPixel = (page: Page) =>
  page.getByTestId('adjust-preview').evaluate((element) => {
    const canvas = element as HTMLCanvasElement;
    const [red, green, blue] = canvas
      .getContext('2d')!
      .getImageData(Math.floor(canvas.width / 4), Math.floor(canvas.height / 2), 1, 1).data;
    return { red, green, blue };
  });

const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });
const steps = (page: Page) => page.getByTestId('adjust-steps').getByRole('button');

test.describe('image adjustments', () => {
  let assetId: string;

  test.beforeEach(async ({ page, data, app }) => {
    const asset = factory.asset({ width: 400, height: 300 });
    assetId = asset.id;
    data.addAssets(asset);
    // The left half is dark blue and the right half gray, so a look changes both in a way that can be read back.
    await page.route(/\/api\/assets\/[^/]+\/thumbnail/, (route) =>
      route.fulfill({
        contentType: 'image/svg+xml',
        body: `<svg xmlns="http://www.w3.org/2000/svg" width="400" height="300"><rect width="400" height="300" fill="#808080"/><rect width="200" height="300" fill="#203c78"/></svg>`,
      }),
    );
    await page.goto(Route.viewAsset({ id: asset.id }));
    await app.viewer.waitForAsset(asset);
    await app.viewer.editor.openButton.click();
  });

  test('one tap applies a look, shows it, and saves its values', async ({ page, api, app }) => {
    api.on({ updateAssetAdjust: ({ body }) => ({ json: { ...neutral, ...body } }) });
    await expect(button(page, 'editor_auto')).toBeEnabled();
    await expect(page.getByTestId('histogram')).toBeHidden();

    await button(page, 'editor_look_golden').click();

    await expect(button(page, 'editor_look_golden')).toHaveAttribute('aria-pressed', 'true');
    await expect(page.getByTestId('adjust-preview')).toBeVisible();
    // Golden is warm: the dark blue half gets more red and less blue.
    await expect(async () => {
      const { red, blue } = await previewPixel(page);
      expect(red).toBeGreaterThan(0x20);
      expect(blue).toBeLessThan(0x78);
    }).toPass();

    await app.viewer.editor.saveButton.click();
    await expect.poll(() => api.updateAssetAdjust.calls).toHaveLength(1);
    api.emit('AssetEditReadyV2', { asset: { id: assetId }, edit: [] });
    await expect(app.toast('editor_edits_applied_success')).toBeVisible();
    expect(api.updateAssetAdjust).toHaveBeenCalledWith({
      params: { id: assetId },
      body: { ...neutral, warmth: 62, tint: 10, highlights: -25, shadows: 25, vignette: 18 },
    });
  });

  test('a softer look keeps its place in the history, and undo goes back to the photo', async ({ page }) => {
    await button(page, 'editor_look_noir').click();
    await page.getByLabel('editor_strength').fill('50');
    await button(page, 'editor_everything').click();

    await expect(steps(page)).toHaveText([/editor_look_noir\s*50%/, 'editor_history_opened']);
    await expect(page.getByLabel('editor_adjust_saturation')).toHaveValue('-50');

    await page.keyboard.press('Control+z');
    await expect(page.getByLabel('editor_adjust_saturation')).toHaveValue('0');
    await expect(page.getByTestId('adjust-preview')).toBeHidden();
    await button(page, 'redo').click();
    await expect(page.getByLabel('editor_adjust_saturation')).toHaveValue('-50');
  });

  test('the full editor lists the changes in order and goes back to any of them', async ({ page }) => {
    await button(page, 'editor_everything').click();
    await page.getByLabel('editor_adjust_warmth').fill('40');
    await page.getByLabel('editor_adjust_warmth').blur();
    await page.getByLabel('editor_adjust_fade').fill('30');
    await page.getByLabel('editor_adjust_fade').blur();
    await expect(steps(page)).toHaveText([
      /editor_adjust_fade\s*\+30/,
      /editor_adjust_warmth\s*\+40/,
      'editor_history_opened',
    ]);

    await steps(page).nth(1).click();

    await expect(page.getByLabel('editor_adjust_warmth')).toHaveValue('40');
    await expect(page.getByLabel('editor_adjust_fade')).toHaveValue('0');
    await expect(steps(page).nth(1)).toHaveAttribute('aria-current', 'step');
  });

  test('a hidden color leaves the preview and never the saved photo', async ({ page, app }) => {
    await button(page, 'editor_everything').click();
    await button(page, 'editor_channel_blue').click();

    await expect.poll(() => previewPixel(page)).toEqual({ red: 0x20, green: 0x3c, blue: 0 });
    await expect(page.getByText('editor_channels_hint')).toBeVisible();

    await app.viewer.editor.closeButton.click();
    await expect(app.dialog.getByText('editor_discard_edits_title')).toBeHidden();
    await expect(app.viewer.editor.openButton).toBeVisible();
  });

  test('holding compare shows the photo as it was', async ({ page }) => {
    await button(page, 'editor_look_faded').click();
    const preview = page.getByTestId('adjust-preview');
    await expect(preview).toBeVisible();

    await button(page, 'editor_compare').hover();
    await page.mouse.down();
    await expect(preview).toBeHidden();
    await page.mouse.up();
    await expect(preview).toBeVisible();
  });

  test('Enter on a look applies it and keeps the editor open', async ({ page, api, app }) => {
    await button(page, 'editor_look_warm').focus();
    await page.keyboard.press('Enter');

    await expect(button(page, 'editor_look_warm')).toHaveAttribute('aria-pressed', 'true');
    await expect(app.viewer.editor.saveButton).toBeVisible();
    expect(api.updateAssetAdjust).not.toHaveBeenCalled();
  });

  test('a phone shows the photo above the panel, with Save in reach', async ({ page, app }) => {
    await page.setViewportSize({ width: 390, height: 844 });
    await button(page, 'editor_everything').click();
    await button(page, 'editor_look_noir').click();
    await page.getByTestId('adjust-steps').scrollIntoViewIfNeeded();

    const photo = (await page.getByTestId('adjust-preview').boundingBox())!;
    const save = (await app.viewer.editor.saveButton.boundingBox())!;
    expect(photo.width).toBeGreaterThan(300);
    expect(photo.y + photo.height).toBeLessThan(save.y);
    await expect(app.viewer.editor.saveButton).toBeInViewport();
  });

  test('the full editor stays chosen for the next photo', async ({ page, app }) => {
    await button(page, 'editor_everything').click();
    await expect(page.getByTestId('histogram')).toBeVisible();
    await app.viewer.editor.closeButton.click();

    await app.viewer.editor.openButton.click();

    await expect(page.getByTestId('histogram')).toBeVisible();
  });
});
