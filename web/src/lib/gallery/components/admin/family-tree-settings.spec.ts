import FamilyTreeSettings from '#lib/gallery/components/admin/family-tree-settings.svelte';
import type { AdminConfigServerDto } from '@immich/sdk';
import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';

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

describe('FamilyTreeSettings', () => {
  beforeEach(() => lockedKeys.clear());

  it('turns the feature off in the bound config', async () => {
    const server = { familyTrees: true } as AdminConfigServerDto;
    await render(FamilyTreeSettings, { server });
    await page.getByRole('switch').click();
    expect(server.familyTrees).toBe(false);
  });

  it('is disabled when set outside the database', async () => {
    lockedKeys.add('server.familyTrees');
    await render(FamilyTreeSettings, { server: { familyTrees: true } as AdminConfigServerDto });
    await expect.element(page.getByRole('switch')).toBeDisabled();
  });
});
