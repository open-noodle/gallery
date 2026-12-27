import { OpenQueryParam } from '#lib/constants.ts';
import { Route } from '#lib/route.ts';
import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import { PartnerDirection } from '@immich/sdk';
import { addMessages } from 'svelte-i18n';
import { beforeAll, expect } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import Page from '../../../routes/(user)/user-settings/+page.svelte';
import { load } from '../../../routes/(user)/user-settings/+page.ts';

const card = (name: string) => page.getByRole('group', { name, exact: true });
const shareBack = (name: string) => card(name).getByRole('button', { name: 'partner_card_share_back', exact: true });
const stopSharing = (name: string) =>
  card(name).getByRole('button', { name: 'stop_sharing_photos_with_user', exact: true });
const timelineSwitch = (name: string) => card(name).getByRole('switch', { name: 'show_in_timeline', exact: true });

const { SharedBy, SharedWith } = PartnerDirection;

beforeAll(() => {
  // Without a message, tests render the bare key, which would not show who is named.
  addMessages('dev', { stop_photo_sharing_description: 'Stop sharing with {partner}' });
});

test('neither: says nothing is shared and shows no card', async ({ data, router, render, app }) => {
  data.addUsers(factory.user({ name: 'Alice' }));
  await router.goto(Route.userSettings({ isOpen: OpenQueryParam.SHARING }));
  await render(Page, load);

  await expect.element(page.getByText('partner_page_empty_message')).toBeVisible();
  await expect.element(app.settings.partners.addButton).toBeVisible();
  await expect.element(card('Alice')).not.toBeInTheDocument();
});

test('only you: can stop sharing, and the other direction is off', async ({ data, router, render }) => {
  data.addPartners(SharedBy, factory.partner({ name: 'Alice' }));
  await router.goto(Route.userSettings({ isOpen: OpenQueryParam.SHARING }));
  await render(Page, load);

  await expect.element(stopSharing('Alice')).toBeVisible();
  await expect.element(card('Alice').getByText('partner_can_access_assets')).toBeVisible();
  await expect.element(card('Alice').getByText(/^partner_card_they_share_nothing/)).toBeVisible();
  await expect.element(shareBack('Alice')).not.toBeInTheDocument();
  await expect.element(timelineSwitch('Alice')).not.toBeInTheDocument();
});

test('only them: shares back from the keyboard, in place and without losing focus', async ({
  data,
  router,
  render,
  settle,
  api,
}) => {
  const [alice, bob] = [factory.user({ name: 'Alice' }), factory.user({ name: 'Bob' })];
  data.addUsers([alice, bob]).addPartners(SharedWith, [factory.partner(bob), factory.partner(alice)]);
  await router.goto(Route.userSettings({ isOpen: OpenQueryParam.SHARING }));
  await render(Page, load);

  await expect.element(card('Bob').getByText(/^partner_card_you_share_nothing/)).toBeVisible();
  await expect.element(card('Bob').getByText(/^partner_card_they_share_all/)).toBeVisible();
  await expect.element(timelineSwitch('Bob')).toBeVisible();
  await expect.element(stopSharing('Bob')).not.toBeInTheDocument();

  (shareBack('Bob').element() as HTMLElement).focus();
  await userEvent.keyboard('{Enter}');
  await settle();

  expect(api.createPartner).toHaveBeenCalledWith({ body: { sharedWithId: bob.id } });
  await expect.element(stopSharing('Bob')).toHaveFocus();
  await expect.element(shareBack('Alice')).toBeVisible();
  const [first, second] = [card('Alice').element(), card('Bob').element()];
  expect(first.compareDocumentPosition(second)).toBe(Node.DOCUMENT_POSITION_FOLLOWING);
});

test('both: stopping your side keeps the card and offers to share back', async ({
  data,
  router,
  render,
  settle,
  api,
  app,
}) => {
  const alice = factory.partner({ name: 'Alice' });
  data.addPartners(SharedBy, alice).addPartners(SharedWith, alice);
  await router.goto(Route.userSettings({ isOpen: OpenQueryParam.SHARING }));
  await render(Page, load);

  await expect.element(timelineSwitch('Alice')).toBeVisible();
  await stopSharing('Alice').click();
  await app.confirmButton.click();
  await settle();

  expect(api.removePartner).toHaveBeenCalledWith({ params: { id: alice.id } });
  await expect.element(shareBack('Alice')).toBeVisible();
  await expect.element(timelineSwitch('Alice')).toBeVisible();
});

test('"Add partner" offers only people without a card', async ({ data, router, render, settle, api, app }) => {
  const [alice, bob] = [factory.user({ name: 'Alice' }), factory.user({ name: 'Bob' })];
  data.addUsers([alice, bob]).addPartners(SharedWith, factory.partner(alice));
  await router.goto(Route.userSettings({ isOpen: OpenQueryParam.SHARING }));
  await render(Page, load);
  await expect.element(card('Alice')).toBeVisible();

  await app.settings.partners.addButton.click();

  await expect.element(app.userPicker.user('Bob')).toBeVisible();
  await expect.element(app.userPicker.user('Alice')).not.toBeInTheDocument();
  // An open dialog would block clicks in the tests after this one.
  await app.userPicker.user('Bob').click();
  await app.userPicker.addButton.click();
  await settle();
  expect(api.createPartner).toHaveBeenCalledWith({ body: { sharedWithId: bob.id } });
});

test.for([SharedBy, SharedWith])(
  'shows the cards when %s answers last',
  async (last, { data, router, render, api }) => {
    data.addPartners(SharedWith, factory.partner({ name: 'Alice' }));
    api.on({
      getPartners: async ({ params }) => {
        if (params.direction === last) {
          await new Promise((resolve) => setTimeout(resolve, 100));
        }
        return { json: data.partnerList(params.direction) };
      },
    });
    await router.goto(Route.userSettings({ isOpen: OpenQueryParam.SHARING }));
    await render(Page, load);

    await expect.element(shareBack('Alice')).toBeVisible();
  },
);

test.for([
  { kind: 'no', name: null },
  { kind: 'an empty', name: '' },
])('names an account with $kind name by its email', async ({ name }, { data, router, render, app }) => {
  const alice = factory.partner({ name, email: 'alice@example.com' });
  data.addPartners(SharedBy, alice);
  await router.goto(Route.userSettings({ isOpen: OpenQueryParam.SHARING }));
  await render(Page, load);

  await stopSharing('alice@example.com').click();

  const dialog = page.getByRole('dialog');
  await expect.element(dialog.getByText('Stop sharing with alice@example.com', { exact: true })).toBeVisible();
  await app.cancelButton.click();
});

test('does not guess a direction that failed to load', async ({ data, router, render, api }) => {
  data.addPartners(SharedWith, factory.partner({ name: 'Alice' }));
  api.on({
    getPartners: ({ params }) =>
      params.direction === SharedBy
        ? { status: 500, json: { message: 'Failed', statusCode: 500 } }
        : { json: data.partnerList(params.direction) },
  });
  await router.goto(Route.userSettings({ isOpen: OpenQueryParam.SHARING }));
  await render(Page, load);

  await expect.element(page.getByText(/^error_loading_partners/)).toBeVisible();
  await expect.element(card('Alice')).not.toBeInTheDocument();
});
