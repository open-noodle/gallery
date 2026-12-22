import SupporterBadge from '#lib/gallery/supporter/SupporterBadge.svelte';
import SupporterCorner from '#lib/gallery/supporter/SupporterCorner.svelte';
import SupporterPage from '#lib/gallery/supporter/SupporterPage.svelte';
import { PENDING_KEY } from '#lib/gallery/supporter/supporter-amounts.ts';
import { supporterManager } from '#lib/gallery/supporter/supporter-manager.svelte.ts';
import { test } from '#test/unit/fixtures.ts';
import { Design, type SupporterStateResponseDto } from '@immich/sdk';
import { beforeEach, describe, expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';

const base: SupporterStateResponseDto = {
  card: 'big',
  badge: 'none',
  until: null,
  endedOn: null,
  supporters: [],
  anonymousSupporter: false,
  design: 'A',
  flower: 0,
  nudge: false,
  isMine: false,
  membersSeeEachOther: true,
  checkoutUrl: 'https://supporter.example',
} as SupporterStateResponseDto;

const KEY = 'GS1-TESTKEY';

beforeEach(() => supporterManager.reset());

describe('SupporterCorner', () => {
  test('shows nothing when the server has no supporter programme (404)', async ({ api, settle }) => {
    api.on({ getSupporterState: () => ({ status: 404, json: { message: 'Not found', statusCode: 404 } }) });
    await render(SupporterCorner);
    await settle();
    await expect.element(page.getByTestId('supporter-corner')).not.toBeInTheDocument();
  });

  for (const [card, testId] of [
    ['big', 'supporter-card-big'],
    ['small', 'supporter-card-small'],
    ['thanks', 'supporter-card-thanks'],
  ] as const) {
    test(`renders the ${card} card`, async ({ api, settle }) => {
      api.on({
        getSupporterState: () => ({
          status: 200,
          json: { ...base, card, badge: card === 'thanks' ? 'past' : 'none', endedOn: '2026-12-14' },
        }),
      });
      await render(SupporterCorner);
      await settle();
      await expect.element(page.getByTestId(testId)).toBeVisible();
    });
  }

  test('an active supporter sees only the Supporter badge, with the date', async ({ api, settle }) => {
    // The badge sits under the Storage card (SupporterBadge); the corner then shows no card.
    api.on({
      getSupporterState: () => ({
        status: 200,
        json: { ...base, card: 'none', badge: 'supporter', until: '2027-03-01', isMine: true, supporters: ['Mia'] },
      }),
    });
    await render(SupporterBadge);
    await render(SupporterCorner);
    await settle();
    await expect.element(page.getByRole('link', { name: /supporter_badge\. supporter_tip_you/ })).toBeVisible();
    await expect.element(page.getByTestId('supporter-card-big')).not.toBeInTheDocument();
  });
});

describe('SupporterPage', () => {
  const pageState = (overrides: Partial<SupporterStateResponseDto> = {}) => ({
    getSupporterState: () => ({ status: 200, json: { ...base, ...overrides } }),
    supporterOpened: () => ({ status: 204 }),
  });

  test('the Give form posts the amount, design, flower and return address to the checkout', async ({ api, settle }) => {
    api.on(pageState({ design: Design.B, flower: 0 }));
    await render(SupporterPage);
    await settle();
    await expect.element(page.getByRole('button', { name: /^€10 supporter/ })).toHaveAttribute('aria-pressed', 'true');
    await userEvent.click(page.getByRole('button', { name: /^€50 supporter/ }));
    const form = document.querySelector<HTMLFormElement>('form[method="POST"]')!;
    expect(form.action).toBe('https://supporter.example/checkout');
    expect(Object.fromEntries(new FormData(form))).toEqual({
      amount: '50',
      design: 'B',
      flower: '0',
      returnUrl: location.origin,
    });
    expect(api.supporterOpened).toHaveBeenCalled();
  });

  test('design C flower 1 shows the full-colour logo, without asking for any photos', async ({ api, settle }) => {
    // No searchRandom handler: the fixture fails any request a test does not answer.
    api.on(pageState({ design: Design.C, flower: 1 }));
    const { container } = await render(SupporterPage);
    await settle();
    const logo = container.querySelector('svg.supporter-mine');
    expect(logo).not.toBeNull();
    expect(logo!.querySelectorAll('image')).toHaveLength(0);
    expect(logo!.querySelectorAll('path')).toHaveLength(5);
    await expect.element(page.getByRole('heading', { name: 'supporter_c_title' })).toBeVisible();
    expect(api.supporterOpened).toHaveBeenCalled();
  });

  test('an Other amount below €3 disables Give', async ({ api, settle }) => {
    api.on(pageState());
    await render(SupporterPage);
    await settle();
    await userEvent.click(page.getByRole('button', { name: /supporter_other/ }));
    const input = page.getByRole('spinbutton');
    await userEvent.clear(input);
    await userEvent.type(input, '2');
    await expect.element(page.getByRole('button', { name: /supporter_give_button/ })).toBeDisabled();
    await userEvent.clear(input);
    await userEvent.type(input, '3');
    await expect.element(page.getByRole('button', { name: /supporter_give_button/ })).toBeEnabled();
    expect(api.supporterOpened).toHaveBeenCalled();
  });

  test('a key in the URL fragment is redeemed and removed from the address', async ({ api, settle }) => {
    history.replaceState(null, '', `${location.pathname}#key=${KEY}`);
    api.on({
      ...pageState(),
      redeemSupporterKey: () => ({
        status: 200,
        json: { ...base, card: 'none', badge: 'supporter', until: '2027-02-22', isMine: true },
      }),
    });
    await render(SupporterPage);
    await settle();
    expect(api.redeemSupporterKey).toHaveBeenCalledWith({ body: { key: KEY } });
    expect(location.hash).toBe('');
    await expect.element(page.getByRole('heading', { name: 'supporter_thank_you' })).toBeVisible();
    // The celebration plays over the page, and the supporter date shows large under its label.
    await expect.element(page.getByTestId('supporter-celebration')).toBeInTheDocument();
    await expect.element(page.getByText('supporter_until_label')).toBeVisible();
    await expect.element(page.getByTestId('supporter-until-date')).not.toBeEmptyDOMElement();
  });

  test('a key kept across sign-in is redeemed after it', async ({ api, settle }) => {
    sessionStorage.setItem(PENDING_KEY, KEY);
    api.on({
      ...pageState(),
      redeemSupporterKey: () => ({
        status: 200,
        json: { ...base, card: 'none', badge: 'supporter', until: '2027-02-22', isMine: true },
      }),
    });
    await render(SupporterPage);
    await settle();
    expect(api.redeemSupporterKey).toHaveBeenCalledWith({ body: { key: KEY } });
    await expect.element(page.getByRole('heading', { name: 'supporter_thank_you' })).toBeVisible();
    expect(sessionStorage.getItem(PENDING_KEY)).toBeNull();
  });

  test('a server error keeps the key in the field and says to try again', async ({ api, settle }) => {
    history.replaceState(null, '', `${location.pathname}#key=${KEY}`);
    api.on({
      ...pageState(),
      redeemSupporterKey: () => ({ status: 500, json: { message: 'Internal', statusCode: 500 } }),
    });
    await render(SupporterPage);
    await settle();
    expect(api.redeemSupporterKey).toHaveBeenCalledWith({ body: { key: KEY } });
    await expect.element(page.getByRole('textbox', { name: 'supporter_key_label' })).toHaveValue(KEY);
    await expect.element(page.getByRole('alert')).toHaveTextContent('supporter_key_failed');
    expect(sessionStorage.getItem(PENDING_KEY)).toBe(KEY);
    sessionStorage.removeItem(PENDING_KEY);
  });

  test('a key the server rejects is shown once, then forgotten instead of retried on every visit', async ({
    api,
    settle,
  }) => {
    history.replaceState(null, '', `${location.pathname}#key=${KEY}`);
    api.on({
      ...pageState(),
      redeemSupporterKey: () => ({
        status: 400,
        json: { message: 'This is not a valid supporter key', statusCode: 400 },
      }),
    });
    await render(SupporterPage);
    await settle();
    expect(api.redeemSupporterKey).toHaveBeenCalledWith({ body: { key: KEY } });
    await expect.element(page.getByRole('textbox', { name: 'supporter_key_label' })).toHaveValue(KEY);
    await expect.element(page.getByRole('alert')).toHaveTextContent('supporter_key_invalid');
    expect(sessionStorage.getItem(PENDING_KEY)).toBeNull();
  });

  test('a pasted key is redeemed and shows thanks', async ({ api, settle }) => {
    api.on({
      ...pageState(),
      redeemSupporterKey: () => ({
        status: 200,
        json: { ...base, card: 'none', badge: 'supporter', until: '2027-02-22', isMine: true },
      }),
    });
    await render(SupporterPage);
    await settle();
    await userEvent.click(page.getByRole('button', { name: 'supporter_have_key' }));
    await userEvent.type(page.getByRole('textbox', { name: 'supporter_key_label' }), KEY);
    await userEvent.click(page.getByRole('button', { name: 'supporter_activate' }));
    await settle();
    expect(api.supporterOpened).toHaveBeenCalled();
    expect(api.redeemSupporterKey).toHaveBeenCalledWith({ body: { key: KEY } });
    await expect.element(page.getByRole('heading', { name: 'supporter_thank_you' })).toBeVisible();
  });

  test('an invalid pasted key shows an error', async ({ api, settle }) => {
    api.on({
      ...pageState(),
      redeemSupporterKey: () => ({ status: 400, json: { message: 'Invalid supporter key', statusCode: 400 } }),
    });
    await render(SupporterPage);
    await settle();
    await userEvent.click(page.getByRole('button', { name: 'supporter_have_key' }));
    await userEvent.type(page.getByRole('textbox', { name: 'supporter_key_label' }), 'GS1-BAD');
    await userEvent.click(page.getByRole('button', { name: 'supporter_activate' }));
    await settle();
    await expect.element(page.getByRole('alert')).toHaveTextContent('supporter_key_invalid');
    expect(api.supporterOpened).toHaveBeenCalled();
    expect(api.redeemSupporterKey).toHaveBeenCalledWith({ body: { key: 'GS1-BAD' } });
  });
});
