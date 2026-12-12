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

const otherHolder = { id: 'a7d1f0a4-5c27-4d5a-8f0e-1d3b9f1c2e44', name: 'Jordan Lee', email: 'jordan@example.com' };
const candidate = { id: '6f3c2b1a-9e8d-4c7b-a6f5-e4d3c2b1a098', name: 'Sam Patel', email: 'sam@example.com' };

test('a super-administrator enters, corrects a photo date, manages the role and exits', async ({ page }) => {
  let existingDate = photo.dateTimeOriginal;
  let exited = false;
  let holders = [{ ...otherHolder, createdAt: '2026-01-01T00:00:00.000Z', grantedByName: null, active: true }];
  let candidates = [candidate];
  const roleCalls: string[] = [];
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
    if (path === `${api}/roles`) {
      return route.fulfill({ json: { holders, candidates } });
    }
    if (path === `${api}/roles/${candidate.id}` && request.method() === 'PUT') {
      roleCalls.push('grant');
      holders = [
        ...holders,
        { ...candidate, createdAt: '2026-02-01T00:00:00.000Z', grantedByName: 'Me', active: true },
      ];
      candidates = [];
      return route.fulfill({ json: { changed: true } });
    }
    if (path === `${api}/roles/${otherHolder.id}` && request.method() === 'DELETE') {
      roleCalls.push('revoke');
      holders = holders.filter(({ id }) => id !== otherHolder.id);
      return route.fulfill({ json: { changed: true } });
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

  const roles = page.getByRole('region', { name: 'super_administration.roles' });
  await expect(roles.getByText(otherHolder.email, { exact: false })).toBeVisible();
  await roles.getByLabel('super_administration.grant_label').selectOption(candidate.id);
  await roles.getByRole('button', { name: 'super_administration.grant' }).click();
  await expect(roles.getByText(candidate.email, { exact: false })).toBeVisible();
  await roles.getByRole('button', { name: 'super_administration.revoke_from' }).first().click();
  await expect(roles.getByText(otherHolder.email, { exact: false })).toHaveCount(0);
  expect(roleCalls).toEqual(['grant', 'revoke']);
  await page.getByRole('button', { name: 'super_administration.exit' }).click();
  await expect(page.getByLabel('super_administration.access_key')).toBeVisible();
  await expect(page.getByText(photo.originalFileName)).toHaveCount(0);
  await expect.poll(() => exited).toBe(true);
});
