import { Route } from '#lib/route.ts';
import { factory } from '#test/common/factories.ts';
import type { App } from '#test/medium/app.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import type { Page } from '@playwright/test';

// The Portrait tab. What it draws is tested in src/lib/gallery/edit/portrait.gallery.spec.ts.

/** Narrow stripes, with someone in red standing before them. */
const photo = `<svg xmlns="http://www.w3.org/2000/svg" width="400" height="300"><defs><pattern id="s" width="8" height="8" patternUnits="userSpaceOnUse"><rect width="4" height="8" fill="#123"/><rect x="4" width="4" height="8" fill="#9bd"/></pattern></defs><rect width="400" height="300" fill="url(#s)"/><rect x="140" y="75" width="120" height="225" fill="#c43"/></svg>`;
/** 40 x 30 and grey: light where the person is, and dark behind. */
const depth = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAACgAAAAeCAAAAAB7tgMBAAAAHUlEQVR42mOQIxIwjCqUk3uIBEYVjiocVTi4FAIAOSte7L5i5f0AAAAASUVORK5CYII=',
  'base64',
);

const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });
const preview = (page: Page) => page.getByTestId('adjust-preview');
const slide = async (page: Page, name: string, value: number) => {
  const slider = page.getByLabel(name, { exact: true });
  await slider.evaluate((element: HTMLInputElement, value) => {
    element.value = String(value);
    element.dispatchEvent(new Event('input', { bubbles: true }));
    element.dispatchEvent(new Event('change', { bubbles: true }));
  }, value);
};
/** How far apart the lightest and darkest of some neighbouring pixels are, at a place given in parts of the photo. */
const spread = (page: Page, x: number, y: number) =>
  preview(page).evaluate(
    (element, [x, y]) => {
      const canvas = element as HTMLCanvasElement;
      const { data } = canvas.getContext('2d')!.getImageData(canvas.width * x, canvas.height * y, 24, 1);
      const greens = Array.from({ length: 24 }, (_, i) => data[i * 4 + 1]);
      return Math.max(...greens) - Math.min(...greens);
    },
    [x, y],
  );

