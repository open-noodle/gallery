import { factory } from '#test/common/factories.ts';
import { placeholderImage } from '#test/common/helpers.ts';
import { test as base, expect } from '#test/medium/fixtures.ts';
import { Mock } from '#test/medium/mocks/mock.ts';
import { FaceReviewKind, type FaceReviewQuestionDto } from '@immich/sdk';
import type { Page } from '@playwright/test';

// What fits depends on the width of the words, so these run in English instead of the translation keys of the
// shared page, in a context of their own.
const test = base.extend<{ english: { page: Page; mock: Mock } }>({
  english: async ({ browser, baseURL }, use, testInfo) => {
    const context = await browser.newContext({ baseURL, serviceWorkers: 'block', reducedMotion: 'reduce' });
    const mock = new Mock(context);
    const page = await context.newPage();
    mock.data.serverFeatures.faceReview = true;
    const teardown = await mock.setup({ page, baseURL });
    await use({ page, mock });
    await teardown({ passed: testInfo.status === 'passed' });
    await context.close();
  },
});

const names = ['Anna', 'Ben', 'Cara'];
const addPeople = (mock: Mock) => mock.data.addPeople(names.map((name) => factory.person({ name })));

for (const [width, height] of [
  [1920, 1000],
  [1440, 900],
  [1280, 680],
  [1024, 768],
  [1023, 768],
  [900, 700],
  [850, 700],
  [768, 1024],
  [640, 800],
  [390, 800],
  [375, 600],
]) {
  // the German title and button are wider than the English ones
  for (const [lang, titleText] of [
    ['en', 'People'],
    ['de', 'Personen'],
  ]) {
    test(`the People title is not cut off at ${width} px (${lang})`, async ({ english: { page, mock } }) => {
      addPeople(mock);
      await page.addInitScript((lang) => {
        // the blank page at the end of a test has no storage
        if (location.origin !== 'null') {
          localStorage.setItem('lang', lang);
        }
      }, lang);
      await page.setViewportSize({ width, height });
      await page.goto('/people');

      const title = page.getByTestId('page-header');
      await expect(title).toHaveText(titleText);
      const menu = page.getByRole('button', { name: /^Men[uü]$/ });
      await expect(menu).toBeInViewport({ ratio: 1 });
      // more than the box can hold is shortened to an ellipsis
      expect(await title.evaluate((element) => element.scrollWidth - element.clientWidth)).toBeLessThanOrEqual(0);

      // Review faces stays a button where there is room, and is in the menu where there is not.
      await expect(page.getByTestId('face-review-link')).toHaveCount(width < 1024 ? 0 : 1);
      await menu.click();
      const entry = (href: string) => page.locator(`[role=menuitem][href="${href}"]`);
      await expect(entry('/people/review')).toHaveCount(width < 1024 ? 1 : 0);
      await expect(entry('/people/manage')).toBeInViewport({ ratio: 1 });
    });
  }
}

test('the People menu works with the keyboard', async ({ english: { page, mock } }) => {
  addPeople(mock);
  await page.goto('/people');
  const button = page.getByRole('button', { name: 'Menu', exact: true });

  await button.focus();
  await page.keyboard.press('Enter');
  await expect(button).toHaveAttribute('aria-expanded', 'true');
  await page.keyboard.press('Escape');
  await expect(button).toHaveAttribute('aria-expanded', 'false');
  await expect(button).toBeFocused();

  await page.keyboard.press('ArrowUp');
  // up from the button is the last entry
  const id = await page.getByRole('menuitem', { name: 'Show & hide people' }).getAttribute('id');
  await expect(page.getByRole('menu', { name: 'Menu' })).toHaveAttribute('aria-activedescendant', id!);
  await page.keyboard.press('Enter');
  await expect(page).toHaveURL('/people/manage');
});

const question: FaceReviewQuestionDto = {
  id: '00000000-0000-4000-8000-000000000001',
  kind: FaceReviewKind.Group,
  photoCount: 12,
  hasMatch: true,
  people: names.map((name, index) => ({
    id: `00000000-0000-4000-8000-00000000001${index}`,
    name,
    updatedAt: '2026-01-01T00:00:00.000Z',
  })),
  faces: Array.from({ length: 6 }, (_, index) => ({
    assetFaceId: `00000000-0000-4000-8000-00000000002${index}`,
    assetId: `00000000-0000-4000-8000-00000000003${index}`,
    imageWidth: 100,
    imageHeight: 100,
    boundingBoxX1: 10,
    boundingBoxY1: 10,
    boundingBoxX2: 40,
    boundingBoxY2: 40,
  })),
};

const questions = [question, { ...question, id: '00000000-0000-4000-8000-000000000002' }];
const openReview = async (page: Page, mock: Mock) => {
  mock.api.on({
    getFaceReviewQuestions: () => ({ json: { enabled: true, total: questions.length, questions } }),
    getAssetFaceThumbnail: () => ({ body: placeholderImage(undefined, 'face'), contentType: 'image/svg+xml' }),
  });
  await page.goto('/people/review');
  await expect(page.getByTestId('face-review-question')).toBeVisible();
};

for (const [width, height] of [
  [1920, 1000],
  [1440, 900],
  [1300, 850],
  [1440, 780],
  [1280, 680],
  [390, 800],
  [390, 660],
  [375, 600],
]) {
  test(`the answers cover nothing at ${width}x${height}`, async ({ english: { page, mock } }) => {
    await page.setViewportSize({ width, height });
    await openReview(page, mock);

    const check = async () => {
      const others = page.getByTestId('face-review-other');
      await expect(others).toHaveCount(2);
      for (const element of [others.first(), others.last(), page.getByTestId('face-review-skip')]) {
        await expect(element).toBeInViewport({ ratio: 1 });
      }
      const bar = (await page.getByTestId('face-review-actions').boundingBox())!;
      const faces = (await page.getByTestId('face-review-question').boundingBox())!;
      expect(bar.y - (faces.y + faces.height)).toBeGreaterThanOrEqual(0);
    };

    await check();
    // the note about unsaved answers takes up to two lines
    await page.getByTestId('face-review-same').click();
    await check();
    await page.getByTestId('face-review-undo').click();
  });
}

test('says where to find the question when saving fails on the way out', async ({ english: { page, mock } }) => {
  await openReview(page, mock);
  mock.api.on({ saveFaceReviewAnswers: () => ({ status: 500, json: { message: 'No', statusCode: 500 } }) });

  await page.getByTestId('face-review-same').click();
  await page.getByRole('button', { name: 'Back', exact: true }).click();

  await expect(page).toHaveURL('/people');
  await expect(page.getByText('1 answer could not be saved. You will be asked again in Review faces.')).toBeVisible();
  expect(mock.api.saveFaceReviewAnswers).toHaveBeenCalled();
  expect(mock.logger.error).toHaveBeenCalledWith(/500/);
});
