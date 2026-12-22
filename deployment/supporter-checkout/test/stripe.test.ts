import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { createStripeClient } from '../src/stripe.ts';

const fakeFetch = (responses: Record<string, unknown>) => {
  const calls: Array<{ url: string; init?: RequestInit }> = [];
  const fetcher = (input: string | URL | Request, init?: RequestInit) => {
    const url = String(input);
    calls.push({ url, init });
    const match = Object.keys(responses).find((prefix) =>
      url.startsWith(prefix),
    );
    return Promise.resolve(
      new Response(JSON.stringify(match ? responses[match] : {}), {
        status: match ? 200 : 404,
      }),
    );
  };
  return { fetcher: fetcher as typeof fetch, calls };
};

const intent = {
  created: 1_798_000_000,
  status: 'succeeded',
  currency: 'eur',
  amount: 1000,
  metadata: { recoveryCode: 'ABCDEFGHJKMNP', design: 'A', flower: '0' },
  latest_charge: { billing_details: { email: 'anna@example.com' } },
};

describe('createStripeClient', () => {
  it('creates a session with a form body and the secret key', async () => {
    const { fetcher, calls } = fakeFetch({
      'https://api.stripe.com/v1/checkout/sessions': { id: 'cs_1', url: 'u' },
    });
    const client = createStripeClient('sk_test_x', fetcher);
    assert.deepEqual(await client.createSession({ mode: 'payment' }), {
      id: 'cs_1',
      url: 'u',
    });
    assert.equal(calls[0].init?.method, 'POST');
    assert.equal(
      new Headers(calls[0].init?.headers).get('authorization'),
      'Bearer sk_test_x',
    );
    // Pinned, so a Stripe API change cannot reach this service until the pin is moved and tested.
    assert.equal(
      new Headers(calls[0].init?.headers).get('stripe-version'),
      '2026-12-16.endive',
    );
    assert.equal(String(calls[0].init?.body), 'mode=payment');
  });

  it('reads a session from its PaymentIntent, so /done and /recover date the key the same', async () => {
    const { fetcher, calls } = fakeFetch({
      'https://api.stripe.com/v1/checkout/sessions/cs_1': {
        created: 1,
        payment_status: 'paid',
        payment_intent: intent,
      },
    });
    const session = await createStripeClient('sk', fetcher).getSession('cs_1');
    assert.deepEqual(session, {
      paid: true,
      created: intent.created,
      currency: 'eur',
      amountTotal: 1000,
      metadata: intent.metadata,
    });
    assert.match(calls[0].url, /expand%5B%5D=payment_intent/);
  });

  it('an unpaid session without a PaymentIntent is not paid', async () => {
    const { fetcher } = fakeFetch({
      'https://api.stripe.com/v1/checkout/sessions/cs_2': {
        created: 1,
        payment_status: 'unpaid',
        payment_intent: null,
      },
    });
    assert.equal(
      (await createStripeClient('sk', fetcher).getSession('cs_2'))?.paid,
      false,
    );
  });

  it('a missing session is null', async () => {
    const { fetcher } = fakeFetch({});
    assert.equal(
      await createStripeClient('sk', fetcher).getSession('cs_9'),
      null,
    );
  });

  it('finds a payment by recovery code with its email', async () => {
    const { fetcher, calls } = fakeFetch({
      'https://api.stripe.com/v1/payment_intents/search': { data: [intent] },
    });
    const payment = await createStripeClient('sk', fetcher).findPayment(
      'ABCDEFGHJKMNP',
    );
    assert.deepEqual(payment?.emails, ['anna@example.com']);
    assert.equal(payment?.succeeded, true);
    assert.equal(
      new URL(calls[0].url).searchParams.get('query'),
      "metadata['recoveryCode']:'ABCDEFGHJKMNP'",
    );
  });

  it('a payment also matches the receipt email and the email typed at checkout', async () => {
    const { fetcher } = fakeFetch({
      'https://api.stripe.com/v1/payment_intents/search': {
        data: [
          {
            ...intent,
            id: 'pi_1',
            receipt_email: 'Receipt@Example.com',
            latest_charge: { billing_details: { email: null } },
          },
        ],
      },
      'https://api.stripe.com/v1/checkout/sessions?payment_intent=pi_1': {
        data: [{ customer_details: { email: 'typed@example.com' } }],
      },
    });
    const payment = await createStripeClient('sk', fetcher).findPayment(
      'ABCDEFGHJKMNP',
    );
    assert.deepEqual(payment?.emails, [
      'receipt@example.com',
      'typed@example.com',
    ]);
  });

  it('prefers the succeeded payment when the search finds several', async () => {
    const { fetcher } = fakeFetch({
      'https://api.stripe.com/v1/payment_intents/search': {
        data: [
          { ...intent, status: 'canceled', created: 1 },
          { ...intent, created: 2 },
        ],
      },
    });
    const payment = await createStripeClient('sk', fetcher).findPayment(
      'ABCDEFGHJKMNP',
    );
    assert.equal(payment?.succeeded, true);
    assert.equal(payment?.created, 2);
  });

  it('refuses codes that could break the search query', async () => {
    const { fetcher, calls } = fakeFetch({});
    assert.equal(
      await createStripeClient('sk', fetcher).findPayment(
        "x' OR status:'succeeded",
      ),
      null,
    );
    assert.equal(calls.length, 0);
  });
});
