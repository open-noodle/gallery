import PartnerDuplicateSettings from '#lib/gallery/components/admin/partner-duplicate-settings.svelte';
import type { AdminConfigServerDto } from '@immich/sdk';
import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';

const makeServer = () => ({ skipPartnerDuplicates: false }) as AdminConfigServerDto;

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

describe('PartnerDuplicateSettings', () => {
  beforeEach(() => lockedKeys.clear());

  it('renders the switch, off, with its title', async () => {
    await render(PartnerDuplicateSettings, { server: makeServer() });
    await expect.element(page.getByText('admin.server_skip_partner_duplicates', { exact: true })).toBeInTheDocument();
    await expect.element(page.getByRole('switch')).not.toBeChecked();
  });

  it('updates the bound object when toggled', async () => {
    const server = makeServer();
    await render(PartnerDuplicateSettings, { server });
    await page.getByRole('switch').click();
    expect(server.skipPartnerDuplicates).toBe(true);
  });

  it('disables the switch when it is set outside the database', async () => {
    lockedKeys.add('server.skipPartnerDuplicates');
    await render(PartnerDuplicateSettings, { server: makeServer() });
    await expect.element(page.getByRole('switch')).toBeDisabled();
  });
});
