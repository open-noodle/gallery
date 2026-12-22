import type { HelmetOptions } from 'helmet';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { withSupporterFormAction } from 'src/gallery/utils/helmet-supporter.js';
import { SUPPORTER_PUBLIC_KEYS } from 'src/gallery/utils/supporter-key.js';

const policy = (): HelmetOptions => ({
  contentSecurityPolicy: { directives: { 'default-src': ["'self'"], 'form-action': ["'self'"] } },
});
const formAction = (config: HelmetOptions) =>
  (config.contentSecurityPolicy as { directives: Record<string, string[]> }).directives['form-action'];

// Any valid 32-byte Ed25519 public key, so the programme counts as configured.
const TEST_KEYS = JSON.stringify({ 255: 'X+tttLh/ti8NnvdLp5nYk3RyNznBKsUB78d4EUjolI8=' });
const STRIPE = 'https://checkout.stripe.com';

/** A build without the built-in production key (a fork that strips it), for the duration of one test. */
const withoutBuiltInKeys = async (run: () => unknown) => {
  const saved = { ...SUPPORTER_PUBLIC_KEYS };
  for (const id of Object.keys(saved)) {
    delete SUPPORTER_PUBLIC_KEYS[Number(id)];
  }
  try {
    await run();
  } finally {
    Object.assign(SUPPORTER_PUBLIC_KEYS, saved);
  }
};

describe('withSupporterFormAction', () => {
  beforeEach(() => {
    process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS = TEST_KEYS;
  });
  afterEach(() => {
    delete process.env.GALLERY_SUPPORTER_ENABLED;
    delete process.env.GALLERY_SUPPORTER_URL;
    delete process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS;
  });

  it('lets the supporter page post to the checkout origin when the programme is on', () => {
    process.env.GALLERY_SUPPORTER_ENABLED = 'true';
    expect(formAction(withSupporterFormAction(policy()))).toEqual([
      "'self'",
      'https://supporter.opennoodle.de',
      STRIPE,
    ]);
    process.env.GALLERY_SUPPORTER_URL = 'http://supporter.test/some/path';
    expect(formAction(withSupporterFormAction(policy()))).toEqual(["'self'", 'http://supporter.test', STRIPE]);
  });

  it("adds the origin to helmet's default form-action 'self' when the policy names none (server/helmet.json)", () => {
    process.env.GALLERY_SUPPORTER_ENABLED = 'true';
    const bare: HelmetOptions = { contentSecurityPolicy: { directives: { 'default-src': ["'self'"] } } };
    expect(formAction(withSupporterFormAction(bare))).toEqual(["'self'", 'https://supporter.opennoodle.de', STRIPE]);
  });

  // Chromium checks form-action on every redirect of a form post, and the checkout answers with a 303 to Stripe.
  it('also allows the Stripe Checkout origin the checkout service redirects the form post to', () => {
    process.env.GALLERY_SUPPORTER_ENABLED = 'true';
    expect(formAction(withSupporterFormAction(policy()))).toContain(STRIPE);
  });

  it('changes nothing when the switch is on but no supporter key is configured', async () => {
    process.env.GALLERY_SUPPORTER_ENABLED = 'true';
    delete process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS;
    await withoutBuiltInKeys(() => {
      const config = policy();
      expect(withSupporterFormAction(config)).toBe(config);
    });
  });

  it('changes nothing when the programme is off, or there is no policy', () => {
    const config = policy();
    expect(withSupporterFormAction(config)).toBe(config);
    process.env.GALLERY_SUPPORTER_ENABLED = 'true';
    expect(withSupporterFormAction({ contentSecurityPolicy: false })).toEqual({ contentSecurityPolicy: false });
  });
});
