import { type RateLimiter, visitorOf } from './rate-limit.ts';
// Gallery supporter checkout (specs/2026-12-21-supporter-program-design.md, "How it works"). Stateless: Stripe holds
// every payment, and a key is fully determined by its payment, so /done and /recover always give the same key.
import {
  dateToDay,
  encodeKey,
  keyIdFromRecoveryCode,
  monthsFor,
  recoveryCode,
  type SupporterDesign,
  type SupporterFlower,
} from '../../../server/src/gallery/utils/supporter-key.ts';
import { errorPage, pendingPage, recoverPage, thanksPage } from './pages.ts';
import { sameSecret, signState, verifyState } from './state.ts';

export interface Env {
  /** PKCS#8 Ed25519 private key, base64. */
  SIGNING_KEY: string;
  /** The id Gallery knows the matching public key by (SUPPORTER_PUBLIC_KEYS). */
  SIGNING_KEY_ID: string;
  STATE_SECRET: string;
  ADMIN_SECRET: string;
  /** This function's own base URL, e.g. https://supporter.opennoodle.de */
  PUBLIC_URL: string;
  /** Local testing only: accept SIGNING_KEY_ID=255, the test key. Never set where real payments are taken. */
  ALLOW_TEST_SIGNING_KEY?: string;
}

export interface PaidRecord {
  created: number;
  currency: string;
  amountTotal: number;
  metadata: Record<string, string>;
}

export interface StripeClient {
  createSession(
    params: Record<string, string>,
  ): Promise<{ id: string; url: string }>;
  /** The Checkout Session with its PaymentIntent metadata; `paid` = payment_status "paid". */
  getSession(id: string): Promise<(PaidRecord & { paid: boolean }) | null>;
  /** The PaymentIntent whose metadata recoveryCode matches, with every email (lower case) Stripe holds for it. */
  findPayment(
    code: string,
  ): Promise<(PaidRecord & { succeeded: boolean; emails: string[] }) | null>;
}

const MIN_EUR = 3;
const MAX_EUR = 1000;
const STATE_TTL_MS = 24 * 60 * 60 * 1000;
const DESIGNS = new Set(['A', 'B', 'C']);
const NOT_FOUND =
  "We couldn't find that payment yet. Check the code and email, or try again in a few minutes.";

const html = (body: string, status = 200) =>
  new Response(body, {
    status,
    headers: {
      'content-type': 'text/html; charset=utf-8',
      'referrer-policy': 'no-referrer',
      'cache-control': 'no-store',
      'x-content-type-options': 'nosniff',
    },
  });

const text = (body: string, status = 200) =>
  new Response(body, {
    status,
    headers: {
      'content-type': 'text/plain; charset=utf-8',
      'cache-control': 'no-store',
    },
  });

const originOf = (value: string) => {
  try {
    const url = new URL(value);
    return url.protocol === 'https:' || url.protocol === 'http:'
      ? url.origin
      : null;
  } catch {
    return null;
  }
};

const importSigningKey = (env: Env) =>
  crypto.subtle.importKey(
    'pkcs8',
    Uint8Array.from(atob(env.SIGNING_KEY), (c) =>
      c.codePointAt(0)!,
    ) as BufferSource,
    { name: 'Ed25519' },
    false,
    ['sign'],
  );

/** The key for a paid record: same record, same key. Null when the record is not a valid supporter pass. */
const keyFor = async (env: Env, record: PaidRecord): Promise<string | null> => {
  const keyId = keyIdFromRecoveryCode(record.metadata.recoveryCode ?? '');
  const design = record.metadata.design;
  const flower = Number(record.metadata.flower);
  if (
    !keyId ||
    record.currency !== 'eur' ||
    !DESIGNS.has(design) ||
    !(flower >= 0 && flower <= 4)
  ) {
    return null;
  }
  return encodeKey(
    {
      version: 1,
      signingKeyId: Number(env.SIGNING_KEY_ID),
      issuedDay: dateToDay(new Date(record.created * 1000)),
      months: monthsFor(Math.floor(record.amountTotal / 100)),
      design: design as SupporterDesign,
      flower: flower as SupporterFlower,
      keyId,
    },
    await importSigningKey(env),
  );
};

