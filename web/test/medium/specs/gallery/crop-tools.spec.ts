import { Route } from '#lib/route.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import { AssetEditAction } from '@immich/sdk';
import type { Page } from '@playwright/test';

// Straightening, a drawn crop and the guide lines. The geometry is tested in
// src/lib/gallery/edit/crop-tools.gallery.spec.ts.

/** A dark sea under a light sky, 6 degrees off level. */
const photo = `<svg xmlns="http://www.w3.org/2000/svg" width="400" height="300"><rect width="400" height="300" fill="#dde6f0"/><rect x="-200" y="150" width="800" height="400" fill="#123" transform="rotate(6 200 150)"/></svg>`;

const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });
const slider = (page: Page) => page.getByLabel('editor_adjust_straighten');
const cropArea = (page: Page) => page.getByLabel('Crop area');
const cropFrame = (page: Page) => page.locator('.crop-frame');

/** Drags with the mouse between two points, given as parts of the photo. */
const drag = async (page: Page, from: [number, number], to: [number, number]) => {
  const { x, y, width, height } = (await cropArea(page).boundingBox())!;
  await page.mouse.move(x + from[0] * width, y + from[1] * height);
  await page.mouse.down();
  await page.mouse.move(x + to[0] * width, y + to[1] * height, { steps: 4 });
  await page.mouse.up();
};

