import assert from 'node:assert/strict';
import { before, describe, it } from 'node:test';
import {
  decodeKey,
  importPublicKey,
  keyIdFromRecoveryCode,
} from '../../../server/src/gallery/utils/supporter-key.ts';
import { createHandler, type Env, type StripeClient } from '../src/handler.ts';
import { createRateLimiter } from '../src/rate-limit.ts';

const BASE = 'https://supporter.example';
let env: Env;
let publicKeys: Record<number, CryptoKey>;

before(async () => {
  const pair = (await crypto.subtle.generateKey({ name: 'Ed25519' }, true, [
    'sign',
    'verify',
  ])) as CryptoKeyPair;
  const pkcs8 = new Uint8Array(
    await crypto.subtle.exportKey('pkcs8', pair.privateKey),
  );
  const raw = new Uint8Array(
    await crypto.subtle.exportKey('raw', pair.publicKey),
  );
  publicKeys = { 1: await importPublicKey(raw) };
  env = {
    SIGNING_KEY: btoa(String.fromCodePoint(...pkcs8)),
    SIGNING_KEY_ID: '1',
    STATE_SECRET: 'state-secret-state-secret',
    ADMIN_SECRET: 'admin-secret-admin-secret-admin-secret',
    PUBLIC_URL: BASE,
  };
});

/** A fake Stripe holding one session per checkout. */
const fakeStripe = (
  overrides: {
    paid?: boolean;
    email?: string;
    /** The email typed at checkout, when it differs from the one the card or PayPal account reports. */
    checkoutEmail?: string;
    amountTotal?: number;
  } = {},
) => {
  const created: Array<Record<string, string>> = [];
  const intents: Array<{
    metadata: Record<string, string>;
    email: string;
    status: string;
    created: number;
  }> = [];
  const client: StripeClient = {
    createSession(params) {
      created.push(params);
      intents.push({
        metadata: {
          design: params['payment_intent_data[metadata][design]'],
          flower: params['payment_intent_data[metadata][flower]'],
          recoveryCode: params['payment_intent_data[metadata][recoveryCode]'],
        },
        email: overrides.email ?? 'Anna@Example.com',
        status: overrides.paid === false ? 'requires_action' : 'succeeded',
        created: 1_798_000_000,
      });
      return Promise.resolve({
        id: `cs_${created.length}`,
        url: `https://checkout.stripe.test/${created.length}`,
      });
    },
    getSession(id) {
      const index = Number(id.slice(3)) - 1;
      const params = created[index];
      if (!params) {
        return Promise.resolve(null);
      }
      return Promise.resolve({
        created: 1_798_000_000,
        paid: overrides.paid !== false,
        currency: 'eur',
        amountTotal:
          overrides.amountTotal ??
          Number(params['line_items[0][price_data][unit_amount]']),
        metadata: intents[index].metadata,
      });
    },
    findPayment(code) {
      const intent = intents.find(
        (item) => item.metadata.recoveryCode === code,
      );
      return Promise.resolve(
        intent
          ? {
              created: intent.created,
              succeeded: intent.status === 'succeeded',
              emails: [intent.email, overrides.checkoutEmail ?? ''].filter(
                Boolean,
              ),
              currency: 'eur',
              amountTotal: Number(
                created[intents.indexOf(intent)][
                  'line_items[0][price_data][unit_amount]'
                ],
              ),
              metadata: intent.metadata,
            }
          : null,
      );
    },
  };
  return { client, created };
};

const form = (values: Record<string, string>) =>
  new Request(`${BASE}/checkout`, {
    method: 'POST',
    headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams(values),
  });

const giveForm = (overrides: Record<string, string> = {}) =>
  form({
    amount: '10',
    design: 'C',
    flower: '3',
    returnUrl: 'https://photos.example',
    ...overrides,
  });

const checkout = async (
  stripe: StripeClient,
  overrides: Record<string, string> = {},
) => {
  const response = await createHandler(env, stripe)(giveForm(overrides));
  assert.equal(response.status, 303);
  return response;
};

const successUrl = (created: Array<Record<string, string>>, index = 0) =>
  created[index].success_url.replace(
    '{CHECKOUT_SESSION_ID}',
    `cs_${index + 1}`,
  );