/** The fixed 16-byte PKCS#8 header of an Ed25519 private key; the 32-byte seed follows. */
const ED25519_PKCS8_HEADER = [
  0x30, 0x2e, 0x02, 0x01, 0x00, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x04,
  0x22, 0x04, 0x20,
];

const isEd25519Pkcs8 = (base64: string) => {
  try {
    const bytes = Uint8Array.from(atob(base64), (c) => c.codePointAt(0)!);
    return (
      bytes.length === 48 &&
      ED25519_PKCS8_HEADER.every((byte, index) => bytes[index] === byte)
    );
  } catch {
    return false;
  }
};

/** Why this env cannot issue keys safely, or null. Hosts without a start-up check (Workers) rely on this. */
export const configProblem = (env: Partial<Env>): string | null => {
  for (const name of [
    'SIGNING_KEY',
    'SIGNING_KEY_ID',
    'STATE_SECRET',
    'ADMIN_SECRET',
    'PUBLIC_URL',
  ] as const) {
    if (!env[name]) {
      return `${name} is not set`;
    }
  }
  const id = Number(env.SIGNING_KEY_ID);
  // 255 is the test key (e2e and local dev Gallerys accept it); only an explicit local switch allows it.
  const testKey = id === 255 && env.ALLOW_TEST_SIGNING_KEY === 'true';
  if (!testKey && (!Number.isInteger(id) || id < 1 || id > 254)) {
    return 'SIGNING_KEY_ID must be an integer from 1 to 254 (255 is the test key)';
  }
  if (env.ADMIN_SECRET!.length < 32 || env.STATE_SECRET!.length < 16) {
    return 'ADMIN_SECRET needs at least 32 characters and STATE_SECRET at least 16';
  }
  // Found here, not at /done after someone has paid.
  if (!isEd25519Pkcs8(env.SIGNING_KEY!)) {
    return 'SIGNING_KEY is not an Ed25519 private key (base64 PKCS#8, as npm run make-signing-key prints it)';
  }
  return null;
};

