import FutoBackupsNotice from '#lib/gallery/futo-backups/FutoBackupsNotice.svelte';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { factory } from '#test/unit/factories.ts';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';

const mocks = vi.hoisted(() => ({ getFutoBackupsStatus: vi.fn() }));

vi.mock('@immich/sdk', async (importOriginal) => ({ ...(await importOriginal<object>()), ...mocks }));

const signIn = (isAdmin: boolean) => {
  authManager.setUser(factory.user({ isAdmin }));
  authManager.setPreferences(factory.preferences());
};

const title = () => page.getByText('futo_backups_unsupported_title');
const acknowledge = () => page.getByRole('button', { name: 'acknowledge' });
const settle = () => new Promise((resolve) => setTimeout(resolve, 50));

describe('FutoBackupsNotice', () => {
  beforeEach(() => {
    localStorage.clear();
    mocks.getFutoBackupsStatus.mockReset().mockResolvedValue({ wasUsed: true });
  });

  it('tells an admin whose server used it, and not again once acknowledged', async () => {
    signIn(true);
    const first = await render(FutoBackupsNotice);
    await expect.element(title()).toBeVisible();
    await expect
      .element(page.getByRole('link', { name: 'futo_backups_unsupported_manage_subscription' }))
      .toHaveAttribute('href', 'https://backups.futo.cloud/');
    await expect
      .element(page.getByRole('link', { name: 'futo_backups_unsupported_guide' }))
      .toHaveAttribute('href', 'https://docs.opennoodle.de/install/upgrading#futo-backups-is-no-longer-included');

    await acknowledge().click();
    await expect.element(title()).not.toBeInTheDocument();
    await first.unmount();

    await render(FutoBackupsNotice);
    await settle();
    expect(mocks.getFutoBackupsStatus).toHaveBeenCalledOnce();
  });

  it('shows nothing when the server never used it', async () => {
    mocks.getFutoBackupsStatus.mockResolvedValue({ wasUsed: false });
    signIn(true);
    await render(FutoBackupsNotice);
    await vi.waitFor(() => expect(mocks.getFutoBackupsStatus).toHaveBeenCalledOnce());
    await settle();
    await expect.element(title()).not.toBeInTheDocument();
  });

  it('does not ask for a user who is not an admin', async () => {
    signIn(false);
    await render(FutoBackupsNotice);
    await settle();
    expect(mocks.getFutoBackupsStatus).not.toHaveBeenCalled();
  });

  it('shows nothing when the server cannot answer', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    mocks.getFutoBackupsStatus.mockRejectedValue(new Error('404'));
    signIn(true);
    await render(FutoBackupsNotice);
    await vi.waitFor(() => expect(console.warn).toHaveBeenCalledOnce());
    await expect.element(title()).not.toBeInTheDocument();
  });
});
