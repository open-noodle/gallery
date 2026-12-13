// A small OpenID provider for the end-to-end tests, as strict as a real one where the app could get it wrong: the redirect
// URI must be registered exactly, state and PKCE (S256) are required, a code is used once, within a minute, by the client
// and with the redirect URI it was made for, and with the verifier of its challenge.
import { createHash, createSign, generateKeyPairSync, randomUUID } from 'node:crypto';
import { createServer } from 'node:http';

const issuer = process.env.ISSUER;
const client = { id: 'gallery-native', secret: 'gallery-native-secret' };
const redirectUris = new Set(['app.immich:///oauth-callback']);
const { privateKey, publicKey } = generateKeyPairSync('rsa', { modulusLength: 2048 });
const kid = 'test';
const codes = new Map();
const tokens = new Map();

const base64 = (value) => Buffer.from(typeof value === 'string' ? value : JSON.stringify(value)).toString('base64url');
const sign = (claims) => {
  const content = `${base64({ alg: 'RS256', typ: 'JWT', kid })}.${base64(claims)}`;
  return `${content}.${createSign('RSA-SHA256').update(content).sign(privateKey, 'base64url')}`;
};
// Whatever the request carried goes back into the page only escaped.
const html = (text) =>
  String(text).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
// The redirect goes to the registered URI itself, never to a value taken from the request.
const registered = (uri) => [...redirectUris].find((known) => known === uri);
const profile = (login) => ({ sub: login, email: `${login}@oauth.test`, email_verified: true, name: `OAuth ${login}` });
const json = (res, status, body) => res.writeHead(status, { 'content-type': 'application/json' }).end(JSON.stringify(body));
const refuse = (res, why) => {
  console.error(`refused: ${why}`);
  json(res, 400, { error: 'invalid_request', error_description: why });
};
const read = async (req) => {
  const chunks = [];
  for await (const chunk of req) chunks.push(chunk);
  return new URLSearchParams(Buffer.concat(chunks).toString());
};

/** What is wrong with an authorization request; null when nothing is. */
const problem = (q) => {
  if (q.get('client_id') !== client.id) return 'unknown client';
  if (!redirectUris.has(q.get('redirect_uri'))) return `redirect URI not registered: ${q.get('redirect_uri')}`;
  if (q.get('response_type') !== 'code') return 'response_type';
  if (!(q.get('scope') ?? '').split(' ').includes('openid')) return 'scope';
  if (!q.get('state')) return 'no state';
  if (q.get('code_challenge_method') !== 'S256') return 'code_challenge_method';
  if (!/^[A-Za-z0-9_-]{43}$/.test(q.get('code_challenge') ?? '')) return 'code_challenge';
  return null;
};

const server = createServer(async (req, res) => {
  const url = new URL(req.url, issuer);
  const route = `${req.method} ${url.pathname}`;
  switch (route) {
    case 'GET /.well-known/openid-configuration':
      return json(res, 200, {
        issuer,
        authorization_endpoint: `${issuer}/authorize`,
        token_endpoint: `${issuer}/token`,
        userinfo_endpoint: `${issuer}/userinfo`,
        jwks_uri: `${issuer}/jwks`,
        response_types_supported: ['code'],
        subject_types_supported: ['public'],
        id_token_signing_alg_values_supported: ['RS256'],
        token_endpoint_auth_methods_supported: ['client_secret_post', 'client_secret_basic'],
        code_challenge_methods_supported: ['S256'],
        scopes_supported: ['openid', 'email', 'profile'],
      });
    case 'GET /jwks':
      return json(res, 200, { keys: [{ ...publicKey.export({ format: 'jwk' }), kid, alg: 'RS256', use: 'sig' }] });
    case 'GET /authorize': {
      const why = problem(url.searchParams);
      if (why) return refuse(res, why);
      const button = (decision, label) =>
        `<form method="post" action="/decide${html(url.search)}"><input type="hidden" name="decision" value="${decision}">` +
        `<button style="font-size:2em;margin:1em">${label}</button></form>`;
      res.writeHead(200, { 'content-type': 'text/html' });
      return res.end(`<title>Test IdP</title><h1>Test IdP</h1>${button('allow', 'Allow oliver')}${button('deny', 'Deny')}`);
    }
    case 'POST /decide': {
      const q = url.searchParams;
      const why = problem(q);
      if (why) return refuse(res, why);
      const params = new URLSearchParams({ state: q.get('state'), iss: issuer });
      if ((await read(req)).get('decision') === 'allow') {
        const code = randomUUID();
        codes.set(code, {
          login: 'oliver',
          redirectUri: q.get('redirect_uri'),
          challenge: q.get('code_challenge'),
          nonce: q.get('nonce') ?? undefined,
          expires: Date.now() + 60_000,
        });
        params.set('code', code);
      } else {
        params.set('error', 'access_denied');
      }
      return res.writeHead(303, { location: `${registered(q.get('redirect_uri'))}?${params}` }).end();
    }
    case 'POST /token': {
      const body = await read(req);
      const basic = /^Basic (.+)$/.exec(req.headers.authorization ?? '');
      const [id, secret] = basic
        ? Buffer.from(basic[1], 'base64').toString().split(':').map(decodeURIComponent)
        : [body.get('client_id'), body.get('client_secret')];
      if (id !== client.id || secret !== client.secret) return json(res, 401, { error: 'invalid_client' });
      const grant = codes.get(body.get('code'));
      codes.delete(body.get('code'));
      const challenge = createHash('sha256').update(body.get('code_verifier') ?? '').digest('base64url');
      if (!grant || grant.expires < Date.now()) return json(res, 400, { error: 'invalid_grant', error_description: 'code' });
      if (grant.redirectUri !== body.get('redirect_uri')) return json(res, 400, { error: 'invalid_grant', error_description: 'redirect_uri' });
      if (grant.challenge !== challenge) return json(res, 400, { error: 'invalid_grant', error_description: 'PKCE' });
      const now = Math.floor(Date.now() / 1000);
      const token = randomUUID();
      tokens.set(token, grant.login);
      return json(res, 200, {
        access_token: token,
        token_type: 'Bearer',
        expires_in: 60,
        id_token: sign({ iss: issuer, aud: client.id, iat: now, exp: now + 60, nonce: grant.nonce, ...profile(grant.login) }),
      });
    }
    case 'GET /userinfo': {
      const login = tokens.get((req.headers.authorization ?? '').replace(/^Bearer /, ''));
      return login ? json(res, 200, profile(login)) : json(res, 401, { error: 'invalid_token' });
    }
    default:
      return json(res, 404, {});
  }
});
server.listen(Number(process.env.PORT), () => console.log(`${issuer}/.well-known/openid-configuration`));