const keyFrom = (html: string) => html.match(/GS1-[0-9A-Z]{125}/)?.[0];

describe('POST /checkout', () => {
  it('creates a supporter pass session and redirects to Stripe', async () => {
    const { client, created } = fakeStripe();
    const response = await checkout(client);
    assert.equal(
      response.headers.get('location'),
      'https://checkout.stripe.test/1',
    );
    const params = created[0];
    assert.equal(params.mode, 'payment');
    assert.equal(params['allowed_payment_method_types[0]'], 'card');
    assert.equal(params['allowed_payment_method_types[1]'], 'paypal');
    assert.equal(params['line_items[0][price_data][currency]'], 'eur');
    assert.equal(params['line_items[0][price_data][unit_amount]'], '1000');
    assert.equal(
      params['line_items[0][price_data][product_data][name]'],
      'Gallery supporter pass',
    );
    assert.equal(params['adaptive_pricing[enabled]'], 'false');
    assert.equal(params['payment_intent_data[metadata][months]'], '2');
    assert.match(
      params['payment_intent_data[metadata][recoveryCode]'],
      /^[0-9A-Z]{13}$/,
    );
    assert.match(
      params['payment_intent_data[description]'],
      /^Gallery supporter pass, 2 months, code [0-9A-Z]{13}$/,
    );
    assert.ok(
      params.success_url.startsWith(
        `${BASE}/done?session_id={CHECKOUT_SESSION_ID}&state=`,
      ),
    );
    assert.equal(params.cancel_url, 'https://photos.example/supporter');
  });

  it('never sends the word donation to Stripe', async () => {
    const { client, created } = fakeStripe();
    await checkout(client);
    assert.doesNotMatch(JSON.stringify(created).toLowerCase(), /donat/);
  });

  for (const [name, overrides] of [
    ['rejects 2 euros', { amount: '2' }],
    ['rejects 1001 euros', { amount: '1001' }],
    ['rejects a fraction', { amount: '5.5' }],
    ['rejects a bad design', { design: 'D' }],
    ['rejects a flower outside 0–4', { flower: '9' }],
    ['rejects non-http returnUrl', { returnUrl: 'javascript:alert(1)' }],
    ['rejects a garbage returnUrl', { returnUrl: 'not a url' }],
  ] as const) {
    it(name, async () => {
      const { client, created } = fakeStripe();
      const response = await createHandler(env, client)(giveForm(overrides));
      assert.equal(response.status, 400);
      assert.equal(created.length, 0);
    });
  }

  it('keeps only the origin of the returnUrl', async () => {
    const { client, created } = fakeStripe();
    await checkout(client, {
      returnUrl: 'https://photos.example/some/path?x=1',
    });
    assert.equal(created[0].cancel_url, 'https://photos.example/supporter');
  });

  it('flower is 0 for designs A and B', async () => {
    const { client, created } = fakeStripe();
    await checkout(client, { design: 'A', flower: '3' });
    assert.equal(created[0]['payment_intent_data[metadata][flower]'], '0');
  });
});

