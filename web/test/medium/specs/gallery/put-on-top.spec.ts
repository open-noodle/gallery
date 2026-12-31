import { Route } from '#lib/route.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';

test('putting a photo on top of its stack says so, and the timeline follows without a reload', async ({
  page,
  data,
  api,
  app,
}) => {
  const stack = factory.stack({ assets: [factory.asset(), factory.asset(), factory.asset()] });
  data.addStacks(stack);
  const [top, second] = stack.assets;
  const button = app.viewer.stack.getByRole('button', { name: 'set_stack_primary_asset', exact: true });
  await page.goto(Route.photos());
  await app.timeline.thumbnail(top).click();
  await app.viewer.waitForAsset(top);
  await expect(app.viewer.stackAssets).toHaveCount(3);
  await expect(button).toHaveCount(0);

  await app.viewer.stackThumbnail(second).click();
  await app.viewer.waitForAsset(second);
  await button.click();

  expect(api.updateStack).toHaveBeenCalledWith({ params: { id: stack.id }, body: { primaryAssetId: second.id } });
  await expect(app.toast('stack_top_photo_updated')).toBeVisible();
  await expect(button).toHaveCount(0);
  await app.viewer.backButton.click();
  await expect(app.viewer.root).not.toBeVisible();
  await expect(app.timeline.thumbnail(second)).toBeVisible();
  await expect(app.timeline.stackIcon(second)).toHaveText('3');
  await expect(app.timeline.thumbnail(top)).toHaveCount(0);
});
