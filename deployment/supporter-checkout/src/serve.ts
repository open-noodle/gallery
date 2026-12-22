// Entry for a plain Node host (Node 22.18+): `node src/serve.ts`, configured through the environment (README).
import { createServer } from 'node:http';
import { Readable } from 'node:stream';
import { createHandler, type Env } from './handler.ts';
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
const handle = createHandler(env, createStripeClient(env.STRIPE_SECRET_KEY));
const port = Number(process.env.PORT ?? 8787);

createServer(async (req, res) => {
  const body =
    req.method === 'GET' || req.method === 'HEAD'
      ? undefined
      : (Readable.toWeb(req) as ReadableStream);
  const request = new Request(new URL(req.url ?? '/', env.PUBLIC_URL), {
    method: req.method,
    headers: req.headers as Record<string, string>,
    body,
    duplex: 'half',
  } as RequestInit);
  const response = await handle(request);
  res.writeHead(response.status, Object.fromEntries(response.headers));
  res.end(Buffer.from(await response.arrayBuffer()));
}).listen(port, () => console.log(`supporter checkout listening on ${port}`));
