import PutOnTopButton from '#lib/gallery/stack/PutOnTopButton.svelte';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';

test.describe('PutOnTopButton', () => {
  const button = page.getByRole('button', { name: 'set_stack_primary_asset', exact: true });

  const setup = async (open: 'top' | 'other', { isOwner = true } = {}) => {
    authManager.setUser(factory.user());
    authManager.setPreferences(factory.preferences());
    const ownerId = isOwner ? authManager.user.id : factory.user().id;
    const stack = factory.stack({ assets: [factory.asset({ ownerId }), factory.asset({ ownerId })] });
    await render(PutOnTopButton, { stack, asset: stack.assets[open === 'top' ? 0 : 1] });
    return stack;
  };

  test('puts the photo that is open on top of its stack', async ({ api, data }) => {
    const stack = await setup('other');
    data.addStacks(stack);

    await button.click();

    await vi.waitFor(() =>
      expect(api.updateStack).toHaveBeenCalledWith({
        params: { id: stack.id },
        body: { primaryAssetId: stack.assets[1].id },
      }),
    );
  });

  test('is not there on the photo that is on top', async () => {
    await setup('top');
    await expect.element(button).not.toBeInTheDocument();
  });

  test('is not there for people who may not change the stack', async () => {
    await setup('other', { isOwner: false });
    await expect.element(button).not.toBeInTheDocument();
  });
});
