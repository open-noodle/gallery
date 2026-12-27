import LibraryLoginCard from '#lib/gallery/library-logins/LibraryLoginCard.svelte';
import { libraryPeopleManager } from '#lib/gallery/library-logins/library-people-manager.svelte.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { Route } from '#lib/route.ts';
import { factory } from '#test/common/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import type { Mock } from '#test/unit/mocks/mock.ts';
import { PartnerDirection, type UserResponseDto } from '@immich/sdk';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import { load as loadLocked } from '../../../routes/(user)/locked/[[photos=photos]]/[[assetId=id]]/+page.ts';
import SharingSettings from '../../../routes/(user)/user-settings/SharingSettings.svelte';

/** The signed-in account works in the library of Alex, whose id the server gives it. */
const signInAsLogin = async ({ api, data }: Mock, changes: Partial<UserResponseDto> = {}) => {
  await authManager.load();
  const owner: UserResponseDto = { ...factory.partner({ name: 'Alex' }), id: data.user.id };
  const login: UserResponseDto = { ...factory.partner({ name: 'Sam' }), ...changes };
  api.on({ getLibraryPeople: () => ({ json: { ownerId: owner.id, loginId: login.id, people: [owner, login] } }) });
  await libraryPeopleManager.load();
  return login;
};

const openLocked = async () => {
  try {
    await loadLocked({ url: new URL(Route.locked(), location.origin) } as never);
  } catch (error) {
    return (error as { location: string }).location;
  }
};

describe('what a login of a library is offered', () => {
  test('shows its own picture, and the new one after a change', async ({ mock, api, data }) => {
    const login = await signInAsLogin(mock, {
      profileImagePath: 'sam.jpg',
      profileChangedAt: data.user.profileChangedAt,
    });
    expect(libraryPeopleManager.me).toMatchObject({ id: login.id, profileImagePath: 'sam.jpg', name: data.user.name });

    const changed = { ...login, profileImagePath: 'new.jpg', profileChangedAt: '2030-01-01T00:00:00.000Z' };
    api.on({
      getLibraryPeople: () => ({ json: { ownerId: data.user.id, loginId: login.id, people: [changed] } }),
    });
    authManager.setUser({ ...authManager.user, profileChangedAt: changed.profileChangedAt });
    await vi.waitFor(() => expect(libraryPeopleManager.me.profileImagePath).toBe('new.jpg'));
  });

  test('is not asked for a PIN code for the locked folder', async ({ mock }) => {
    await signInAsLogin(mock);
    await expect(openLocked()).resolves.toBe(Route.photos());
  });

  test('cannot add or remove a partner; the owner can', async ({ mock, api, data }) => {
    data.addPartners(PartnerDirection.SharedBy, factory.partner({ name: 'Cleo' }));
    await signInAsLogin(mock);
    await mock.render(SharingSettings as never, () => Promise.resolve({}));
    await expect.element(page.getByText('library_login_partners')).toBeVisible();
    await expect.element(page.getByText('Cleo', { exact: true })).toBeVisible();
    await expect.element(page.getByRole('button', { name: 'add_partner' })).not.toBeInTheDocument();
    await expect.element(page.getByRole('button', { name: 'stop_sharing_photos_with_user' })).not.toBeInTheDocument();

    api.on({ getLibraryPeople: () => ({ json: { ownerId: data.user.id, loginId: data.user.id, people: [] } }) });
    await libraryPeopleManager.load();
    await expect.element(page.getByRole('button', { name: 'add_partner' })).toBeVisible();
    await expect.element(page.getByRole('button', { name: 'stop_sharing_photos_with_user' })).toBeVisible();
  });
});

describe('LibraryLoginCard', () => {
  const user = factory.user({ name: 'Ben' });
  const button = page.getByRole('button', { name: 'admin.library_login_add' });

  test.for([{ isTrashed: false }, { isTrashed: true }])(
    'says why an account with photos cannot join, before it is tried: %o',
    async ({ isTrashed }, { api, data }) => {
      data.addUsers(user);
      api.on({
        getUserStatisticsAdmin: ({ params = {} }) => {
          const total = !!params.isTrashed === isTrashed ? 1 : 0;
          return { json: { images: total, videos: 0, total } };
        },
      });
      await render(LibraryLoginCard, { user });
      await expect.element(page.getByText('admin.library_login_has_photos')).toBeVisible();
      await expect.element(button).not.toBeInTheDocument();
    },
  );

  test('says the same when only the server knows of the photos', async ({ api, data }) => {
    data.addUsers([user, factory.user({ name: 'Anna' })]);
    api.on({ createLibraryLogin: () => ({ status: 400, json: { message: 'Has photos', reason: 'has-photos' } }) });
    await render(LibraryLoginCard, { user });
    await page.getByTestId('library-login-card').getByRole('button').first().click();
    await page.getByRole('option', { name: 'Anna' }).click();
    await button.click();
    await page.getByRole('dialog').getByRole('button', { name: 'admin.library_login_add' }).click();
    await expect.element(page.getByText('admin.library_login_has_photos')).toBeVisible();
    expect(api.createLibraryLogin).toHaveBeenCalled();
  });
});
