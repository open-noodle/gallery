import { Route } from '#lib/route.ts';
import { expect, test } from '#test/medium/fixtures.ts';

const api = '/api/gallery/super-administration';

test('an ordinary administrator has no super-administration navigation and a direct visit is unavailable', async ({
  page,
}) => {
  await page.goto(Route.superAdministration());
  await expect(page.getByText('super_administration.unavailable')).toBeVisible();
  await expect(page.getByRole('link', { name: 'super_administration.title' })).toHaveCount(0);
});

test('while nobody holds the role, an administrator reads how the server operator grants it', async ({ page }) => {
  await page.route(`**${api}/status`, (route) => route.fulfill({ json: { available: false, configured: false } }));
  await page.goto(Route.superAdministration());
  await expect(page.getByRole('link', { name: 'super_administration.title' })).toBeVisible();
  const setup = page.getByRole('region', { name: 'super_administration.setup_title' });
  await expect(setup).toBeVisible();
  await expect(setup.getByText('immich-admin grant-super-admin', { exact: false })).toBeVisible();
});

test('an older server that does not say whether anyone holds the role shows no setup', async ({ page }) => {
  await page.route(`**${api}/status`, (route) => route.fulfill({ json: { available: false } }));
  await page.goto(Route.superAdministration());
  await expect(page.getByText('super_administration.unavailable')).toBeVisible();
  await expect(page.getByRole('region', { name: 'super_administration.setup_title' })).toHaveCount(0);
  await expect(page.getByRole('link', { name: 'super_administration.title' })).toHaveCount(0);
});

const operatorHolder = { id: 'a7d1f0a4-5c27-4d5a-8f0e-1d3b9f1c2e44', name: 'Jordan Lee', email: 'jordan@example.com' };
const candidate = { id: '6f3c2b1a-9e8d-4c7b-a6f5-e4d3c2b1a098', name: 'Sam Patel', email: 'sam@example.com' };
const owner = { id: '201a7c6b-7a3d-481f-8369-707ccad47bee', name: 'Casey Rivera', email: 'casey@example.com' };
const space = {
  id: '3d0f6e2a-1b4c-4e8d-9a7f-5c6b4a3d2e1f',
  name: 'Rivera family',
  createdAt: '2026-01-01T00:00:00.000Z',
  ownerName: owner.name,
  memberCount: 3,
  isMember: false,
};
const assetId = '8e7d6c5b-4a39-4281-9f0e-1d2c3b4a5f6e';
const activity = [
  {
    id: 'c1b2a3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d',
    operation: 'asset.update',
    details: { fields: ['dateTimeOriginal'] },
    createdAt: '2026-02-02T10:00:00.000Z',
    actorId: operatorHolder.id,
    actorName: operatorHolder.name,
    ownerId: owner.id,
    ownerName: owner.name,
    memberName: null,
    albumName: null,
    targetId: assetId,
    targetType: 'asset',
    targetName: 'camera-clock.jpg',
  },
];

test('a super-administrator opens a user library or a Space, reads the activity log, and grants and revokes the roles they granted', async ({
  page,
}) => {
  let holders = [
    {
      ...operatorHolder,
      createdAt: '2026-01-01T00:00:00.000Z',
      grantedByName: null,
      grantedByOperator: true,
      canRevoke: false,
      active: true,
    },
  ];
  let candidates = [candidate];
  const roleCalls: string[] = [];
  await page.route('**/api/admin/users**', (route) =>
    route.fulfill({ json: [{ ...owner, status: 'active', isAdmin: false, deletedAt: null }] }),
  );
  await page.route(`**${api}/**`, async (route) => {
    const request = route.request();
    const path = new URL(request.url()).pathname;
    expect(request.headers()['x-gallery-super-admin-key']).toBeUndefined();
    if (path === `${api}/status`) {
      return route.fulfill({ json: { available: true, configured: true } });
    }
    if (path === `${api}/spaces`) {
      return route.fulfill({ json: [space] });
    }
    if (path === `${api}/activity`) {
      return route.fulfill({ json: activity });
    }
    if (path === `${api}/roles`) {
      return route.fulfill({ json: { holders, candidates } });
    }
    if (path === `${api}/roles/${candidate.id}` && request.method() === 'PUT') {
      roleCalls.push('grant');
      holders = [
        ...holders,
        {
          ...candidate,
          createdAt: '2026-02-01T00:00:00.000Z',
          grantedByName: 'Me',
          grantedByOperator: false,
          canRevoke: true,
          active: true,
        },
      ];
      candidates = [];
      return route.fulfill({ json: { changed: true } });
    }
    expect(path).toBe(`${api}/roles/${candidate.id}`);
    expect(request.method()).toBe('DELETE');
    roleCalls.push('revoke');
    holders = holders.filter(({ id }) => id !== candidate.id);
    candidates = [candidate];
    return route.fulfill({ json: { changed: true } });
  });

  await page.goto(Route.superAdministration());
  await expect(page.getByRole('link', { name: 'super_administration.title' })).toBeVisible();
  await expect(page.getByText('super_administration.active')).toBeVisible();
  await expect(page.getByRole('link', { name: 'super_administration.browse_library' })).toHaveAttribute(
    'href',
    Route.superAdministrationLibrary({ id: owner.id }),
  );

  // Every Space opens in the ordinary Space pages.
  const spaces = page.getByRole('region', { name: 'super_administration.spaces' });
  await expect(spaces.getByRole('link', { name: 'super_administration.open_space' })).toHaveAttribute(
    'href',
    Route.viewSpace({ id: space.id }),
  );
  // The activity log names what changed and links to it.
  const log = page.getByRole('region', { name: 'super_administration.activity_title' });
  await expect(log.getByText(operatorHolder.name)).toBeVisible();
  await expect(log.getByRole('link', { name: 'camera-clock.jpg' })).toHaveAttribute(
    'href',
    Route.viewAsset({ id: assetId }),
  );

  const roles = page.getByRole('region', { name: 'super_administration.roles' });
  await expect(roles.getByText(operatorHolder.email, { exact: false })).toBeVisible();
  // An operator grant is revoked only through the server CLI.
  await expect(roles.getByRole('button', { name: 'super_administration.revoke_from' })).toHaveCount(0);
  await roles.getByLabel('super_administration.grant_label').selectOption(candidate.id);
  await roles.getByRole('button', { name: 'super_administration.grant' }).click();
  await expect(roles.getByText(candidate.email, { exact: false })).toBeVisible();
  await roles.getByRole('button', { name: 'super_administration.revoke_from' }).click();
  await expect(roles.getByRole('button', { name: 'super_administration.revoke_from' })).toHaveCount(0);
  await expect(roles.getByRole('option', { name: `${candidate.name} (${candidate.email})` })).toHaveCount(1);
  await expect(roles.getByText(operatorHolder.email, { exact: false })).toBeVisible();
  expect(roleCalls).toEqual(['grant', 'revoke']);
});
