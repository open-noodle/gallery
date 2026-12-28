import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import { expect, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';

// Gallery private mode: sharing an album with users tells how many private photos they won't see
// (web/src/lib/gallery/private-mode/PrivateShareNotice.svelte; its count is tested in private-mode-show.spec.ts).
const privateShareCount = vi.hoisted(() => vi.fn(() => Promise.resolve(0)));
vi.mock('#lib/gallery/private-mode/private-share-count.ts', () => ({ privateShareCount }));

const { default: AddUsersModal } = await import('#lib/modals/AddUsersModal.svelte');

test('tells how many private photos of the album the users will not see', async ({ data }) => {
  data.addUsers([factory.user({ name: 'Bob Smith' })]);
  privateShareCount.mockResolvedValueOnce(3);

  await render(AddUsersModal, { excludedUserIds: [], onAddUsers: vi.fn(), onClose: vi.fn(), albumId: 'album-1' });

  await expect.element(page.getByTestId('private-share-notice')).toBeInTheDocument();
  expect(privateShareCount).toHaveBeenLastCalledWith({ albumId: 'album-1', assetIds: undefined });
});

test('shows no notice without an album, as when adding members to a space', async ({ data }) => {
  data.addUsers([factory.user({ name: 'Bob Smith' })]);
  privateShareCount.mockClear();

  await render(AddUsersModal, { excludedUserIds: [], onAddUsers: vi.fn(), onClose: vi.fn() });

  await expect.element(page.getByText('Bob Smith')).toBeVisible();
  expect(privateShareCount).not.toHaveBeenCalled();
  expect(page.getByTestId('private-share-notice').query()).not.toBeInTheDocument();
});
