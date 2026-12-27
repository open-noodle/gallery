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
    expect(onClose).not.toHaveBeenCalled();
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