export const createHandler = (
  env: Env,
  stripe: StripeClient,
  allow: RateLimiter = () => true,
) => {
  const problem = configProblem(env);
  if (problem) {
    console.error(`supporter checkout misconfigured: ${problem}`);
    return (_request: Request) =>
      Promise.resolve(text('Supporter checkout is not configured', 500));
  }
  const recoverUrl = `${env.PUBLIC_URL}/recover`;
  const allowed = (bucket: string, request: Request) => {
    const visitor = visitorOf(request);
    return visitor === null || allow(bucket, visitor);
  };
  const tooMany = () =>
    html(
      errorPage(
        'Too many tries from here. Please wait ten minutes. If you already paid, nothing is lost: your key can be found with the code on your receipt.',
        recoverUrl,
      ),
      429,
    );

  const checkout = async (request: Request) => {
    const form = await request.formData();
    const amount = Number(form.get('amount'));
    const design = String(form.get('design') ?? '');
    const flowerInput = Number(form.get('flower'));
    const returnUrl = originOf(String(form.get('returnUrl') ?? ''));
    if (!Number.isInteger(amount) || amount < MIN_EUR || amount > MAX_EUR) {
      return html(
        errorPage(`Please choose an amount from €${MIN_EUR} to €${MAX_EUR}.`),
        400,
      );
    }
    if (
      !DESIGNS.has(design) ||
      !Number.isInteger(flowerInput) ||
      flowerInput < 0 ||
      flowerInput > 4 ||
      !returnUrl
    ) {
      return html(
        errorPage(
          'This link is not valid. Please start again from your Gallery.',
        ),
        400,
      );
    }
    const flower = design === 'C' ? flowerInput : 0;
    const months = monthsFor(amount);
    const code = recoveryCode(crypto.getRandomValues(new Uint8Array(8)));
    const state = await signState(
      { returnUrl, recoveryCode: code, exp: Date.now() + STATE_TTL_MS },
      env.STATE_SECRET,
    );
    const what =
      months > 0 ? `${months} month${months === 1 ? '' : 's'}` : 'thank you';
    const session = await stripe.createSession({
      mode: 'payment',
      'allowed_payment_method_types[0]': 'card',
      'allowed_payment_method_types[1]': 'paypal',
      'line_items[0][quantity]': '1',
      'line_items[0][price_data][currency]': 'eur',
      'line_items[0][price_data][unit_amount]': String(amount * 100),
      'line_items[0][price_data][product_data][name]': 'Gallery supporter pass',
      'adaptive_pricing[enabled]': 'false',
      'payment_intent_data[description]': `Gallery supporter pass, ${what}, code ${code}`,
      'payment_intent_data[metadata][design]': design,
      'payment_intent_data[metadata][flower]': String(flower),
      'payment_intent_data[metadata][months]': String(months),
      'payment_intent_data[metadata][recoveryCode]': code,
      success_url: `${env.PUBLIC_URL}/done?session_id={CHECKOUT_SESSION_ID}&state=${state}`,
      cancel_url: `${returnUrl}/supporter`,
    });
    return new Response(null, {
      status: 303,
      headers: { location: session.url, 'cache-control': 'no-store' },
    });
  };

  const done = async (url: URL) => {
    const state = await verifyState(
      url.searchParams.get('state') ?? '',
      env.STATE_SECRET,
    );
    const sessionId = url.searchParams.get('session_id') ?? '';
    const session = /^cs_[A-Za-z0-9_]+$/.test(sessionId)
      ? await stripe.getSession(sessionId)
      : null;
    // Stripe can send the payer back before the payment has its details; the signed state still names the code.
    if (session && state && !session.paid) {
      return html(pendingPage(recoverUrl, state.recoveryCode));
    }
    if (
      !session ||
      !state ||
      state.recoveryCode !== session.metadata.recoveryCode
    ) {
      return html(
        errorPage(
          'This page is not valid. If you paid, find your key with the code on your receipt.',
          recoverUrl,
        ),
        400,
      );
    }
    const key = await keyFor(env, session);
    if (!key) {
      return html(
        errorPage('This payment is not a Gallery supporter pass.'),
        400,
      );
    }
    return html(
      thanksPage(
        key,
        `${state.returnUrl}/supporter#key=${key}`,
        recoverUrl,
        state.recoveryCode,
      ),
    );
  };

  const recover = async (request: Request) => {
    const form = await request.formData();
    const code = String(form.get('code') ?? '')
      .trim()
      .toUpperCase();
    const email = String(form.get('email') ?? '')
      .trim()
      .toLowerCase();
    const payment = keyIdFromRecoveryCode(code)
      ? await stripe.findPayment(code)
      : null;
    const key =
      payment &&
      payment.succeeded &&
      email !== '' &&
      payment.emails.some((known) => known.trim().toLowerCase() === email)
        ? await keyFor(env, payment)
        : null;
    return key
      ? html(thanksPage(key, null, recoverUrl, code))
      : html(recoverPage({ code, message: NOT_FOUND }));
  };

  const adminKey = async (request: Request, url: URL) => {
    if (
      !sameSecret(request.headers.get('x-admin-secret') ?? '', env.ADMIN_SECRET)
    ) {
      return text('Unauthorized', 401);
    }
    const code = (url.searchParams.get('code') ?? '').trim().toUpperCase();
    const payment = keyIdFromRecoveryCode(code)
      ? await stripe.findPayment(code)
      : null;
    if (!payment) {
      return text('Not found', 404);
    }
    if (!payment.succeeded) {
      return text('Payment has not succeeded', 409);
    }
    const key = await keyFor(env, payment);
    return key ? text(`${key}\n`) : text('Not a supporter pass', 422);
  };

  return async (request: Request): Promise<Response> => {
    const url = new URL(request.url);
    try {
      if (request.method === 'POST' && url.pathname === '/checkout') {
        if (!allowed('checkout', request)) {
          return tooMany();
        }
        return await checkout(request);
      }
      if (request.method === 'GET' && url.pathname === '/done') {
        return await done(url);
      }
      if (url.pathname === '/recover') {
        if (request.method !== 'POST') {
          return html(recoverPage());
        }
        if (!allowed('recover', request)) {
          return tooMany();
        }
        return await recover(request);
      }
      if (request.method === 'GET' && url.pathname === '/admin/key') {
        return await adminKey(request, url);
      }
      return text('Not found', 404);
    } catch (error) {
      console.error(error);
      return html(
        errorPage(
          'Please try again in a moment. If you already paid, nothing is lost: your key can be found with the code on your receipt.',
          recoverUrl,
        ),
        502,
      );
    }
  };
};
