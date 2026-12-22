// A minimal Stripe REST client (no SDK, so the function has no dependencies to keep up to date).
import type { StripeClient } from './handler.ts';

/** The Stripe API version this client is written and tested against. Move it only with a test run in test mode. */
export const STRIPE_VERSION = '2026-12-16.endive';

const API = 'https://api.stripe.com/v1';

interface PaymentIntent {
  id?: string;
  created: number;
  receipt_email?: string | null;
  status: string;
  currency: string;
  amount: number;
  metadata: Record<string, string>;
  latest_charge?: { billing_details?: { email?: string | null } } | null;
}

export const createStripeClient = (
  secretKey: string,
  fetcher: typeof fetch = fetch,
): StripeClient => {
  const call = async <T>(
    path: string,
    init: { method?: string; body?: URLSearchParams } = {},
  ): Promise<T | null> => {
    const response = await fetcher(`${API}${path}`, {
      method: init.method ?? 'GET',
      headers: {
        authorization: `Bearer ${secretKey}`,
        'stripe-version': STRIPE_VERSION,
        'content-type': 'application/x-www-form-urlencoded',
      },
      body: init.body,
    });
    if (response.status === 404) {
      return null;
    }
    if (!response.ok) {
      throw new Error(
        `Stripe ${path} answered ${response.status}: ${await response.text()}`,
      );
    }
    return (await response.json()) as T;
  };

  // The key is dated from the PaymentIntent in both /done and /recover, so both give the same key.
  const record = (pi: PaymentIntent) => ({
    created: pi.created,
    currency: pi.currency,
    amountTotal: pi.amount,
    metadata: pi.metadata ?? {},
  });

  return {
    async createSession(params) {
      const session = await call<{ id: string; url: string }>(
        '/checkout/sessions',
        {
          method: 'POST',
          body: new URLSearchParams(params),
        },
      );
      if (!session) {
        throw new Error('Stripe did not create a session');
      }
      return { id: session.id, url: session.url };
    },

    async getSession(id) {
      const session = await call<{
        payment_status: string;
        payment_intent: PaymentIntent | null;
      }>(
        `/checkout/sessions/${encodeURIComponent(id)}?${new URLSearchParams({ 'expand[]': 'payment_intent' })}`,
      );
      if (!session) {
        return null;
      }
      const pi = session.payment_intent;
      if (!pi) {
        return {
          paid: false,
          created: 0,
          currency: 'eur',
          amountTotal: 0,
          metadata: {},
        };
      }
      return { paid: session.payment_status === 'paid', ...record(pi) };
    },

    async findPayment(code) {
      if (!/^[0-9A-Z]{13}$/.test(code)) {
        return null;
      }
      const query = new URLSearchParams({
        query: `metadata['recoveryCode']:'${code}'`,
        'expand[]': 'data.latest_charge',
      });
      const result = await call<{ data: PaymentIntent[] }>(
        `/payment_intents/search?${query}`,
      );
      const pi =
        result?.data.find((item) => item.status === 'succeeded') ??
        result?.data[0];
      if (!pi) {
        return null;
      }
      // PayPal reports the PayPal account's email on the charge, which can differ from the one typed at checkout
      // (where the receipt went), so every email Stripe holds for the payment is accepted.
      const emails = [
        pi.latest_charge?.billing_details?.email,
        pi.receipt_email,
      ];
      if (pi.id) {
        try {
          const sessions = await call<{
            data: Array<{
              customer_details?: { email?: string | null } | null;
            }>;
          }>(`/checkout/sessions?payment_intent=${encodeURIComponent(pi.id)}`);
          emails.push(
            ...(sessions?.data ?? []).map(
              (item) => item.customer_details?.email,
            ),
          );
        } catch (error) {
          console.error(error);
        }
      }
      return {
        ...record(pi),
        succeeded: pi.status === 'succeeded',
        emails: [
          ...new Set(
            emails
              .map((email) => (email ?? '').trim().toLowerCase())
              .filter(Boolean),
          ),
        ],
      };
    },
  };
};
