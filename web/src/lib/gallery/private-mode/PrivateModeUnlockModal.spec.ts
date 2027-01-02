import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import { privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
import { FakePrivateMode, privateModeState } from '#lib/gallery/private-mode/private-mode.test-helpers.svelte.ts';
import { queryClient } from '#lib/queries/client.ts';
import { factory } from '#test/unit/factories.ts';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import PrivateModeUnlockModal from './PrivateModeUnlockModal.svelte';

vi.mock('#lib/gallery/private-mode/private-mode.svelte.ts', async (importOriginal) => {
  const { FakePrivateMode } = await import('#lib/gallery/private-mode/private-mode.test-helpers.svelte.ts');
  return {
    ...(await importOriginal<typeof import('#lib/gallery/private-mode/private-mode.svelte.ts')>()),
    privateMode: new FakePrivateMode(),
  };
});

const fake = privateMode as unknown as FakePrivateMode;

const wrongPin = () => Object.assign(new Error('Wrong PIN code'), { status: 400 });

describe('PrivateModeUnlockModal', () => {
  beforeEach(() => {
    queryClient.clear();
    fake.reset(privateModeState());
    sdkMock.getAuthStatus.mockResolvedValue({ ...factory.authStatus(), pinCode: true });
    sdkMock.isHttpError.mockImplementation((error) => typeof (error as { status?: unknown })?.status === 'number');
  });

  it('says how long the unlock lasts', async () => {
    await render(PrivateModeUnlockModal, { onClose: vi.fn() });
    await expect.element(page.getByText('private_mode_unlock_prompt')).toBeVisible();
    await expect.element(page.getByText('private_mode_same_pin')).toBeVisible();
  });

  it('says "until you lock again" for an unlock without end', async () => {
    fake.reset(privateModeState({ unlockMinutes: null }));
    await render(PrivateModeUnlockModal, { onClose: vi.fn() });
    await expect.element(page.getByText('private_mode_unlock_prompt_until_locked')).toBeVisible();
  });

  it('says how long the unlock lasts under the admin cap', async () => {
    fake.reset(privateModeState({ unlockMinutes: null, maxUnlockMinutes: 15 }));
    await render(PrivateModeUnlockModal, { onClose: vi.fn() });
    await expect.element(page.getByText('private_mode_unlock_prompt', { exact: true })).toBeVisible();
  });

  // A browser honours `autofocus` only while nothing on the page has focus yet. The dialog opens from a menu, which
  // has it, so the cursor has to be put in the PIN.
  it('puts the cursor in the PIN when it opens from a page that has focus', async () => {
    const opener = document.createElement('button');
    document.body.append(opener);
    onTestFinished(() => opener.remove());
    opener.focus();

    await render(PrivateModeUnlockModal, { onClose: vi.fn() });

    await vi.waitFor(() =>
      expect(document.activeElement).toBe(document.querySelector('[data-testid="private-mode-unlock"] input')),
    );
  });

  it('unlocks with the PIN and closes', async () => {
    const onClose = vi.fn();
    await render(PrivateModeUnlockModal, { onClose });

    await userEvent.keyboard('123456');

    await vi.waitFor(() => expect(onClose).toHaveBeenCalledWith(true));
    expect(fake.unlock).toHaveBeenCalledWith('123456');
  });

  it('shows "Wrong PIN code" and stays open for a wrong PIN', async () => {
    fake.unlock.mockRejectedValueOnce(wrongPin());
    const onClose = vi.fn();
    await render(PrivateModeUnlockModal, { onClose });

    await userEvent.keyboard('000000');

    await expect.element(page.getByRole('alert')).toHaveTextContent('wrong_pin_code');
    await vi.waitFor(() => expect(fake.refresh).toHaveBeenCalled());
    expect(onClose).not.toHaveBeenCalled();
  });

  it('closes when private mode was turned off elsewhere, which also answers 400', async () => {
    fake.unlock.mockRejectedValueOnce(Object.assign(new Error('Private mode is off'), { status: 400 }));
    fake.refresh.mockImplementationOnce(() => {
      fake.state = privateModeState({ enabled: false });
      return Promise.resolve();
    });
    const onClose = vi.fn();
    await render(PrivateModeUnlockModal, { onClose });

    await userEvent.keyboard('123456');

    await vi.waitFor(() => expect(onClose).toHaveBeenCalledWith());
  });

  it('offers to create a PIN when the PIN was removed elsewhere, which also answers 400', async () => {
    fake.unlock.mockRejectedValueOnce(Object.assign(new Error('User does not have a PIN code'), { status: 400 }));
    await render(PrivateModeUnlockModal, { onClose: vi.fn() });
    await vi.waitFor(() => expect(sdkMock.getAuthStatus).toHaveBeenCalled());
    sdkMock.getAuthStatus.mockResolvedValue({ ...factory.authStatus(), pinCode: false });

    await userEvent.keyboard('123456');

    await expect.element(page.getByText('private_mode_create_pin')).toBeVisible();
  });

  it('takes the next PIN after a wrong one, without a click', async () => {
    // Answered after a while, so the input is rendered disabled meanwhile.
    fake.unlock.mockImplementationOnce(() => new Promise((_, reject) => setTimeout(() => reject(wrongPin()), 100)));
    const onClose = vi.fn();
    await render(PrivateModeUnlockModal, { onClose });

    await userEvent.keyboard('000000');
    await expect.element(page.getByRole('alert')).toBeVisible();
    await userEvent.keyboard('123456');

    await vi.waitFor(() => expect(onClose).toHaveBeenCalledWith(true));
    expect(fake.unlock.mock.calls).toEqual([['000000'], ['123456']]);
  });

  it('sends one PIN at a time', async () => {
    const { promise, resolve } = Promise.withResolvers<void>();
    fake.unlock.mockReturnValueOnce(promise);
    const onClose = vi.fn();
    await render(PrivateModeUnlockModal, { onClose });

    await userEvent.keyboard('123456');
    await userEvent.keyboard('{Backspace}6');
    resolve();

    await vi.waitFor(() => expect(onClose).toHaveBeenCalledWith(true));
    expect(fake.unlock).toHaveBeenCalledTimes(1);
  });

  it('offers to create a PIN when there is none', async () => {
    sdkMock.getAuthStatus.mockResolvedValue({ ...factory.authStatus(), pinCode: false });
    await render(PrivateModeUnlockModal, { onClose: vi.fn() });

    await expect.element(page.getByText('private_mode_create_pin')).toBeVisible();
    await expect.element(page.getByText('new_pin_code')).toBeVisible();
  });

  it('closes without unlocking on cancel', async () => {
    const onClose = vi.fn();
    await render(PrivateModeUnlockModal, { onClose });

    await page.getByRole('button', { name: 'cancel' }).click();

    expect(onClose).toHaveBeenCalledWith();
    expect(fake.unlock).not.toHaveBeenCalled();
  });
});
