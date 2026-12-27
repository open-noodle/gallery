import { OpenQueryParam } from '#lib/constants.ts';
import { Route } from '#lib/route.ts';
import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import { PartnerDirection } from '@immich/sdk';
import { expect } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import Page from '../../../routes/(user)/user-settings/+page.svelte';
import { load } from '../../../routes/(user)/user-settings/+page.ts';

const card = (name: string) => page.getByRole('group', { name, exact: true });
const shareBack = (name: string) => card(name).getByRole('button', { name: 'partner_card_share_back', exact: true });
const stopSharing = (name: string) =>
  card(name).getByRole('button', { name: 'stop_sharing_photos_with_user', exact: true });
const timelineSwitch = (name: string) => card(name).getByRole('switch', { name: 'show_in_timeline', exact: true });

const { SharedBy, SharedWith } = PartnerDirection;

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

test('"Add partner" offers only people without a card', async ({ data, router, render, app }) => {
  const [alice, bob] = [factory.user({ name: 'Alice' }), factory.user({ name: 'Bob' })];
  data.addUsers([alice, bob]).addPartners(SharedWith, factory.partner(alice));
  await router.goto(Route.userSettings({ isOpen: OpenQueryParam.SHARING }));
  await render(Page, load);
  await expect.element(card('Alice')).toBeVisible();

  await app.settings.partners.addButton.click();

  await expect.element(app.userPicker.user('Bob')).toBeVisible();
  await expect.element(app.userPicker.user('Alice')).not.toBeInTheDocument();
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

test('names an account without a name by its email', async ({ data, router, render }) => {
  data.addPartners(SharedWith, factory.partner({ name: null, email: 'alice@example.com' }));
  await router.goto(Route.userSettings({ isOpen: OpenQueryParam.SHARING }));
  await render(Page, load);

  await expect.element(shareBack('alice@example.com')).toBeVisible();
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
