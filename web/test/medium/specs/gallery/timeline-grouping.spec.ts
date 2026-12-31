import { Route } from '#lib/route.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import { restoreViewport } from '#test/medium/gallery/viewport.ts';
import { DateTime } from 'luxon';

// Gallery's timeline grouping (years, months, days), served by the bucketSize handlers in gallery/time-buckets.ts.
test.describe('timeline grouping', () => {
  test.afterEach(restoreViewport);

  test('zooms from years to months to days without temporal chips on Photos', async ({ page, data }) => {
    data.addTimeline({ years: 2 });
    await page.goto(Route.photos());
    await expect(page.getByTestId('timeline-grouping-day')).toHaveAttribute('aria-pressed', 'true');

    await page.getByTestId('timeline-grouping-year').click();
    const firstYearCard = page.getByTestId('timeline-bucket-card').first();
    await expect(firstYearCard).toBeVisible();
    await firstYearCard.click();

    await expect(page.getByTestId('timeline-grouping-month')).toHaveAttribute('aria-pressed', 'true');
    await expect(page.getByTestId('active-filters-bar')).not.toBeVisible();
    expect(page.url()).not.toContain('selectedYear');

    // The name opens the month; the photos beside it open themselves.
    await page.getByTestId('timeline-bucket-card-title').first().click();

    await expect(page.getByTestId('timeline-grouping-day')).toHaveAttribute('aria-pressed', 'true');
    await expect(page.locator('[data-thumbnail-focus-container]').first()).toBeVisible();
    await expect(page.getByTestId('active-filters-bar')).not.toBeVisible();
    expect(page.url()).not.toContain('selectedMonth');
  });

  test('zooms an old month into the full timeline at that month instead of staying at the top', async ({
    page,
    data,
    app,
  }) => {
    const assets = data.addTimeline({ years: 3 });
    // The newest photo of the oldest year: zooming that year anchors Months at its newest month.
    const year = (iso: string) => DateTime.fromISO(iso, { zone: 'utc' }).year;
    const oldestYear = year(assets.at(-1)!.fileCreatedAt);
    const target = assets.find((asset) => year(asset.fileCreatedAt) === oldestYear)!;
    const taken = DateTime.fromISO(target.fileCreatedAt, { zone: 'utc' });

    await page.goto(Route.photos());
    await page.getByTestId('timeline-grouping-year').click();
    const grid = page.locator('#asset-grid');
    await grid.evaluate((element) => {
      element.scrollTop = element.scrollHeight;
      element.dispatchEvent(new Event('scroll', { bubbles: true }));
    });

    const yearCard = page.getByTestId('timeline-bucket-card').filter({ hasText: String(taken.year) });
    await expect(yearCard).toBeVisible();
    await yearCard.click();
    await expect(page.getByTestId('timeline-grouping-month')).toHaveAttribute('aria-pressed', 'true');

    // Zooming the year anchors Months at that year within the full, unscoped archive.
    await page
      .getByTestId('timeline-bucket-card')
      .filter({ hasText: taken.setLocale('en-US').toFormat('LLLL yyyy') })
      .getByTestId('timeline-bucket-card-title')
      .click();

    await expect(page.getByTestId('timeline-grouping-day')).toHaveAttribute('aria-pressed', 'true');
    await expect(page.getByTestId('active-filters-bar')).not.toBeVisible();
    expect(page.url()).not.toContain('selectedYear');
    expect(page.url()).not.toContain('selectedMonth');
    await expect.poll(() => grid.evaluate((element) => element.scrollTop)).toBeGreaterThan(0);
    await expect(app.timeline.thumbnail(target)).toBeInViewport();
  });

  test('points out the month of a clicked bar, and the photo clicked on that month', async ({ page, data }) => {
    data.addTimeline({ years: 3 });
    await page.goto(Route.photos());
    await page.getByTestId('timeline-grouping-year').click();

    const oldestBar = page
      .getByTestId('timeline-bucket-card')
      .last()
      .getByTestId(/^overview-bar-\d+$/)
      .first();
    const name = await oldestBar.getAttribute('aria-label');
    await oldestBar.click();

    const ring = page.getByTestId('overview-ring');
    const month = page.locator('[data-period-month]').filter({ has: ring });
    await expect(month).toBeInViewport({ ratio: 0.9 });
    await expect(month.getByTestId('timeline-bucket-card-title')).toHaveText(name!.split(',', 1)[0]);

    const photo = month.getByTestId('overview-photo').last();
    const id = await photo.getAttribute('data-photo-id');
    await photo.click();
    await expect(page.locator(`[data-asset="${id}"]`).filter({ has: ring })).toBeInViewport({ ratio: 1 });
    await expect(ring).toBeHidden();
    await expect(page.getByTestId('timeline-grouping-day')).toHaveAttribute('aria-pressed', 'true');
  });

  test('opens a month without waiting for the list of days or for its photos', async ({ page, data }) => {
    data.addTimeline({ years: 2 });
    await page.emulateMedia({ reducedMotion: 'no-preference' });
    await page.goto(Route.photos());
    await page.getByTestId('timeline-grouping-month').click();
    const photo = page.getByTestId('overview-photo').nth(1);
    await expect(photo).toBeVisible();
    await expect(page.locator('.gallery-held-view')).toHaveCount(0);

    const month = page.waitForRequest(/\/timeline\/bucket\?/);
    await page.route(/\/timeline\/buckets\?/, async (route) => {
      await month;
      await route.fallback();
    });
    await page.route(/\/thumbnail/, () => {});
    // Frames drawn between the photos being laid out and the zoom: time says little on a busy machine.
    const wait = page.evaluate(
      () =>
        new Promise<number>((resolve) => {
          let frames = 0;
          const watch = () => {
            const grid = document.querySelector('#asset-grid');
            if (document.querySelector('.gallery-held-view') && grid?.querySelector('[data-asset]')) {
              if (grid.getAnimations().length > 0) {
                resolve(frames);
                return;
              }
              frames++;
            }
            requestAnimationFrame(watch);
          };
          watch();
        }),
    );
    await photo.click();

    expect(await wait).toBeLessThan(15);
    await expect(page.locator('.gallery-held-view')).toHaveCount(0);
  });

  test('takes no clicks for the view it is still loading, and opens without the photos of its cards', async ({
    page,
    data,
  }) => {
    data.addTimeline({ years: 2 });
    await page.emulateMedia({ reducedMotion: 'no-preference' });
    await page.goto(Route.photos());
    await page.getByTestId('timeline-grouping-year').click();
    const year = page.getByTestId('timeline-bucket-card').first();
    await expect(year).toBeVisible();
    const held = page.locator('.gallery-held-view');
    await expect(held).toHaveCount(0);

    await page.route(/\/timeline\/bucket-highlights/, () => {});
    const { x, y, width, height } = (await year.boundingBox())!;
    const point = { x: x + width / 2, y: y + height / 2 };
    // Whether a click would reach a month while the years still cover it.
    const isReached = page.evaluate(
      ({ x, y }) =>
        new Promise<boolean>((resolve) => {
          const watch = () => {
            const grid = document.querySelector('#asset-grid')!;
            const isHeld = document.querySelector('.gallery-held-view') && grid.getAnimations().length === 0;
            if (
              isHeld &&
              document.querySelector('#asset-grid [data-grouping="month"] [data-testid="timeline-bucket-card"]')
            ) {
              resolve(grid.contains(document.elementFromPoint(x, y)));
              return;
            }
            requestAnimationFrame(watch);
          };
          watch();
        }),
      point,
    );
    await page.mouse.click(point.x, point.y);
    expect(await isReached).toBe(false);

    await expect(held).toHaveCount(0, { timeout: 3500 });
    await expect(page.getByTestId('timeline-grouping-month')).toHaveAttribute('aria-pressed', 'true');
    await expect(page.getByTestId('timeline-bucket-card').first()).toBeVisible();
  });

  test('changes how many cards share a row, and remembers it', async ({ page, data }) => {
    data.addTimeline({ years: 2 });
    await page.goto(Route.photos());
    await page.getByTestId('timeline-grouping-month').click();
    const overview = page.getByTestId('timeline-representative-buckets');
    await expect(overview).toHaveAttribute('data-columns', '1');

    await page.getByTestId('overview-size-smaller').click();
    await page.getByTestId('overview-size-smaller').click();
    await expect(overview).toHaveAttribute('data-columns', '3');

    await page.reload();
    await page.getByTestId('timeline-grouping-month').click();
    await expect(overview).toHaveAttribute('data-columns', '3');
  });

  test('shows as much of the card size control as the toolbar has room for', async ({ page, data }) => {
    data.addTimeline({ years: 2 });
    await page.goto(Route.photos());
    await page.getByTestId('timeline-grouping-month').click();
    await page.getByTestId('expand-panel-btn').or(page.getByTestId('collapse-panel-btn')).first().waitFor();

    await page.getByTestId('filter-toolbar-reopen').getByRole('button').click();
    const toolbar = page.getByTestId('filter-toolbar-root');
    // Room and controls read together: the sidebar and the panel are still easing to their widths after a resize.
    const read = () =>
      toolbar.evaluate((element) => {
        const { paddingInlineStart, paddingInlineEnd } = getComputedStyle(element);
        const px = (length: string) => Number(length.replace('px', ''));
        const room = element.clientWidth - px(paddingInlineStart) - px(paddingInlineEnd);
        const isShown = (testId: string) =>
          (element.querySelector(`:scope [data-testid="${CSS.escape(testId)}"]`)?.getClientRects().length ?? 0) > 0;
        const [buttons, slider] = [isShown('overview-size-smaller'), isShown('overview-size-slider')];
        return { buttons, slider, fits: buttons === room >= 448 && slider === room >= 768 };
      });

    for (const [width, buttons, slider] of [
      [768, false, false],
      [1024, true, false],
      [1600, true, true],
    ] as const) {
      await page.setViewportSize({ width, height: 800 });
      await expect.poll(read).toEqual({ buttons, slider, fits: true });
    }
  });

  test('changes the size of the photos in All, and remembers it', async ({ page, data }) => {
    data.addTimeline({ years: 2 });
    await page.setViewportSize({ width: 1600, height: 900 });
    await page.goto(Route.photos());
    const photo = page.locator('#asset-grid [data-asset]').first();
    const height = () => photo.evaluate((element) => element.getBoundingClientRect().height);
    await photo.waitFor();
    const before = await height();

    await page.getByTestId('overview-size-smaller').click();
    await expect.poll(height).toBeLessThan(before * 0.85);

    await page.reload();
    await photo.waitFor();
    expect(await height()).toBeLessThan(before * 0.85);
  });

  test('keeps the photo in the middle in place when the size changes far down', async ({ page, data }) => {
    // Long days: the photos on screen before and after have few in common.
    data.addTimeline({
      months: [6, 5, 4].map((month) => ({ year: 2024, month, distribution: 'very-dense', pattern: 'single-day' })),
    });
    await page.setViewportSize({ width: 1440, height: 900 });
    await page.goto(Route.photos());
    const grid = page.locator('#asset-grid');
    await expect(page.locator('[data-asset]').first()).toBeVisible();
    const middles = () =>
      grid.evaluate((element) => {
        const { top, height } = element.getBoundingClientRect();
        return Object.fromEntries(
          [...element.querySelectorAll<HTMLElement>('[data-asset]')]
            .map((photo) => ({ id: photo.dataset.asset!, rect: photo.getBoundingClientRect() }))
            .filter(({ rect }) => rect.bottom > top && rect.top < top + height)
            .map(({ id, rect }) => [id, rect.top + rect.height / 2 - top]),
        );
      });
    /** How far the photo that moved least has moved; nothing in common when undefined. */
    const moved = async (before: Record<string, number>) => {
      const now = await middles();
      const seen = new Set(Object.keys(before));
      const shared = Object.keys(now).filter((id) => seen.has(id));
      return shared.length > 0 ? Math.min(...shared.map((id) => Math.abs(now[id] - before[id]))) : undefined;
    };

    for (const top of [1200, 2000, 3000]) {
      await grid.evaluate((element, top) => element.scrollTo({ top }), top);
      for (const button of ['overview-size-larger', 'overview-size-smaller']) {
        await expect.poll(async () => Object.keys(await middles()).length).toBeGreaterThan(0);
        const before = await middles();
        await page.getByTestId(button).click();
        await expect(page.locator('.gallery-held-view')).toHaveCount(0);
        expect(await moved(before), `${button} at ${top}`).toBeLessThan(3);
      }
    }
  });

  test('zooms under the date scrubber and the floating bar', async ({ page, data }) => {
    data.addTimeline({ years: 2 });
    await page.setViewportSize({ width: 700, height: 900 });
    await page.goto(Route.photos());
    await expect(page.locator('#asset-grid [data-asset]').first()).toBeVisible();
    const bar = page.getByTestId('timeline-mobile-grouping-control-shell');

    for (const button of ['overview-size-larger', 'overview-size-smaller']) {
      // The highest layer of what zooms, read on every frame until the copy of the old view is gone.
      const highest = page.evaluate(
        () =>
          new Promise<number>((resolve) => {
            const layer = (element?: Element | null) => (element && Number(getComputedStyle(element).zIndex)) || 0;
            let highest = 0;
            const read = () => {
              const copy = document.querySelector('#asset-grid ~ div > .gallery-held-view');
              if (!copy && highest > 0) {
                resolve(highest);
                return;
              }
              highest = Math.max(
                highest,
                layer(copy?.parentElement),
                copy ? layer(document.querySelector('#asset-grid')) : 0,
              );
              requestAnimationFrame(read);
            };
            read();
          }),
      );
      await bar.getByTestId(button).click();
      const layerOf = (element: Element) => Number(getComputedStyle(element).zIndex);
      expect(await highest).toBeLessThan(await page.locator('[data-id="scrubber"]').evaluate(layerOf));
      expect(await highest).toBeLessThan(await bar.evaluate(layerOf));
    }
  });

  test('changes the size with the arrow keys', async ({ page, data }) => {
    data.addTimeline({ years: 1 });
    await page.setViewportSize({ width: 1600, height: 900 });
    await page.goto(Route.photos());
    const slider = page.getByTestId('overview-size-slider');
    await expect(slider).toHaveValue('3');
    await slider.focus();
    await page.keyboard.press('ArrowRight');
    await expect(slider).toHaveValue('4');
    await expect(slider).toBeFocused();
  });

  test('hides the card size control while filters are on, and keeps the size', async ({ page, data, api }) => {
    data.setPreferences(factory.preferences({ ratings: { enabled: true } }));
    data.addTimeline({ years: 2 });
    api.on({
      getFilterSuggestions: () => ({
        json: {
          cameraMakes: [],
          countries: [],
          hasAssetsInAlbum: false,
          hasAssetsNotInAlbum: false,
          hasFavorites: false,
          hasUnnamedPeople: false,
          mediaTypes: ['IMAGE', 'VIDEO'],
          people: [],
          ratings: [3, 4, 5],
          tags: [],
        },
      }),
    });
    await page.goto(Route.photos());
    await page.getByTestId('timeline-grouping-month').click();
    const overview = page.getByTestId('timeline-representative-buckets');
    await page.getByTestId('overview-size-smaller').first().click();
    await expect(overview).toHaveAttribute('data-columns', '2');
    await page.getByTestId('filter-toggle-btn').click();
    await page.getByTestId('rating-star-4').click();
    await expect(page.getByTestId('active-chip')).toBeVisible();
    await expect(page.getByTestId('overview-size-control')).toHaveCount(0);
    await expect(overview).toHaveAttribute('data-columns', '2');

    await page.getByTestId('clear-all-btn').click();
    await expect(page.getByTestId('overview-size-smaller').first()).toBeVisible();
    await expect(overview).toHaveAttribute('data-columns', '2');
  });

  test('shows the floating grouping control on mobile browse and hides it under the asset viewer', async ({
    page,
    data,
  }) => {
    data.addTimeline({ years: 1 });
    await page.setViewportSize({ width: 390, height: 844 });
    await page.goto(Route.photos());

    const mobileGroupingControl = page.getByTestId('timeline-mobile-grouping-control-shell');
    await expect(mobileGroupingControl).toBeVisible();
    await expect(mobileGroupingControl.getByTestId('timeline-grouping-day')).toHaveAttribute('aria-pressed', 'true');

    await page.locator('[data-thumbnail-focus-container]').first().click();
    await expect(mobileGroupingControl).not.toBeVisible();
  });
});
