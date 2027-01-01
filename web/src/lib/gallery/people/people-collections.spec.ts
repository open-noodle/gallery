import PeoplePage from '#lib/gallery/people/PeoplePage.svelte';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { Route } from '#lib/route.ts';
import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import type { Mock } from '#test/unit/mocks/mock.ts';
import { Type, type PeopleCollection } from '@immich/sdk';
import { expect, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';

vi.mock(
  '#lib/components/layouts/UserPageLayout.svelte',
  () => import('#lib/components/spaces/mock-user-page-layout.test-wrapper.svelte'),
);

const alice = `person:${crypto.randomUUID()}`;
const bobId = crypto.randomUUID();
const bob = `space-person:${bobId}`;
const carol = crypto.randomUUID();
const pair: PeopleCollection = { name: 'Friends', personIds: [alice, bob] };
const group: PeopleCollection = { name: 'Family', personIds: [alice, bob, carol] };

async function showPeople(mock: Mock, collections?: PeopleCollection[]): Promise<void> {
  const { data } = mock;
  const preferences = factory.preferences();
  if (collections) {
    preferences.people.collections = collections;
  }
  data.setPreferences(preferences);
  authManager.setUser(data.user);
  authManager.setPreferences(preferences);
  data.addPeople([
    factory.person({ name: 'Alice', filterId: alice }),
    factory.person({
      name: 'Bob',
      filterId: bob,
      primaryProfile: { type: Type.SpacePerson, id: bobId, spaceId: crypto.randomUUID() },
    }),
    factory.person({ name: 'Carol', id: carol }),
    factory.person({ name: 'Hidden', isHidden: true }),
  ]);
  await mock.router.goto(Route.people());
  await mock.render(PeoplePage, () =>
    Promise.resolve({
      people: data.peoplePage({ withHidden: true }),
      peopleStatistics: null,
      peopleListTotals: null,
      meta: { title: 'people' },
    }),
  );
}

async function expectPhotosLink({ name, personIds }: PeopleCollection): Promise<void> {
  const link = page.getByRole('link', { name });
  await expect.element(link).toBeVisible();
  const url = new URL(link.element().getAttribute('href') ?? '', location.href);
  expect(url.pathname).toBe('/photos');
  expect(url.searchParams.get('people')?.split(',').sort()).toEqual(personIds.toSorted());
}

test('creates a named collection from visible personal and space profiles without replacing saved groups', async ({
  mock,
  api,
  app,
  settle,
}) => {
  await showPeople(mock, [group]);
  await expectPhotosLink(group);
  await page.getByRole('button', { name: 'people_collection_create' }).click();
  const dialog = page.getByRole('dialog');
  await dialog.getByRole('button', { name: /Alice/ }).click();
  await dialog.getByRole('button', { name: /Bob/ }).click();
  await expect.element(dialog.getByRole('button', { name: /Hidden/ })).not.toBeInTheDocument();

  const name = dialog.getByRole('textbox', { name: 'people_collection_name' });
  await expect.element(name).toBeVisible();
  const suggested = (name.element() as HTMLInputElement).value;
  expect(suggested).toContain('Alice');
  expect(suggested).toContain('Bob');
  await name.fill(pair.name);
  await app.dialogButton('save').click();
  await settle();

  expect(api.getAllPeople).toHaveBeenCalledWith({ params: expect.objectContaining({ withSharedSpaces: true }) });
  expect(api.updateMyPreferences).toHaveBeenCalledWith({
    body: { people: { collections: expect.arrayContaining([group, pair]) } },
  });
  await expectPhotosLink(pair);
  await expectPhotosLink(group);
});

test('removes only the collection after confirmation and leaves the people visible', async ({
  mock,
  api,
  app,
  settle,
}) => {
  await showPeople(mock, [pair]);
  const remove = page.getByRole('button', { name: 'people_collection_remove' });
  await remove.click();
  await app.cancelButton.click();
  await settle();
  expect(api.updateMyPreferences).not.toHaveBeenCalled();
  await expectPhotosLink(pair);

  await remove.click();
  await app.dialogButton('delete').click();
  await settle();
  expect(api.updateMyPreferences).toHaveBeenCalledWith({ body: { people: { collections: [] } } });
  await expect.element(page.getByRole('link', { name: pair.name })).not.toBeInTheDocument();
  await expect.element(page.getByText('people_collections', { exact: true })).not.toBeInTheDocument();
  await expect.element(page.getByRole('button', { name: 'people_collection_create' })).toBeVisible();
  await expect.element(page.getByRole('link', { name: 'Alice' })).toBeVisible();
  await expect.element(page.getByRole('link', { name: 'Bob' })).toBeVisible();
});

test('hides collection creation when the server omits the collections field', async ({ mock }) => {
  await showPeople(mock);
  await expect.element(page.getByRole('link', { name: 'Alice' })).toBeVisible();
  await expect.element(page.getByText('people_collections', { exact: true })).not.toBeInTheDocument();
  await expect.element(page.getByRole('button', { name: 'people_collection_create' })).not.toBeInTheDocument();
});

test('Enter in search keeps the selected people without saving', async ({ mock, api, app, settle }) => {
  await showPeople(mock, []);
  await page.getByRole('button', { name: 'people_collection_create' }).click();
  const dialog = page.getByRole('dialog');
  await dialog.getByRole('button', { name: /Alice/ }).click();
  await dialog.getByRole('button', { name: /Bob/ }).click();
  const name = dialog.getByRole('textbox', { name: 'people_collection_name' });
  await expect.element(app.dialogButton('save')).toBeEnabled();
  const suggested = (name.element() as HTMLInputElement).value;

  const search = dialog.getByPlaceholder('search_people');
  await search.fill('Carol');
  await expect.element(search).toHaveFocus();
  await userEvent.keyboard('{Enter}');
  await settle();

  expect(api.updateMyPreferences).not.toHaveBeenCalled();
  await expect.element(dialog).toBeVisible();
  await expect.element(name).toHaveValue(suggested);
  await expect.element(dialog.getByRole('button', { name: /Carol/ })).toBeVisible();
  await app.dialogButton('save').click();
  await settle();
  expect(api.updateMyPreferences).toHaveBeenCalledWith({
    body: { people: { collections: [{ name: suggested, personIds: pair.personIds }] } },
  });
});
