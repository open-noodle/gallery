import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import { restoreViewport } from '#test/medium/gallery/viewport.ts';

test.afterEach(restoreViewport);

for (const width of [1280, 1024, 390]) {
  test(`the People menu holds its entries at ${width} px and leaves the title alone`, async ({ page, data }) => {
    data.addPeople(factory.person({ name: 'Anna' }));
    await page.setViewportSize({ width, height: 800 });
    await page.goto('/people');
    await expect(page.getByTestId('page-header')).toBeInViewport({ ratio: 1 });

    await page.getByRole('button', { name: 'menu', exact: true }).click();

    await expect(page.getByRole('menuitem')).toHaveText(['filter_unidentified_people', 'show_and_hide_people']);
    await expect(page.getByRole('menuitem').last()).toHaveAttribute('href', '/people/manage');
  });
}

test('the People menu opens the unidentified people with the keyboard', async ({ page, data }) => {
  data.addPeople(factory.person({ name: 'Anna' }));
  await page.goto('/people');

  await page.getByRole('button', { name: 'menu', exact: true }).focus();
  await page.keyboard.press('ArrowDown');
  await page.keyboard.press('Enter');

  await expect(page).toHaveURL(/\/photos\?unidentified=true/);
});
