// Entry for a plain Node host (Node 22.18+): `node src/serve.ts`, configured through the environment (README).
import { createServer } from 'node:http';
import { Readable } from 'node:stream';
import { createHandler, type Env } from './handler.ts';
import { sharedRateLimiter } from './rate-limit.ts';
import { createStripeClient } from './stripe.ts';

const required = [
  'STRIPE_SECRET_KEY',
  'SIGNING_KEY',
  'SIGNING_KEY_ID',
  'STATE_SECRET',
  'ADMIN_SECRET',
  'PUBLIC_URL',
];
const missing = required.filter((name) => !process.env[name]);
if (missing.length > 0) {
  console.error(`Missing environment variables: ${missing.join(', ')}`);
  process.exit(1);
}

const env = process.env as unknown as Env & { STRIPE_SECRET_KEY: string };
const handle = createHandler(
  env,
  createStripeClient(env.STRIPE_SECRET_KEY),
  sharedRateLimiter,
);
// Behind a reverse proxy set TRUST_PROXY=true so the visitor is the X-Forwarded-For client, not the proxy.
const trustProxy = process.env.TRUST_PROXY === 'true';
const port = Number(process.env.PORT ?? 8787);

createServer(async (req, res) => {
  const body =
    req.method === 'GET' || req.method === 'HEAD'
      ? undefined
      : (Readable.toWeb(req) as ReadableStream);
  // Only this server says who the visitor is: headers a client sent claiming that are dropped.
  const headers = { ...req.headers } as Record<string, string>;
  delete headers['cf-connecting-ip'];
  const forwarded = String(req.headers['x-forwarded-for'] ?? '')
    .split(',')[0]
    .trim();
  headers['x-client-ip'] =
    (trustProxy && forwarded) || req.socket.remoteAddress || 'unknown';
  const request = new Request(new URL(req.url ?? '/', env.PUBLIC_URL), {
    method: req.method,
    headers,
    body,
    duplex: 'half',
  } as RequestInit);
  const response = await handle(request);
  res.writeHead(response.status, Object.fromEntries(response.headers));
  res.end(Buffer.from(await response.arrayBuffer()));
}).listen(port, () => console.log(`supporter checkout listening on ${port}`));
