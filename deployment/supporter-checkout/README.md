# Gallery supporter checkout

The small stateless service behind "Give" in Gallery's supporter page
(`specs/2026-12-21-supporter-program-design.md`). It starts a Stripe Checkout payment for a "Gallery supporter
pass", checks the payment on the way back, signs a supporter key and sends the person back to their Gallery. It
stores nothing: Stripe holds every payment, and a key is fully determined by its payment, so it can always be made
again.

No dependencies at run time (Stripe is called over its web API). Node 22.18 or newer runs the TypeScript directly.

## Routes

| Route | What it does |
|---|---|
| `POST /checkout` | Form post from Gallery (`amount` €3–1,000, `design`, `flower`, `returnUrl`). Creates the Checkout Session and answers 303 to Stripe. |
| `GET /done` | Stripe's success URL. Checks the signed `state` and that the session is paid, shows the key with a Copy button and forwards to `<Gallery>/supporter#key=…`. Unpaid: "still being confirmed". |
| `GET`/`POST /recover` | Code from the receipt + email paid with → the same key again. |
| `GET /admin/key?code=…` | Header `X-Admin-Secret: <ADMIN_SECRET>` → the key as text, for support. |

## One-time setup (owner)

1. **Signing key.** Run `npm run make-signing-key`. Keep the printed `SIGNING_KEY` secret (password manager, host
   secret store; never in git). Put the printed public key into `SUPPORTER_PUBLIC_KEYS` as id `1` in
   `server/src/gallery/utils/supporter-key.ts`, and ship that Gallery release before switching the programme on.
2. **Stripe** (account of Open Noodle UG):
   - Turn on PayPal under Payment methods and connect the PayPal business account.
   - Settings → Emails: turn on **successful payment receipts**. The receipt shows the payment description,
     which carries the recovery code.
   - Business details shown on receipts: the UG's name and address. Public business info / receipt footer:
     "Gemäß § 19 UStG wird keine Umsatzsteuer berechnet."
   - Leave Stripe Tax and Adaptive Pricing off.
   - Check that the Search API works for the account (Dashboard → Developers → try
     `metadata['recoveryCode']:'X'` on payment intents). Search results can lag about a minute.
3. **Secrets** for the host: `STRIPE_SECRET_KEY`, `SIGNING_KEY`, `SIGNING_KEY_ID=1`, `STATE_SECRET` (random, 32+
   characters), `ADMIN_SECRET` (random, 32+ characters), `PUBLIC_URL=https://supporter.opennoodle.de`.
   With any of them missing or too short, or `SIGNING_KEY_ID` outside 1–254, every route answers 500 and logs why,
   so no payer is given a key that no Gallery accepts.

## Deploy

- Fetch-style hosts (Cloudflare Workers, Deno Deploy, Bun): `npm install && npm run bundle`, deploy
  `dist/worker.js`, set the secrets above as environment variables.
- Node: `npm start` (listens on `PORT`, default 8787) behind HTTPS. Behind a reverse proxy, set `TRUST_PROXY=true`
  so visitors are told apart by `X-Forwarded-For`, not all counted as the proxy.
- Rate limit: each visitor gets 10 `/recover` lookups and 20 new checkouts per 10 minutes (`src/rate-limit.ts`), so no
  one can use up the Stripe account's API quota that real payers share. It is kept in memory (per process, or per
  isolate on Workers), so also set a limit at the host (Cloudflare rate-limiting rule or the proxy) on those two
  paths. On a host that gives no client address, only the host's limit applies.

## Support: "I paid but it didn't work"

1. Ask in a DM for the code on their receipt (or the date, amount and email).
2. Stripe Dashboard → Payments: search the email or the code. It must say Succeeded; otherwise it is pending or
   failed (wait, or refund).
3. Send them to `/recover`. If that fails:
   `curl -H "X-Admin-Secret: $ADMIN_SECRET" "https://supporter.opennoodle.de/admin/key?code=<CODE>"` and send the key
   in the DM.
4. They paste it on their Gallery's supporter page.

Overview of who gave: Stripe Dashboard → Payments, filtered by metadata (`design`, `months`, `recoveryCode`), or the
monthly CSV export. The supporter time ends on the payment date + `months`.

## Stripe API version

`src/stripe.ts` pins `Stripe-Version` (`STRIPE_VERSION`). To move it: change the constant, run one test payment in
test mode (`npm run start:local`), then deploy.

## Tests

`npm install && npm test` (Node's built-in runner; Stripe is faked).