test.describe('crop tools', () => {
  let assetId: string;

  test.beforeEach(async ({ page, data, app }) => {
    const asset = factory.asset({ width: 400, height: 300 });
    assetId = asset.id;
    data.addAssets(asset);
    await page.route(/\/api\/assets\/[^/]+\/thumbnail/, (route) =>
      route.fulfill({
        contentType: 'image/svg+xml',
        body: photo,
      }),
    );
    await page.goto(Route.viewAsset({ id: asset.id }));
    await app.viewer.waitForAsset(asset);
    await app.viewer.editor.openButton.click();
    await button(page, 'crop').click();
  });

  // The page is reused by the next test, which brings its own photos.
  test.afterEach(({ page }) => page.unrouteAll());

  test('straightens a leaning photo by itself, and saves it as an adjustment', async ({ page, api, app }) => {
    api.on({ updateAssetAdjust: ({ body }) => ({ json: body }) });
    await expect(button(page, 'editor_straighten_auto')).toBeEnabled();

    await button(page, 'editor_straighten_auto').click();

    await expect.poll(async () => Math.abs(Number(await slider(page).inputValue()) + 6)).toBeLessThan(0.4);
    await expect(cropArea(page).locator('img')).toHaveCSS('clip-path', /^polygon/);

    await app.viewer.editor.saveButton.click();
    await expect.poll(() => api.updateAssetAdjust.calls).toHaveLength(1);
    api.emit('AssetEditReadyV2', { asset: { id: assetId }, edit: [] });
    await expect(app.toast('editor_edits_applied_success')).toBeVisible();
    const { straighten } = api.updateAssetAdjust.calls[0].body;
    expect(Math.abs(straighten! + 6)).toBeLessThan(0.4);
    expect(api.updateAssetAdjust).toHaveBeenCalledWith({
      params: { id: assetId },
      body: expect.objectContaining({ exposure: 0, invert: false, straighten }),
    });
    expect(api.editAsset).not.toHaveBeenCalled();
  });

  test('the slider shows lines to compare with, and undo takes the turn back', async ({ page }) => {
    await expect(page.getByTestId('crop-guide')).toBeHidden();

    await slider(page).evaluate((element: HTMLInputElement) => {
      element.value = '10';
      element.dispatchEvent(new Event('input', { bubbles: true }));
    });
    await expect(page.getByTestId('crop-guide')).toHaveAttribute('data-guide', 'squares');
    await slider(page).dispatchEvent('change');
    await expect(page.getByTestId('crop-guide')).toBeHidden();

    await page.keyboard.press('Control+z');
    await expect(slider(page)).toHaveValue('0');
  });

  test('a look leaves the photo straight, and the preview draws both', async ({ page }) => {
    await button(page, 'editor_straighten_auto').click();
    await button(page, 'edit').click();
    await button(page, 'editor_look_noir').click();
    await expect(page.getByTestId('adjust-preview')).toBeVisible();

    // Level: the drawn horizon is as high on the left as on the right.
    const horizon = () =>
      page.getByTestId('adjust-preview').evaluate((element) => {
        const canvas = element as HTMLCanvasElement;
        return [0.25, 0.75].map((part) => {
          const column = canvas.getContext('2d')!.getImageData(canvas.width * part, 0, 1, canvas.height).data;
          return Array.from({ length: canvas.height }, (_, y) => column[y * 4]).findIndex((light) => light < 100);
        });
      });
    await expect(async () => {
      const [left, right] = await horizon();
      expect(left).toBeGreaterThan(50);
      expect(Math.abs(left - right)).toBeLessThan(6);
    }).toPass();

    await button(page, 'editor_look_original').click();
    await button(page, 'crop').click();
    await expect(slider(page)).not.toHaveValue('0');
  });

  test('a box drawn over the photo is the crop that is saved', async ({ page, api, app }) => {
    api.on({ editAsset: ({ body }) => ({ json: { assetId, edits: body.edits } }) });
    await button(page, 'editor_draw_box').click();
    await expect(page.getByText('editor_draw_box_hint')).toBeVisible();

    await drag(page, [0.75, 0.8], [0.25, 0.2]);

    await expect(button(page, 'editor_draw_box')).toHaveAttribute('aria-pressed', 'false');
    await expect(page.getByTestId('crop-draw')).toBeHidden();
    const photo = (await cropArea(page).boundingBox())!;
    const frame = (await cropFrame(page).boundingBox())!;
    expect(frame.width / photo.width).toBeCloseTo(0.5, 1);
    expect(frame.height / photo.height).toBeCloseTo(0.6, 1);

    await app.viewer.editor.saveButton.click();
    await expect.poll(() => api.editAsset.calls).toHaveLength(1);
    expect(api.editAsset).toHaveBeenCalledWith({
      params: { id: assetId },
      body: { edits: [{ action: 'crop', parameters: { x: 100, y: 60, width: 200, height: 180 } }] },
    });
  });

  test('keeps a saved crop when the photo on screen loads last', async ({ page, data, app }) => {
    await app.viewer.editor.closeButton.click();
    data.editAsset(assetId, {
      edits: [{ action: AssetEditAction.Crop, parameters: { x: 100, y: 60, width: 200, height: 180 } }],
    });
    // The crop is measured on a copy that the page asks for with CORS; the photo on screen is asked for without.
    await page.route(/\/api\/assets\/[^/]+\/thumbnail/, async (route) => {
      if (route.request().headers()['sec-fetch-mode'] !== 'cors') {
        await new Promise((resolve) => setTimeout(resolve, 500));
      }
      return route.fulfill({ contentType: 'image/svg+xml', headers: { 'cache-control': 'no-store' }, body: photo });
    });
    await page.reload();
    await app.viewer.editor.openButton.click();
    await button(page, 'crop').click();

    const size = async () => {
      const box = await cropFrame(page).boundingBox();
      return [Math.round((box?.width ?? 0) / 10), Math.round((box?.height ?? 0) / 10)];
    };
    await expect.poll(size).toEqual([20, 18]);
  });

  test('a finger can draw the box, also on a turned photo', async ({ page }) => {
    await button(page, 'editor_rotate_right').click();
    await button(page, 'editor_draw_box').click();
    await expect(cropArea(page)).toHaveCSS('rotate', '90deg');
    const { x, y, width, height } = (await cropArea(page).boundingBox())!;
    const touch = (type: string, right: number, down: number) =>
      page.getByTestId('crop-draw').dispatchEvent(type, {
        pointerId: 1,
        pointerType: 'touch',
        isPrimary: true,
        button: type === 'pointermove' ? -1 : 0,
        clientX: x + right * width,
        clientY: y + down * height,
      });
    // Only a real pointer can be captured.
    await page.getByTestId('crop-draw').evaluate((element) => (element.setPointerCapture = () => {}));

    await touch('pointerdown', 0.1, 0.1);
    await touch('pointermove', 0.5, 0.4);
    await touch('pointerup', 0.6, 0.5);

    await expect(page.getByTestId('crop-draw')).toBeHidden();
    const frame = (await cropFrame(page).boundingBox())!;
    expect((frame.x - x) / width).toBeCloseTo(0.1, 1);
    expect((frame.y - y) / height).toBeCloseTo(0.1, 1);
    expect(frame.width / width).toBeCloseTo(0.5, 1);
    expect(frame.height / height).toBeCloseTo(0.4, 1);
  });

  test('the guide lines stay over the crop, can be turned over, and are remembered', async ({ page, app }) => {
    await expect(button(page, 'editor_guide_turn')).toBeHidden();
    await button(page, 'editor_guide_spiral').click();
    const guide = page.getByTestId('crop-guide');
    await expect(guide).toHaveAttribute('data-guide', 'spiral');
    await expect(guide).toHaveAttribute('style', /scale\(1, 1\)/);
    await button(page, 'editor_guide_turn').click();
    await expect(guide).toHaveAttribute('style', /scale\(-1, 1\)/);

    await app.viewer.editor.closeButton.click();
    await app.viewer.editor.openButton.click();
    await button(page, 'crop').click();

    await expect(button(page, 'editor_guide_spiral')).toHaveAttribute('aria-pressed', 'true');
    await expect(guide).toHaveAttribute('style', /scale\(-1, 1\)/);
  });
});
