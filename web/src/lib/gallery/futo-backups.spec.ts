import BottomInfo from '#lib/components/shared-components/side-bar/BottomInfo.svelte';
import { galleryShowsFutoBackups } from '#lib/gallery/futo-backups.ts';
import { Route } from '#lib/route.ts';
import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import { load } from '../../routes/admin/backups/+layout.ts';
import RestoreFlowIntro from '../../routes/maintenance/RestoreFlowIntro.svelte';

vi.mock('#lib/managers/auth-manager.svelte.ts', () => ({ authManager: { user: { isAdmin: true } } }));
vi.mock('#lib/components/shared-components/side-bar/StorageSpace.svelte', async () => {
  const module = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: module.default };
});
vi.mock('#lib/components/shared-components/side-bar/PurchaseInfo.svelte', async () => {
  const module = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: module.default };
});
vi.mock('#lib/components/shared-components/side-bar/ServerStatus.svelte', async () => {
  const module = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: module.default };
});

describe('FUTO Backups stays hidden', () => {
  it('is switched off', () => {
    expect(galleryShowsFutoBackups).toBe(false);
  });

  it('sends the backups pages, and /link?target=backups, to Maintenance', () => {
    expect(() => (load as () => void)()).toThrow(
      expect.objectContaining({ status: 307, location: Route.systemMaintenance() }),
    );
  });

  it('offers only the database backup when restoring', async () => {
    await render(RestoreFlowIntro, { flowToFutoBackups: vi.fn(), flowToDatabase: vi.fn(), end: vi.fn() });
    await expect.element(page.getByRole('button', { name: /database/i })).toBeVisible();
    expect(page.getByRole('button').all()).toHaveLength(2);
  });

  it('shows an admin no backups reminder in the sidebar', async () => {
    await render(BottomInfo);
    expect(page.getByRole('link').all()).toHaveLength(0);
    expect(document.body.textContent).not.toMatch(/FUTO|Backups/);
  });
});
