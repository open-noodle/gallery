import { Route } from '#lib/route.ts';
import { factory } from '#test/common/factories.ts';
import type { App } from '#test/medium/app.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import type { AssetResponseDto } from '@immich/sdk';
import type { CDPSession, Page } from '@playwright/test';

// A hovered timeline photo lifts out of the grid (lib/gallery/motion/thumbnail-lift.ts and motion.css). Those rules
// reach into upstream's timeline by selector, so only the real timeline shows whether they still match it.
const photos = (date: string, count: number) =>
  Array.from({ length: count }, (_, index) =>
    factory.asset({ fileCreatedAt: `${date}T12:00:${59 - index}.000Z`, width: 1500, height: 1000 }),
  );

/** Hovers a photo, waits for the lift to finish, and reports what of it is cut off and which dates it touches. */
const lift = async (page: Page, app: App, asset: AssetResponseDto) => {
  const thumbnail = app.timeline.thumbnail(asset);
  await thumbnail.hover();
  await page.evaluate(() => Promise.all(document.getAnimations().map((animation) => animation.finished)));

  return thumbnail.evaluate((element) => {
    const frame = element.getBoundingClientRect();
    const photo = element.firstElementChild!.getBoundingClientRect();
    const x = photo.left + photo.width / 2;
    const y = photo.top + photo.height / 2;
    // Hit testing honours clipping: a cut-off edge finds whatever is behind it.
    const edges = {
      left: [photo.left + 1.5, y],
      right: [photo.right - 1.5, y],
      top: [x, photo.top + 1.5],
      bottom: [x, photo.bottom - 1.5],
    };
    const cutOff = Object.entries(edges)
      .filter(([, [left, top]]) => document.elementFromPoint(left, top)?.closest('[data-asset]') !== element)
      .map(([edge]) => edge);

    const coveredDates = [...document.querySelectorAll('[data-testid="timeline-day"] span[title]')]
      .filter((title) => {
        const range = document.createRange();
        range.selectNodeContents(title);
        const text = range.getBoundingClientRect();
        return text.left < photo.right && text.right > photo.left && text.top < photo.bottom && text.bottom > photo.top;
      })
      .map((title) => title.textContent.trim());

    const days = [...document.querySelectorAll('[data-testid="timeline-day"]')];
    const movedDays = days.filter((day) => getComputedStyle(day.firstElementChild!).translate !== 'none');
    const movedOwnDate = movedDays.some((day) => day.contains(element));

    return {
      grown: photo.width / frame.width,
      cutOff,
      coveredDates,
      movedOwnDate,
      movedOtherDates: movedDays.length - (movedOwnDate ? 1 : 0),
    };
  });
};

const clean = { cutOff: [], coveredDates: [], movedOtherDates: 0 };

test.describe('hovering a timeline photo', () => {
  test.beforeEach(({ page }) => page.emulateMedia({ reducedMotion: 'no-preference' }));
  test.afterEach(({ page }) => page.emulateMedia({ reducedMotion: 'reduce' }));

  test('lifts the only photo of a day like any other, clear of the dates around it', async ({ page, data, app }) => {
    const [first] = photos('2026-07-20', 1);
    const [beside] = photos('2026-07-19', 1);
    const group = photos('2026-07-10', 6);
    data.addAssets([first, beside, ...group]);
    await page.goto(Route.photos());

    // `first` has a day beside it, `beside` has one on its left, and `group` starts a row below them.
    for (const asset of [first, beside, group[0]]) {
      const { grown, ...rest } = await lift(page, app, asset);
      // A little less where the date beside it is in the way, since that one stays where it is.
      expect(grown).toBeGreaterThan(1.07);
      expect(rest).toEqual({ ...clean, movedOwnDate: true });
    }
  });

  test("leaves the date alone for a photo further along the day's first row", async ({ page, data, app }) => {
    const group = photos('2026-07-10', 6);
    data.addAssets(group);
    await page.goto(Route.photos());

    const { grown, ...rest } = await lift(page, app, group[1]);
    expect(grown).toBeCloseTo(1.1);
    expect(rest).toEqual({ ...clean, movedOwnDate: false });
  });

  test('lets the date back down when the hovered photo is selected', async ({ page, data, app }) => {
    const [asset] = photos('2026-07-20', 1);
    data.addAssets(asset);
    await page.goto(Route.photos());
    const header = page.getByTestId('timeline-day').locator('> div').first();

    await app.timeline.thumbnail(asset).hover();
    await expect(header).not.toHaveCSS('translate', 'none');
    await app.timeline.select(asset);
    await expect(app.timeline.selected).toHaveCount(1);
    await expect(header).toHaveCSS('translate', 'none');
  });

  test('is not cut off at the end of a month', async ({ page, data, app }) => {
    const july = photos('2026-07-10', 2);
    const june = photos('2026-06-10', 6);
    data.addAssets([...july, ...june]);
    await page.goto(Route.photos());

    expect(await lift(page, app, july[0])).toMatchObject(clean);
    expect(await lift(page, app, july[1])).toMatchObject(clean);
  });

  test('stays clear of the dates at the top and bottom of the view', async ({ page, data, app }) => {
    const days = ['20', '16', '12', '08', '04'].map((day) => photos(`2026-07-${day}`, 2));
    data.addAssets(days.flat());
    await page.goto(Route.photos());
    const asset = days[2][0];
    await app.timeline.thumbnail(days[0][0]).waitFor();

    for (const edge of ['top', 'bottom'] as const) {
      await expect(async () => {
        await app.timeline.grid.evaluate(
          (grid, { id, edge }) => {
            const view = grid.getBoundingClientRect();
            const photo = grid.querySelector(`[data-asset="${CSS.escape(id)}"]`)?.getBoundingClientRect();
            grid.scrollTop += photo ? photo[edge] - view[edge] : view.height / 2;
          },
          { id: asset.id, edge },
        );
        await (edge === 'top' ? app.timeline.expectAtTop(asset) : app.timeline.expectAtBottom(asset));
      }).toPass();

      const { grown, ...rest } = await lift(page, app, asset);
      expect(grown).toBeGreaterThan(1.03);
      expect(rest).toMatchObject(clean);
    }
  });
});

