import { privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
import { privateModeState, type FakePrivateMode } from '#lib/gallery/private-mode/private-mode.test-helpers.svelte.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { factory } from '#test/unit/factories.ts';
import { resetAuth } from '#test/unit/gallery-auth.ts';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import Thumbnail from './Thumbnail.svelte';

vi.mock('#lib/gallery/private-mode/private-mode.svelte.ts', async (importOriginal) => {
  const { FakePrivateMode } = await import('#lib/gallery/private-mode/private-mode.test-helpers.svelte.ts');
  return {
    ...(await importOriginal<typeof import('#lib/gallery/private-mode/private-mode.svelte.ts')>()),
    privateMode: new FakePrivateMode(),
  };
});

const fake = privateMode as unknown as FakePrivateMode;

describe('Thumbnail: the private badge', () => {
  beforeEach(() => {
    authManager.setUser(factory.user({ id: 'me' }));
    authManager.setPreferences(factory.preferences());
    fake.reset(privateModeState({ unlocked: true }));
  });

  afterEach(() => {
    resetAuth();
  });

  it('sits above the owner name an album shows in the same corner', async () => {
    const asset = factory.timelineAsset({ ownerId: 'me', isPrivate: true });
    const { unmount } = await render(Thumbnail, { asset, readonly: true });
    await expect.element(page.getByTestId('private-badge')).toHaveClass('bottom-2');
    await unmount();

    await render(Thumbnail, { asset, readonly: true, albumUsers: [factory.user({ id: 'me' })] });
    await expect.element(page.getByTestId('private-badge')).toHaveClass('bottom-8');
  });
});
