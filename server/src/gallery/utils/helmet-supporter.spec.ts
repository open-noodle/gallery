import type { HelmetOptions } from 'helmet';
import { afterEach, describe, expect, it } from 'vitest';
import { withSupporterFormAction } from 'src/gallery/utils/helmet-supporter.js';

const policy = (): HelmetOptions => ({
  contentSecurityPolicy: { directives: { 'default-src': ["'self'"], 'form-action': ["'self'"] } },
});
const formAction = (config: HelmetOptions) =>
  (config.contentSecurityPolicy as { directives: Record<string, string[]> }).directives['form-action'];

describe('withSupporterFormAction', () => {
  afterEach(() => {
    delete process.env.GALLERY_SUPPORTER_ENABLED;
    delete process.env.GALLERY_SUPPORTER_URL;
  });

  it('lets the supporter page post to the checkout origin when the programme is on', () => {
    process.env.GALLERY_SUPPORTER_ENABLED = 'true';
    expect(formAction(withSupporterFormAction(policy()))).toEqual(["'self'", 'https://supporter.opennoodle.de']);
    process.env.GALLERY_SUPPORTER_URL = 'http://supporter.test/some/path';
    expect(formAction(withSupporterFormAction(policy()))).toEqual(["'self'", 'http://supporter.test']);
  });

  it("adds the origin to helmet's default form-action 'self' when the policy names none (server/helmet.json)", () => {
    process.env.GALLERY_SUPPORTER_ENABLED = 'true';
    const bare: HelmetOptions = { contentSecurityPolicy: { directives: { 'default-src': ["'self'"] } } };
    expect(formAction(withSupporterFormAction(bare))).toEqual(["'self'", 'https://supporter.opennoodle.de']);
  });

  it('changes nothing when the programme is off, or there is no policy', () => {
    const config = policy();
    expect(withSupporterFormAction(config)).toBe(config);
    process.env.GALLERY_SUPPORTER_ENABLED = 'true';
    expect(withSupporterFormAction({ contentSecurityPolicy: false })).toEqual({ contentSecurityPolicy: false });
  });
});
