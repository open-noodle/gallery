import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import PrivateModeTurnOffModal from '#lib/gallery/private-mode/PrivateModeTurnOffModal.svelte';
import PrivateModeUnlockModal from '#lib/gallery/private-mode/PrivateModeUnlockModal.svelte';
import { privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
import { privateModeState, type FakePrivateMode } from '#lib/gallery/private-mode/private-mode.test-helpers.svelte.ts';
import { queryClient } from '#lib/queries/client.ts';
import { factory } from '#test/unit/factories.ts';
import { PrivateModeReleaseTarget } from '@immich/sdk';
import { modalManager } from '@immich/ui';
import type { Mock } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import PrivateModeSettings from './PrivateModeSettings.svelte';

vi.mock('#lib/gallery/private-mode/private-mode.svelte.ts', async (importOriginal) => {
  const { FakePrivateMode } = await import('#lib/gallery/private-mode/private-mode.test-helpers.svelte.ts');
  return {
    ...(await importOriginal<typeof import('#lib/gallery/private-mode/private-mode.svelte.ts')>()),
    privateMode: new FakePrivateMode(),
  };
});

vi.mock('@immich/ui', async (importOriginal: () => Promise<typeof import('@immich/ui')>) => {
  const actual = await importOriginal();
  return { ...actual, modalManager: { ...actual.modalManager, show: vi.fn() } };
});

// SettingAccordion opens through accordionManager, which navigates; keep this section open instead.
vi.mock('#lib/managers/accordion-manager.svelte.js', () => ({
  accordionManager: { isOpen: (key: string) => key === 'private-mode', open: vi.fn(), close: vi.fn() },
}));

const fake = privateMode as unknown as FakePrivateMode;
const show = vi.mocked(modalManager.show) as unknown as Mock<(...args: unknown[]) => Promise<unknown>>;

const renderOpen = () => render(PrivateModeSettings);

const choice = (name: string) => page.getByRole('radio', { name, exact: true });

describe('PrivateModeSettings', () => {
  beforeEach(() => {
    queryClient.clear();
    show.mockReset();
    sdkMock.getAuthStatus.mockResolvedValue({ ...factory.authStatus(), pinCode: true });
  });

  it('shows nothing on a server without private mode', async () => {
    fake.reset(undefined);
    const { container } = await renderOpen();
    expect(container.querySelector('[data-testid="private-mode-settings"]')).toBeNull();
  });

  it('turns private mode on', async () => {
    fake.reset(privateModeState({ enabled: false }));
    await renderOpen();

    await expect.element(choice('private_mode_minutes_short')).not.toBeInTheDocument();
    await page.getByRole('switch').click();

    expect(fake.update).toHaveBeenCalledWith({ enabled: true });
  });

  it('asks for a PIN first when there is none, then turns on', async () => {
    fake.reset(privateModeState({ enabled: false, hasPinCode: false }));
    sdkMock.getAuthStatus.mockResolvedValue({ ...factory.authStatus(), pinCode: false });
    await renderOpen();
    await vi.waitFor(() => expect(sdkMock.getAuthStatus).toHaveBeenCalled());

    await page.getByRole('switch').click();

    await expect.element(page.getByTestId('private-mode-create-pin')).toBeVisible();
    expect(fake.update).not.toHaveBeenCalled();

    // The PIN form sets the auth status when the PIN is created.
    queryClient.setQueryData(['auth', 'status'], { ...factory.authStatus(), pinCode: true });
    await vi.waitFor(() => expect(fake.update).toHaveBeenCalledWith({ enabled: true }));
  });

  it('sets the unlock length, with the choices above the cap disabled', async () => {
    fake.reset(privateModeState({ unlocked: true, unlockMinutes: 5, maxUnlockMinutes: 15 }));
    await renderOpen();

    const radios = page.getByRole('radio');
    expect(radios.elements()).toHaveLength(4);
    await expect.element(radios.nth(0)).toHaveAttribute('aria-checked', 'true');
    await expect.element(radios.nth(0)).toBeEnabled();
    await expect.element(radios.nth(1)).toBeEnabled();
    await expect.element(radios.nth(2)).toBeDisabled();
    await expect.element(radios.nth(3)).toBeDisabled();
    await expect.element(page.getByText('private_mode_unlock_capped')).toBeVisible();

    await radios.nth(1).click();
    await vi.waitFor(() => expect(fake.update).toHaveBeenCalledWith({ unlockMinutes: 15 }));
    expect(show).not.toHaveBeenCalled();

    // The saved setting moves the selection, and a new cap the allowed choices.
    fake.state = privateModeState({ unlocked: true, unlockMinutes: 15, maxUnlockMinutes: 60 });
    await expect.element(radios.nth(1)).toHaveAttribute('aria-checked', 'true');
    await expect.element(radios.nth(0)).toHaveAttribute('aria-checked', 'false');
    await expect.element(radios.nth(2)).toBeEnabled();
  });

  it('asks for the PIN before changing the unlock length while locked', async () => {
    fake.reset(privateModeState({ unlocked: false, unlockMinutes: 5 }));
    await renderOpen();

    show.mockResolvedValueOnce(false);
    await choice('private_mode_until_locked').click();
    await vi.waitFor(() => expect(show).toHaveBeenCalledWith(PrivateModeUnlockModal, {}));
    expect(fake.update).not.toHaveBeenCalled();

    show.mockResolvedValueOnce(true);
    await choice('private_mode_until_locked').click();
    await vi.waitFor(() => expect(fake.update).toHaveBeenCalledWith({ unlockMinutes: null }));
  });

  it('allows every choice without a cap', async () => {
    fake.reset(privateModeState());
    await renderOpen();

    for (const radio of page.getByRole('radio').elements()) {
      expect(radio).toBeEnabled();
    }
    expect(page.getByText('private_mode_unlock_capped').elements()).toHaveLength(0);
  });

  it('shows the count of private photos and how it differs from the Locked Folder', async () => {
    fake.reset(privateModeState({ privateCount: 3 }));
    await renderOpen();

    await expect.element(page.getByTestId('private-mode-count')).toHaveTextContent('private_mode_marked_count');
    await expect.element(page.getByText(/private_mode_difference/)).toBeVisible();
  });

  it('turns off at once with no private photo, once unlocked', async () => {
    fake.reset(privateModeState({ unlocked: true, unlockMinutes: null }));
    await renderOpen();

    await page.getByRole('switch').click();

    await vi.waitFor(() => expect(fake.update).toHaveBeenCalledWith({ enabled: false }));
    expect(show).not.toHaveBeenCalled();
    expect(fake.release).not.toHaveBeenCalled();
  });

  it('asks for the PIN before turning off while locked, and stays on if cancelled', async () => {
    fake.reset(privateModeState());
    show.mockResolvedValue(undefined);
    await renderOpen();

    await page.getByRole('switch').click();

    await vi.waitFor(() => expect(show).toHaveBeenCalledWith(PrivateModeUnlockModal, {}));
    expect(fake.update).not.toHaveBeenCalled();
    await expect.element(page.getByRole('switch')).toBeChecked();
  });

  it.each([PrivateModeReleaseTarget.Ordinary, PrivateModeReleaseTarget.Locked])(
    'releases the private photos (%s) before turning off',
    async (target) => {
      fake.reset(privateModeState({ unlocked: true, unlockMinutes: null, privateCount: 4 }));
      show.mockResolvedValue(target);
      await renderOpen();

      await page.getByRole('switch').click();

      await vi.waitFor(() => expect(fake.update).toHaveBeenCalledWith({ enabled: false }));
      expect(show).toHaveBeenCalledWith(PrivateModeTurnOffModal, { count: 4 });
      expect(fake.release).toHaveBeenCalledWith(target);
      expect(fake.release.mock.invocationCallOrder[0]).toBeLessThan(fake.update.mock.invocationCallOrder[0]);
    },
  );

  it('keeps private mode on when the turn-off dialog is cancelled', async () => {
    fake.reset(privateModeState({ unlocked: true, unlockMinutes: null, privateCount: 4 }));
    show.mockResolvedValue(undefined);
    await renderOpen();

    await page.getByRole('switch').click();

    await vi.waitFor(() => expect(show).toHaveBeenCalledWith(PrivateModeTurnOffModal, { count: 4 }));
    expect(fake.release).not.toHaveBeenCalled();
    expect(fake.update).not.toHaveBeenCalled();
    await expect.element(page.getByRole('switch')).toBeChecked();
  });
});