test.describe('portrait', () => {
  let assetId: string;
  let depthRequests: number;

  const open = async ({ page, app }: { page: Page; app: App }) => {
    await page.goto(Route.viewAsset({ id: assetId }));
    await app.viewer.waitForAsset({ id: assetId });
    await app.viewer.editor.openButton.click();
  };

  test.beforeEach(async ({ page, data, api }) => {
    const asset = factory.asset({ width: 400, height: 300 });
    assetId = asset.id;
    depthRequests = 0;
    data.addAssets(asset);
    data.serverFeatures.spatialScene = true;
    api.on({
      updateAssetAdjust: ({ body }) => ({ json: body }),
    });
    await page.route(/\/api\/assets\/[^/]+\/thumbnail/, (route) =>
      route.fulfill({ contentType: 'image/svg+xml', body: photo }),
    );
    await page.route(/\/api\/assets\/[^/]+\/adjust\/depth/, (route) => {
      depthRequests++;
      return route.fulfill({ contentType: 'image/png', body: depth });
    });
  });

  // The page is reused by the next test, which brings its own photos.
  test.afterEach(({ page }) => page.unrouteAll());

  test('blurs what is behind the person and saves it', async ({ page, api, app }) => {
    await open({ page, app });
    expect(depthRequests).toBe(0);
    await button(page, 'editor_portrait').click();
    await expect(page.getByText('editor_portrait_hint')).toBeVisible();

    await slide(page, 'editor_adjust_blur', 100);

    await expect(page.getByText('ƒ/1.4')).toBeVisible();
    await expect.poll(() => spread(page, 0.05, 0.5)).toBeLessThan(40);
    expect(await spread(page, 0.47, 0.6)).toBeLessThan(3);

    await app.viewer.editor.saveButton.click();
    await expect.poll(() => api.updateAssetAdjust.calls).toHaveLength(1);
    api.emit('AssetEditReadyV2', { asset: { id: assetId }, edit: [] });
    await expect(app.toast('editor_edits_applied_success')).toBeVisible();
    const { focus } = api.updateAssetAdjust.calls[0].body;
    expect(focus).toBeGreaterThan(80);
    expect(api.updateAssetAdjust).toHaveBeenCalledWith({
      params: { id: assetId },
      body: expect.objectContaining({ blur: 100, focus, light: 'natural', exposure: 0 }),
    });
  });

  test('a tap chooses what stays sharp, also in a mirrored photo', async ({ page, app }) => {
    await open({ page, app });
    await button(page, 'editor_portrait').click();
    await button(page, 'editor_flip_horizontal').click();
    const { width, height } = (await page.getByTestId('portrait-tap').boundingBox())!;

    await page.getByTestId('portrait-tap').click({ position: { x: width * 0.1, y: height * 0.5 } });

    // The stripes are in focus now: they keep their contrast, and the slider is at the far end.
    await expect(page.getByText('ƒ/4.7')).toBeVisible();
    await expect.poll(async () => Number(await page.getByLabel('editor_adjust_focus').inputValue())).toBeLessThan(20);
    await expect.poll(() => spread(page, 0.05, 0.5)).toBeGreaterThan(100);

    await page.keyboard.press('Control+z');
    await expect(preview(page)).toBeHidden();
  });

  test('a light, a look and the depth map go together', async ({ page, app }) => {
    await open({ page, app });
    await button(page, 'editor_portrait').click();
    await button(page, 'editor_portrait_stage').click();
    const corner = () =>
      preview(page).evaluate((element) => [
        ...(element as HTMLCanvasElement).getContext('2d')!.getImageData(4, 4, 1, 1).data.slice(0, 3),
      ]);
    await expect.poll(async () => Math.max(...(await corner()))).toBeLessThan(12);

    await button(page, 'editor_depth_show').click();
    await expect.poll(async () => new Set(await corner()).size).toBe(1);
    await slide(page, 'editor_adjust_backdrop', -20);
    await expect(button(page, 'editor_depth_show')).toHaveAttribute('aria-pressed', 'false');

    await button(page, 'edit').click();
    await button(page, 'editor_look_noir').click();
    await button(page, 'editor_portrait').click();
    await expect(button(page, 'editor_portrait_stage')).toHaveAttribute('aria-pressed', 'true');
    expect(depthRequests).toBe(1);
  });

  test('says so when there is no depth map, and tries again', async ({ page, app, logger }) => {
    await page.route(/\/adjust\/depth/, (route) => route.fulfill({ status: 503, json: {} }), { times: 1 });
    await open({ page, app });
    await button(page, 'editor_portrait').click();
    await expect(page.getByText('editor_depth_failed')).toBeVisible();

    expect(logger.error).toHaveBeenCalledWith(/503 \(Service Unavailable\)/);
    expect(logger.error).toHaveBeenCalledWith(/Failed to load the depth map/);

    await button(page, 'retry').click();

    await expect(page.getByText('editor_portrait_hint')).toBeVisible();
  });

  test('draws a saved blur at once, and hides the tab on a server without Spatial Scene', async ({
    page,
    data,
    api,
    app,
  }) => {
    data.serverFeatures.spatialScene = false;
    await open({ page, app });
    await expect(button(page, 'crop')).toBeVisible();
    await expect(button(page, 'editor_portrait')).toBeHidden();
    await app.viewer.editor.closeButton.click();
    await expect(app.viewer.editor.saveButton).toHaveCount(0);

    api.on({
      getAssetAdjust: () => ({ json: { exposure: 0, contrast: 0, saturation: 0, invert: false, blur: 90, focus: 88 } }),
    });
    await app.viewer.editor.openButton.click();

    await expect(preview(page)).toBeVisible();
    await expect.poll(() => spread(page, 0.05, 0.5)).toBeLessThan(40);
    await expect(button(page, 'editor_portrait')).toBeVisible();
  });
});
