import SpaceMemberManagementSettings from '#lib/gallery/components/admin/space-member-management-settings.svelte';
import type { AdminConfigServerDto } from '@immich/sdk';
import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';

const makeServer = () =>
  ({ spaceEditorsCanAddMembers: false, spaceEditorsCanChangeRoles: false }) as AdminConfigServerDto;

// Settings locked by the config file or an environment variable (per-setting config locks).
const lockedKeys = vi.hoisted(() => new Set<string>());
vi.mock(import('#lib/queries/config-admin.query.js'), async (importOriginal) => ({
  ...(await importOriginal()),
  createAdminConfigField: ((key: () => string | undefined) => ({
    field: undefined,
    get isLocked() {
      const name = key();
      return name !== undefined && lockedKeys.has(name);
    },
  })) as never,
}));

describe('SpaceMemberManagementSettings', () => {
  beforeEach(() => lockedKeys.clear());

  it('renders both switches with their titles', async () => {
    await render(SpaceMemberManagementSettings, { server: makeServer() });
    await expect
      .element(page.getByText('admin.server_space_editors_can_add_members', { exact: true }))
      .toBeInTheDocument();
    await expect
      .element(page.getByText('admin.server_space_editors_can_change_roles', { exact: true }))
      .toBeInTheDocument();
    expect(page.getByRole('switch').elements()).toHaveLength(2);
  });

  it('updates the bound object when toggled', async () => {
    const server = makeServer();
    await render(SpaceMemberManagementSettings, { server });
    const switches = page.getByRole('switch');
    await switches.nth(0).click();
    expect(server.spaceEditorsCanAddMembers).toBe(true);
    expect(server.spaceEditorsCanChangeRoles).toBe(false);
    await switches.nth(1).click();
    expect(server.spaceEditorsCanChangeRoles).toBe(true);
  });

  it('disables each switch that is set outside the database', async () => {
    lockedKeys.add('server.spaceEditorsCanAddMembers');
    lockedKeys.add('server.spaceEditorsCanChangeRoles');
    await render(SpaceMemberManagementSettings, { server: makeServer() });
    const switches = page.getByRole('switch');
    expect(switches.elements()).toHaveLength(2);
    await expect.element(switches.nth(0)).toBeDisabled();
    await expect.element(switches.nth(1)).toBeDisabled();
  });
});
