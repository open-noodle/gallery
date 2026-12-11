import { Route } from '#lib/route.ts';
import { expect, test } from '#test/medium/fixtures.ts';

const api = '/api/gallery/super-administration';
const token = 'test-super-administration-context';
const photo = {
  id: '38b0b9e1-cf90-42a8-9281-2f67ae83c8bf',
  ownerId: '201a7c6b-7a3d-481f-8369-707ccad47bee',
  ownerName: 'Casey Rivera',
  originalFileName: 'Weekend portrait.jpg',
  visibility: 'timeline',
  dateTimeOriginal: '2023-07-14T11:35:00.000Z',
  fileCreatedAt: '2023-07-14T11:35:00.000Z',
  timeZone: 'UTC',
};

test('an ordinary administrator has no preview navigation and a direct visit is unavailable', async ({ page }) => {
  await page.goto(Route.superAdministration());
  await expect(page.getByText('super_administration.unavailable')).toBeVisible();
  await expect(page.getByRole('link', { name: 'super_administration.title' })).toHaveCount(0);
});

test('a selected administrator enters, corrects a photo date and exits the preview', async ({ page }) => {
  let existingDate = photo.dateTimeOriginal;
  let exited = false;
  await page.route(`**${api}/**`, async (route) => {
    const request = route.request();
    const path = new URL(request.url()).pathname;
    if (path === `${api}/status`) {
      return route.fulfill({ json: { available: true } });
    }
    if (path === `${api}/context` && request.method() === 'POST') {
      expect(request.headers()['x-gallery-super-admin-key']).toBe('preview-key');
      return route.fulfill({ json: { token, expiresAt: new Date(Date.now() + 60_000).toISOString() } });
    }
    expect(request.headers()['x-gallery-super-admin-context']).toBe(token);
    if (path === `${api}/photos`) {
      return route.fulfill({ json: { photos: [{ ...photo, dateTimeOriginal: existingDate }], hasMore: false } });
    }
    if (path.endsWith('/thumbnail')) {
      return route.fulfill({ path: '../docs/docs/overview/img/alex-picture.jpeg' });
    }
    if (path === `${api}/photos/${photo.id}/date` && request.method() === 'PUT') {
      const { dateTimeOriginal } = request.postDataJSON() as { dateTimeOriginal: string };
      expect(new Date(dateTimeOriginal).toISOString()).toBe('2024-08-19T09:30:00.000Z');
      existingDate = dateTimeOriginal;
      return route.fulfill({ json: { sidecarQueued: true } });
    }
    expect(path).toBe(`${api}/context`);
    expect(request.method()).toBe('DELETE');
    exited = true;
    return route.fulfill({ status: 204 });
  });

  await page.goto(Route.superAdministration());
  await expect(page.getByRole('link', { name: 'super_administration.title' })).toBeVisible();
  await expect(page.getByText(photo.originalFileName)).toHaveCount(0);
  await page.getByLabel('super_administration.access_key').fill('preview-key');
  await page.getByRole('button', { name: 'super_administration.enter' }).click();
  await expect(page.getByText('super_administration.active_as')).toBeVisible();
  await page.getByRole('button', { name: `${photo.originalFileName} ${photo.ownerName}` }).click();
  await expect(page.getByText('super_administration.owned_by')).toBeVisible();
  await page.getByLabel('date_time_original').fill('2024-08-19T09:30');
  await page.getByRole('button', { name: 'super_administration.save_date' }).click();
  await expect(page.getByText('super_administration.saved')).toBeVisible();
  await page.getByRole('button', { name: 'super_administration.exit' }).click();
  await expect(page.getByLabel('super_administration.access_key')).toBeVisible();
  await expect(page.getByText(photo.originalFileName)).toHaveCount(0);
  await expect.poll(() => exited).toBe(true);
});
