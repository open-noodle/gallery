// Entry for fetch-style hosts (Cloudflare Workers, Deno Deploy, Bun): `export default { fetch }`.
import { createHandler, type Env } from './handler.ts';
import { sharedRateLimiter } from './rate-limit.ts';
import { createStripeClient } from './stripe.ts';

export default {
  fetch(request: Request, env: Env & { STRIPE_SECRET_KEY: string }) {
    return createHandler(
      env,
      createStripeClient(env.STRIPE_SECRET_KEY),
      sharedRateLimiter,
    )(request);
  },
};
