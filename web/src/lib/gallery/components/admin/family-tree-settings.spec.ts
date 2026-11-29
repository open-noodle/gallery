import FamilyTreeSettings from '#lib/gallery/components/admin/family-tree-settings.svelte';
import type { AdminConfigServerDto } from '@immich/sdk';
import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';

describe('FamilyTreeSettings', () => {
  it('turns the feature off in the bound config', async () => {
    const server = { familyTrees: true } as AdminConfigServerDto;
    await render(FamilyTreeSettings, { server, disabled: false });
    await page.getByRole('switch').click();
    expect(server.familyTrees).toBe(false);
  });

  it('can be disabled', async () => {
    await render(FamilyTreeSettings, { server: { familyTrees: true } as AdminConfigServerDto, disabled: true });
    await expect.element(page.getByRole('switch')).toBeDisabled();
  });
});