describe('GET /done', () => {
  it('shows the key and forwards to the Gallery', async () => {
    const { client, created } = fakeStripe();
    await checkout(client);
    const response = await createHandler(
      env,
      client,
    )(new Request(successUrl(created)));
    assert.equal(response.status, 200);
    assert.equal(response.headers.get('referrer-policy'), 'no-referrer');
    assert.equal(response.headers.get('cache-control'), 'no-store');
    const html = await response.text();
    const key = keyFrom(html);
    assert.ok(key);
    assert.ok(html.includes(`https://photos.example/supporter#key=${key}`));
    const payload = await decodeKey(key, publicKeys);
    assert.equal(payload?.months, 2);
    assert.equal(payload?.design, 'C');
    assert.equal(payload?.flower, 3);
  });

  it('done renders key when returnUrl unreachable', async () => {
    // The page always carries the key and a copy button; forwarding is only a convenience.
    const { client, created } = fakeStripe();
    await checkout(client, {
      returnUrl: 'http://gallery.tailnet.internal:2283',
    });
    const html = await (
      await createHandler(env, client)(new Request(successUrl(created)))
    ).text();
    assert.ok(keyFrom(html));
    assert.match(html, /Copy/);
    assert.match(html, /paste it on your Gallery/);
  });

  it('done forwards at once, and shows the key and code only when the forward did not work', async () => {
    const { client, created } = fakeStripe();
    await checkout(client);
    const code = created[0]['payment_intent_data[metadata][recoveryCode]'];
    const html = await (
      await createHandler(env, client)(new Request(successUrl(created)))
    ).text();
    // No visible delay: the recovery section is hidden and the script forwards immediately the first time.
    assert.doesNotMatch(html, /setTimeout/);
    assert.match(html, /<section id="recovery" hidden>/);
    assert.ok(html.includes(code));
    // A second visit (Back, or a Gallery that could not be reached) reveals it instead of forwarding again.
    assert.match(html, /sessionStorage/);
    assert.match(html, /recovery'\)\.hidden = false/);
  });

  it('pending shows the recovery code', async () => {
    const { client, created } = fakeStripe({ paid: false });
    await checkout(client);
    const code = created[0]['payment_intent_data[metadata][recoveryCode]'];
    const html = await (
      await createHandler(env, client)(new Request(successUrl(created)))
    ).text();
    assert.ok(html.includes(code));
  });

  it('done is idempotent', async () => {
    const { client, created } = fakeStripe();
    await checkout(client);
    const handler = createHandler(env, client);
    const first = keyFrom(
      await (await handler(new Request(successUrl(created)))).text(),
    );
    const second = keyFrom(
      await (await handler(new Request(successUrl(created)))).text(),
    );
    assert.equal(first, second);
  });

  it('months come from the EUR amount paid, not from metadata', async () => {
    const { client, created } = fakeStripe({ amountTotal: 5000 });
    await checkout(client);
    const key = keyFrom(
      await (
        await createHandler(env, client)(new Request(successUrl(created)))
      ).text(),
    );
    assert.equal((await decodeKey(key!, publicKeys))?.months, 12);
  });

  it('done shows pending when unpaid', async () => {
    const { client, created } = fakeStripe({ paid: false });
    await checkout(client);
    const response = await createHandler(
      env,
      client,
    )(new Request(successUrl(created)));
    const html = await response.text();
    assert.equal(keyFrom(html), undefined);
    assert.match(html, /still being confirmed/);
    assert.match(html, /\/recover/);
  });

  it('rejects edited state', async () => {
    const { client, created } = fakeStripe();
    await checkout(client);
    const url = new URL(successUrl(created));
    const [body, mac] = url.searchParams.get('state')!.split('.');
    const forged = btoa(
      JSON.stringify({
        ...JSON.parse(atob(body)),
        returnUrl: 'https://evil.example',
      }),
    );
    url.searchParams.set('state', `${forged}.${mac}`);
    const response = await createHandler(env, client)(new Request(url));
    assert.equal(response.status, 400);
    assert.equal(keyFrom(await response.text()), undefined);
  });

  it('state from another session rejected', async () => {
    const { client, created } = fakeStripe();
    await checkout(client);
    await checkout(client);
    const first = new URL(successUrl(created, 0));
    const second = new URL(successUrl(created, 1));
    first.searchParams.set('state', second.searchParams.get('state')!);
    const response = await createHandler(env, client)(new Request(first));
    assert.equal(response.status, 400);
  });

  it('escapes what it echoes', async () => {
    const { client, created } = fakeStripe();
    await checkout(client, { returnUrl: 'https://photos.example' });
    const url = new URL(successUrl(created));
    url.searchParams.set('session_id', '"><script>alert(1)</script>');
    const html = await (
      await createHandler(env, client)(new Request(url))
    ).text();
    assert.doesNotMatch(html, /<script>alert/);
  });
});

describe('/done before Stripe has finished', () => {
  it('shows the still-confirming page, not "not valid", while the payment has no details yet', async () => {
    const { client, created } = fakeStripe();
    await checkout(client);
    const early: StripeClient = {
      ...client,
      getSession: async (id) => {
        const session = await client.getSession(id);
        return session && { ...session, paid: false, metadata: {} };
      },
    };
    const response = await createHandler(
      env,
      early,
    )(new Request(successUrl(created)));
    const html = await response.text();
    assert.equal(response.status, 200);
    assert.ok(
      html.includes(created[0]['payment_intent_data[metadata][recoveryCode]']),
    );
  });
});

describe('/recover', () => {
  const recover = (client: StripeClient, code: string, email: string) =>
    createHandler(
      env,
      client,
    )(
      new Request(`${BASE}/recover`, {
        method: 'POST',
        headers: { 'content-type': 'application/x-www-form-urlencoded' },
        body: new URLSearchParams({ code, email }),
      }),
    );

  it('shows the form', async () => {
    const response = await createHandler(
      env,
      fakeStripe().client,
    )(new Request(`${BASE}/recover`));
    assert.match(await response.text(), /<form/);
  });

  it('recover returns same key as done', async () => {
    const { client, created } = fakeStripe();
    await checkout(client);
    const fromDone = keyFrom(
      await (
        await createHandler(env, client)(new Request(successUrl(created)))
      ).text(),
    );
    const code = created[0]['payment_intent_data[metadata][recoveryCode]'];
    const fromRecover = keyFrom(
      await (
        await recover(client, code.toLowerCase(), ' anna@example.COM ')
      ).text(),
    );
    assert.equal(fromRecover, fromDone);
  });

  it('recover wrong email → not found', async () => {
    const { client, created } = fakeStripe();
    await checkout(client);
    const code = created[0]['payment_intent_data[metadata][recoveryCode]'];
    const html = await (await recover(client, code, 'someone@else.com')).text();
    assert.equal(keyFrom(html), undefined);
    assert.match(html, /couldn&#39;t find that payment yet/);
  });

  it('recover accepts the email typed at checkout when PayPal reports another', async () => {
    const { client, created } = fakeStripe({
      email: 'paypal-account@example.com',
      checkoutEmail: 'anna@example.com',
    });
    await checkout(client);
    const code = created[0]['payment_intent_data[metadata][recoveryCode]'];
    const html = await (await recover(client, code, 'Anna@example.com')).text();
    assert.ok(keyFrom(html));
  });

  it('recover with an empty email never matches a payment that has no email', async () => {
    const { client, created } = fakeStripe({ email: '' });
    await checkout(client);
    const code = created[0]['payment_intent_data[metadata][recoveryCode]'];
    assert.equal(
      keyFrom(await (await recover(client, code, '')).text()),
      undefined,
    );
  });

  it('recover of an unpaid payment → not found', async () => {
    const { client, created } = fakeStripe({ paid: false });
    await checkout(client);
    const code = created[0]['payment_intent_data[metadata][recoveryCode]'];
    assert.equal(
      keyFrom(await (await recover(client, code, 'anna@example.com')).text()),
      undefined,
    );
  });

  it('escapes the code it echoes', async () => {
    const html = await (
      await recover(fakeStripe().client, '"><script>x</script>', 'a@b.c')
    ).text();
    assert.doesNotMatch(html, /<script>x/);
  });
});

describe('/admin/key', () => {
  it('admin needs secret', async () => {
    const { client, created } = fakeStripe();
    await checkout(client);
    const code = created[0]['payment_intent_data[metadata][recoveryCode]'];
    const handler = createHandler(env, client);
    assert.equal(
      (await handler(new Request(`${BASE}/admin/key?code=${code}`))).status,
      401,
    );
    assert.equal(
      (
        await handler(
          new Request(`${BASE}/admin/key?code=${code}&secret=admin-secret`),
        )
      ).status,
      401,
      'the secret is only accepted in a header',
    );
    const response = await handler(
      new Request(`${BASE}/admin/key?code=${code}`, {
        headers: { 'x-admin-secret': 'admin-secret-admin-secret-admin-secret' },
      }),
    );
    assert.equal(response.status, 200);
    const key = (await response.text()).trim();
    assert.ok(keyIdFromRecoveryCode(code));
    assert.equal((await decodeKey(key, publicKeys))?.months, 2);
  });
});

describe('rate limit', () => {
  const post = (path: string, ip: string, body: Record<string, string>) =>
    new Request(`${BASE}${path}`, {
      method: 'POST',
      headers: {
        'content-type': 'application/x-www-form-urlencoded',
        'x-client-ip': ip,
      },
      body: new URLSearchParams(body),
    });

  it('refuses the 11th recovery lookup from one visitor in 10 minutes without asking Stripe', async () => {
    let now = 0;
    const limiter = createRateLimiter(() => now);
    let lookups = 0;
    const { client } = fakeStripe();
    const counting: StripeClient = {
      ...client,
      findPayment: (code) => {
        lookups++;
        return client.findPayment(code);
      },
    };
    const handler = createHandler(env, counting, limiter);
    const form = { code: '0000000000000', email: 'a@example.com' };
    for (let i = 0; i < 10; i++) {
      assert.equal(
        (await handler(post('/recover', '1.1.1.1', form))).status,
        200,
      );
    }
    const refused = await handler(post('/recover', '1.1.1.1', form));
    assert.equal(refused.status, 429);
    assert.match(await refused.text(), /receipt/);
    assert.equal(lookups, 10);
    assert.equal(
      (await handler(post('/recover', '2.2.2.2', form))).status,
      200,
    );
    now += 10 * 60 * 1000;
    assert.equal(
      (await handler(post('/recover', '1.1.1.1', form))).status,
      200,
    );
  });

  it('does not lump unidentified visitors into one shared count', async () => {
    const limiter = createRateLimiter(() => 0);
    const handler = createHandler(env, fakeStripe().client, limiter);
    const form = new URLSearchParams({
      code: '0000000000000',
      email: 'a@example.com',
    });
    for (let i = 0; i < 12; i++) {
      const response = await handler(
        new Request(`${BASE}/recover`, {
          method: 'POST',
          headers: { 'content-type': 'application/x-www-form-urlencoded' },
          body: form,
        }),
      );
      assert.equal(response.status, 200);
    }
  });

  it('limits new checkouts per visitor too', async () => {
    const limiter = createRateLimiter(() => 0);
    const { client, created } = fakeStripe();
    const handler = createHandler(env, client, limiter);
    const form = {
      amount: '10',
      design: 'A',
      flower: '0',
      returnUrl: 'https://gallery.example',
    };
    for (let i = 0; i < 20; i++) {
      assert.equal(
        (await handler(post('/checkout', '1.1.1.1', form))).status,
        303,
      );
    }
    assert.equal(
      (await handler(post('/checkout', '1.1.1.1', form))).status,
      429,
    );
    assert.equal(created.length, 20);
  });
});

describe('errors', () => {
  it('a Stripe failure after paying still tells the payer how to get their key', async () => {
    const { client } = fakeStripe();
    const failing: StripeClient = {
      ...client,
      getSession: () => Promise.reject(new Error('Stripe answered 500')),
    };
    const response = await createHandler(
      env,
      failing,
    )(new Request(`${BASE}/done?session_id=cs_1&state=x`));
    assert.equal(response.status, 502);
    const html = await response.text();
    assert.match(html, /receipt/);
    assert.ok(html.includes(`href="${BASE}/recover"`));
  });
});

describe('configuration', () => {
  it('accepts the test signing key 255 only with ALLOW_TEST_SIGNING_KEY=true', async () => {
    const testEnv = {
      ...env,
      SIGNING_KEY_ID: '255',
      ALLOW_TEST_SIGNING_KEY: 'true',
    } as unknown as Env;
    const response = await createHandler(
      testEnv,
      fakeStripe().client,
    )(new Request(`${BASE}/recover`));
    assert.equal(response.status, 200);
  });

  for (const [name, change] of [
    ['SIGNING_KEY_ID unset', { SIGNING_KEY_ID: undefined }],
    ['SIGNING_KEY_ID out of range', { SIGNING_KEY_ID: '255' }],
    ['ADMIN_SECRET unset', { ADMIN_SECRET: undefined }],
    ['ADMIN_SECRET short', { ADMIN_SECRET: 'short' }],
    ['STATE_SECRET unset', { STATE_SECRET: undefined }],
    ['SIGNING_KEY not a key', { SIGNING_KEY: 'bm90IGEga2V5' }],
  ] as const) {
    it(`refuses every request when ${name}`, async () => {
      const handler = createHandler(
        { ...env, ...change } as unknown as Env,
        fakeStripe().client,
      );
      for (const request of [
        new Request(`${BASE}/admin/key?code=0000000000000`),
        new Request(`${BASE}/checkout`, {
          method: 'POST',
          body: new FormData(),
        }),
        new Request(`${BASE}/recover`),
      ]) {
        assert.equal((await handler(request)).status, 500);
      }
    });
  }
});