test.describe('touching a timeline photo', () => {
  let device: CDPSession;
  test.beforeEach(async ({ page }) => {
    await page.emulateMedia({ reducedMotion: 'no-preference' });
    // `isMobile` belongs to the browser context, which the tests share: turn the page into a phone and back instead.
    device = await page.context().newCDPSession(page);
    await device.send('Emulation.setTouchEmulationEnabled', { enabled: true });
    await device.send('Emulation.setDeviceMetricsOverride', {
      width: 390,
      height: 844,
      deviceScaleFactor: 1,
      mobile: true,
    });
  });
  test.afterEach(async ({ page }) => {
    await device.send('Emulation.clearDeviceMetricsOverride');
    await device.send('Emulation.setTouchEmulationEnabled', { enabled: false });
    await device.detach();
    await page.emulateMedia({ reducedMotion: 'reduce' });
  });

  test('leaves the photo and the date still', async ({ page, data, app }) => {
    const [asset] = photos('2026-07-20', 1);
    data.addAssets(asset);
    await page.goto(Route.photos());

    expect(await page.evaluate(() => matchMedia('(hover: hover)').matches)).toBe(false);
    const { grown, ...rest } = await lift(page, app, asset);
    // The browser does count the photo as hovered, as it does under a finger.
    expect(await app.timeline.thumbnail(asset).evaluate((element) => element.matches(':hover'))).toBe(true);
    expect(grown).toBe(1);
    expect(rest).toEqual({ ...clean, movedOwnDate: false });
    await expect(app.timeline.thumbnail(asset).locator('> div')).toHaveCSS('box-shadow', 'none');
    // Nor does the circle that selects the whole day open before the date.
    await expect(page.getByTestId('select-day')).toHaveCSS('width', '0px');
  });

  test('selects a whole day from its date', async ({ page, data, app }) => {
    const assets = photos('2026-07-20', 3);
    data.addAssets(assets);
    await page.goto(Route.photos());
    await expect(app.timeline.thumbnail(assets[0])).toBeVisible();

    const tap = async (x: number, y: number) => {
      const touchPoints = [{ x, y }];
      await device.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints });
      await device.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] });
    };
    const circle = page.getByTestId('select-day');
    await expect(circle).toHaveCSS('width', '0px');
    const date = (await page.getByTestId('timeline-day').locator('span[title]').first().boundingBox())!;
    await tap(date.x + 20, date.y + date.height / 2);
    // Its 24 px icon is in view; a long date may squeeze the space beside it.
    await expect.poll(async () => (await circle.boundingBox())!.width).toBeGreaterThanOrEqual(24);

    const box = (await circle.boundingBox())!;
    await tap(box.x + 12, box.y + box.height / 2);
    await expect(page.locator('[data-thumbnail-focus-container][data-selected]')).toHaveCount(assets.length);
  });
});
