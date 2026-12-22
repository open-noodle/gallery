import type { HelmetOptions } from 'helmet';
import { supporterEnabled, supporterUrl } from 'src/gallery/utils/supporter-env.js';

/** Where the checkout service sends the form post on with a 303; Chromium checks form-action on every redirect. */
const STRIPE_CHECKOUT_ORIGIN = 'https://checkout.stripe.com';

/**
The supporter page's Give button is a form that posts to the checkout service on another origin, which the stock
policy (`form-action 'self'`) blocks. With the programme on, that origin and Stripe Checkout's are added; otherwise
the config is returned unchanged.
*/
export const withSupporterFormAction = (config: HelmetOptions): HelmetOptions => {
  const csp = config.contentSecurityPolicy;
  if (!supporterEnabled() || !csp || typeof csp === 'boolean' || !csp.directives) {
    return config;
  }
  // server/helmet.json names no form-action, so helmet applies its default, 'self'.
  const current = csp.directives['form-action'];
  const sources = Array.isArray(current) ? current : ["'self'"];
  let origin: string;
  try {
    origin = new URL(supporterUrl()).origin;
  } catch {
    return config;
  }
  const added = [origin, STRIPE_CHECKOUT_ORIGIN].filter((source) => !sources.includes(source));
  if (added.length === 0) {
    return config;
  }
  return {
    ...config,
    contentSecurityPolicy: { ...csp, directives: { ...csp.directives, 'form-action': [...sources, ...added] } },
  };
};
