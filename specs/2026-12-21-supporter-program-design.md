# Supporter programme

Status: draft for owner approval. Prototype: `specs/mockups/2026-12-21-supporter-prototype.html`.

## Why

Gallery costs about €250 a month to run and has cost the owner almost €3,000 so far. GitHub Sponsors brings in $7 a month. Gallery stays free with every feature for everyone; the programme asks people who enjoy it to give a small amount, and makes giving feel like joining a group of supporters rather than buying something.

Success: enough supporters to cover the running costs (50 people at €5 a month), with very little ongoing work for the owner.

## Goals, non-goals, anti-goals

- Goals: a permanent, friendly ask in the web app's bottom-left corner; any amount from €3; €5 or more buys months of supporter status for the whole Gallery; status survives a database wipe; we learn which of three designs earns most.
- Non-goals: features or perks for supporters; recurring subscriptions; native app screens in v1; a public supporter list, Discord roles or release-note credits in v1.
- Anti-goals: anything that makes Gallery feel paid or locked; nagging people who just gave; storing personal data on our side; running a database or a server that must stay up for Galleries to work.

## The experience (decided)

All of this is built in the prototype; the prototype is the reference for layout and wording.

- **Scope.** Everyone on a Gallery sees the ask. A gift covers the whole Gallery (everyone on that server). Gifts stack.
- **What is per Gallery and what is per person.** Supporter status (active, ended, the quiet period, never the big card again) is worked out from all keys on the server, so when Anna gives, Bob also gets the pill, and later "Past supporter". Per person: the first 14 days, "Not now", the design and flower, the day rotation, the nudge, and the "gave under €5" thank-you (it makes that person's corner behave as after "Not now").
- **Amounts.** €5 = 1 month. Buttons €5 (1 month), €10 (2 months, preselected), €30 (6 months), €50 (1 year), €100 (2 years), Other (from €3; owner's decision 2026-12-22, so fees and chargebacks don't eat tiny gifts). Months = `amount < 5 ? 0 : amount < 50 ? floor(amount / 5) : floor(amount * 12 / 50)`. One-off payments only, all on one full-screen page.
- **Gifts of €3 or €4** get a thank-you ("Your €3 helps build Gallery.") and change nothing else: no badge, no supporter time, and the corner behaves as after "Not now". Before paying: "€3 helps. From €5, you become a supporter."
- **Three designs, all shipped.** A ("Is Gallery worth €5 to you?"), B (the owner's personal note), C ("Gallery needs 50 supporters", with four flower pictures that rotate). Each person starts on a random design; it changes only when the page is opened on a later day than last time. Every payment records the design and, for C, the flower.
- **Corner** (`web/src/lib/gallery/sidebar/SidebarBottomInfo.svelte`):
  - first 14 days after a user's first visit: nothing;
  - never gave: big yellow card; after "Not now", small yellow card for 30 days, then big again;
  - supporter time active: only a coloured flower pill "Supporter" on the Storage card;
  - ended: grey flower "Past supporter" and a plain white thank-you card for a quiet period, then the small yellow card ("Give again?"); never the big card or the nudge again.
  - Quiet period after ending: 30 days, whatever the length of the pass (owner, 2026-12-22; replaces "as long as the supporter time was, at most 60 days").
  - Nudge: a ~3 s wiggle every two weeks, only for people who never gave; respects reduced motion.
- **No off switch.** Admins cannot turn the ask off (owner's decision 2026-12-22); only the deploy flag below hides it.
- **Words.** One term: "supporter" ("Supporter", "Past supporter", "supporter time"); money is "give"/"gift". No "server", "contributor" or "donation" in member-facing text.
- **Names.** If the admin setting `server.publicUsers` lets members see each other: "Anna is a supporter"; otherwise "This Gallery has a supporter". Amounts and who has not given are never shown. A line by the pay button says others can see they gave.

## Tax and money (decided)

- Payments go to **Open Noodle UG**, which pays the server bills, so gifts are set against costs. The UG uses the small-business rule (§ 19 UStG): no VAT is charged.
- What people get is a supporter pass (a badge and status), so for tax it is treated as a small sale, not a donation. Research: FG Düsseldorf 1 K 2812/19 U on streamer "donations"; Stripe distinguishes tips for a service from charitable donations.
- Sales to private buyers elsewhere in the EU count as made in Germany, so the small-business rule covers them, while those EU sales total under €10,000 in both the current and the previous year (the place-of-supply threshold, § 3a Abs. 5 UStG; not a § 19 limit). Above it, VAT is due in the buyer's country (OSS) and § 19 does not help.
- § 19 itself (since 2025): the UG's whole turnover must stay under €25,000 last year and €100,000 this year; crossing €100,000 ends the rule at once.
- Sources: [IHK Lüneburg-Wolfsburg](https://www.ihk.de/ihklw/produkte/beratung-und-service/rechtsthemen/steuerrecht/neue-regelungen-fuer-kleinunternehmer-6498700), [IHK Freiburg](https://www.ihk.de/freiburg/unternehmen-beraten/recht-steuern/steuerrecht/steuern-international/kleinunternehmerregelung-grenzueberschreitend-6799516), [Your Europe](https://europa.eu/youreurope/crossvat_de).
- At Stripe it is always a "supporter pass", never a "donation": Stripe accepts donations only for charitable purposes.
- **Buyers outside the EU, notably the UK (registration from the first sale), are accepted through Stripe too, and issues are dealt with if they arise.** Owner's decision, 2026-12-22.
- To confirm with the UG's Steuerberater (does not block building): VAT on Stripe's own fees (§ 13b reverse charge, or exempt as a payment service under § 4 Nr. 8); whether consumers need an invoice at all or Stripe receipts plus Stripe's reports suffice (Stripe charges per post-payment invoice, which hurts on €3–5 gifts); UK sales. Until answered, the design uses receipts and issues an invoice with the § 19 note on request.

## Approaches considered

1. **Signed supporter key + Stripe Checkout, no database of ours.** Picked. Least to run; Galleries verify keys offline; Stripe is the only record of payments.
2. Same, plus our own database (recovery by email, public list, Discord). Rejected for v1: brings back GDPR and upkeep. Can be added later without changing keys.
3. Merchant of record (Polar, Lemon Squeezy, Paddle). Rejected: higher fees (~5% + €0.50), their donation rules, and the small-business rule already removes most of the VAT work. Polar stays the fallback if non-EU sales become a problem; the key flow works with it unchanged.

Also considered and set aside: paying the owner personally (still taxable income, no gain), a fiscal host such as Open Source Europe (~10% fee, public books), a charitable association (heavy upkeep, software rarely qualifies), GitHub Sponsors and Ko-fi as the first provider (neither can carry "which Gallery" through the payment; possible later with a claim step).

## How it works

### Parts

- **Checkout function** (ours): a small stateless serverless function, hosted at `supporter.opennoodle.de`, alongside the version endpoint. Secrets: the Stripe secret key and the Ed25519 private signing key. Stores nothing.
- **Stripe**: Checkout Sessions with `payment_method_types: [card, paypal]` set explicitly (Apple Pay and Google Pay come with card), so delayed methods such as SEPA or Klarna can never appear through dashboard settings. Stripe Tax off; Adaptive Pricing (local currency) off, so every payment is in EUR. Receipts on, with the UG's details; an invoice with "Gemäß § 19 UStG wird keine Umsatzsteuer berechnet." can be made with `invoice_creation` and `invoice_data.footer` if the Steuerberater says consumers need one.
- **Gallery server**: verifies and stores keys, works out status, serves the corner state.
- **Gallery web**: corner, supporter page, redeem page.

### Payment flow

```
web: user picks €10 on /supporter
  → browser submits a plain HTML form to function /checkout {amount, design, flower, returnUrl}
       (a top-level form post, so Gallery's content security policy and CORS do not apply); 303 to Stripe
  → function creates a Checkout Session: one line "Gallery supporter pass", price_data with that amount,
       payment_intent_data.metadata {design, flower, months, recoveryCode},
       payment_intent_data.description "Gallery supporter pass, 2 months, code <recoveryCode>" (shows on the receipt),
       success_url = function /done?session_id={CHECKOUT_SESSION_ID}&state=<signed state>
  → browser goes to Stripe, user pays
  → Stripe redirects to /done; function retrieves the session, requires payment_status = "paid",
       computes months from the line item's EUR amount, signs a key,
       and shows the thank-you page with the key (Copy button) that forwards to returnUrl#key=<key>
  → web reads the key from the fragment, POSTs it to the Gallery server, shows the thank-you
```

- Amount is chosen in Gallery's own page, so the session uses a fixed `price_data` amount, not Stripe's pay-what-you-want page. The function enforces €3 to €1,000 and computes months itself; Gallery's number is never trusted.
- **No webhook.** Only payment methods that settle immediately are enabled (cards, wallets, PayPal), so the check at `/done` is enough. SEPA and bank transfer would need a webhook and are left out.
- The Gallery server never contacts us or Stripe; the browser carries the key. Galleries without outbound internet work.
- The key goes in the URL fragment so it does not reach server logs on the way back.
- `/done` is idempotent: the key is fully determined by the payment (key id = the random recovery code made at checkout and stored in the PaymentIntent metadata, issued date = session creation day in UTC, months from the EUR amount), and Ed25519 signatures are deterministic, so reloading gives the same key.
- `returnUrl` is not stored in Stripe (it reveals the Gallery's address). It travels in `state`: returnUrl, session-independent nonce and expiry, HMAC-signed by the function, so nobody can edit `/done` to forward a key elsewhere. Only `http`/`https` URLs are accepted.
- The recovery code is the key id (13 characters of base32), derived from a random value the function makes when it creates the session; it is fixed before payment, so it can go on the receipt.
- Metadata goes on the PaymentIntent, not only the session: the dashboard searches payments by PaymentIntent metadata.

### The supporter key

Ed25519-signed, base32 (Crockford) text: 78 bytes, 125 characters, 129 with the `GS1-` prefix.

| Field | Size |
|---|---|
| format version | 1 byte |
| signing key id | 1 byte |
| issued date (days since 2026-01-01) | 2 bytes |
| months (0 for gifts under €5) | 1 byte |
| design (A/B/C) and flower (0 = none, for A and B; 1–4 = flower version in C) | 1 byte |
| key id = recovery code (random, made at checkout) | 8 bytes |
| signature | 64 bytes |

- Gallery ships the public keys, indexed by signing key id, so the private key can be replaced in a later release.
- Not tied to a server: a wiped database gets a new server id, and a gift is not a licence. A key posted online is accepted anywhere; because time counts from the issued date, it expires on its own. No revocation in v1.
- Refunds are rare and the key is not revoked.

### Status

The server sorts keys by issued date and walks them: `end = max(end, issued) + months`. Status: never gave, active (until `end`), ended (with `end`; the quiet period is 30 days). Keys with months = 0 mark "gave under €5" for that user only.

## When something goes wrong

The payment is never lost: Stripe has it, and the key can always be made again from it, because the key is fully determined by the payment (key id, date, months, design) and Ed25519 signatures are deterministic.

| What happened | What the person does |
|---|---|
| Paid, tab closed or network dropped before the thank-you page | `/recover` |
| Thank-you page shown but forwarding to Gallery fails (Gallery behind a VPN or Tailscale, other device, wrong address) | Copy the key from the thank-you page and paste it on Gallery's supporter page |
| Our function down after payment | Later, `/recover` |
| PayPal not settled yet | Thank-you page says "Your payment is still being confirmed. Come back with the code on your receipt"; then `/recover` |
| Paid twice | Both keys count and stack; refund on request |
| Key lost, database wiped | Keys file in the photos folder; else `/recover` |
| Refund or chargeback | Key stays valid (accepted risk) |

- **`/recover`** (function page): asks for the recovery code from the receipt and the email used to pay. The function searches PaymentIntents by `metadata['recoveryCode']` (Stripe Search API), checks the email matches and the payment succeeded, makes the key again and shows it. It never emails the key. Two pieces stop guessing; a stolen key only gives a badge anyway. (Search API availability for this query to be confirmed while building.)
- **Gallery's supporter page** has a "Paste a supporter key" field, for every member.
- The receipt says: "Your code: XXXX. If Gallery doesn't show you as a supporter, open <function>/recover."

## Owner overview and support

- **Overview:** the Stripe dashboard's payments list, searched or filtered by metadata (`recoveryCode`, `design`), and a monthly CSV export with amount, design, flower, months and date; the end date is date + months. No admin page of our own.
- **Showing key ids and keys to the owner is fine:** they hold no personal data and only give a badge.
- **"I paid but it didn't work" on Discord:**
  1. Ask, in a DM, for the recovery code from the receipt (or the date, amount and email).
  2. Find it in Stripe: Payments, search the email or the code. Check it says Succeeded; if not, it is pending or failed: wait, or refund.
  3. Point them to `/recover`. If that fails, open `<function>/admin/key?code=…` (protected by a secret only the owner has), which makes the key, and send it in the DM.
  4. They paste it on Gallery's supporter page.

## Gallery data

Fork tables in `server/src/schema/migrations-gallery/`:

- `supporter_key`: `keyId` (primary key, from the key), `key` (text), `userId` (FK to `user`, set null on delete; register in `gallery-upstream-fks.json`), `redeemedAt`. Redeeming the same key twice is a no-op.
- `supporter_view`: per user `userId` (FK, cascade), `firstSeenAt`, `notNowAt`, `design`, `flower`, `lastOpenedDay`, `lastNudgeAt`, `gaveSmall`.
- The revert guide mentions `.gallery/supporter-keys.txt`, which the SQL script cannot remove.
- Both dropped by `scripts/revert-to-immich.sql`; `down()` drops them (they hold nothing Immich has a column for). Stock Immich ignores them.

**Surviving a database wipe.** On every redeem the server also writes all keys to `<upload location>/.gallery/supporter-keys.txt` (one key per line), and on boot it imports any keys from that file it does not have. People back up their photos folder, so the keys come back with it. With the S3 backend the file goes through `StorageService.backendFor`. Keys imported this way have no member; the corner then says "This Gallery has a supporter" (builder's call, confirmed: no names or emails in the file, so no personal data sits in the photos folder). As a second route, the thank-you page shows the key with "save this", and the receipt email says "lost your key? reply to this email".

## API

Under `src/gallery/` (controller, service, repository, DTOs), all added endpoints:

- `GET /gallery/supporter`: the caller's corner state (status, end date, supporter names allowed by `publicUsers`, design and flower for today, nudge due, card size). The server works out the rotation and dates so clients stay simple.
- `POST /gallery/supporter/keys {key}`: verify and store; returns the new state. Any signed-in user.
- `POST /gallery/supporter/not-now`: records for the caller only.
- `POST /gallery/supporter/opened`: records the page opening for the day-based rotation.

Authorization: every signed-in user may read the state and redeem; `not-now` and `opened` touch only the caller's row. Covered by a medium matrix test per CLAUDE.md rule 7 (each role, admin, every endpoint, `publicUsers` on and off for the names), with the truth table in this doc's appendix (to be written with the plan).

## Versions and clients

- Old web or app against a new server: no corner; nothing breaks.
- New web against an old server: `GET /gallery/supporter` 404s; the corner hides (fails closed).
- Stock Immich apps: unaffected; nothing is added to sync.
- Native apps (iOS, Android): no supporter screens in v1. Apple may reject links to outside payment; the apps can later show a read-only Supporter badge.

## Privacy

- Our side stores nothing. Stripe holds name, email, amount, design, flower, months and the key id; Stripe is the processor for the UG.
- The Gallery stores which member redeemed which key; names are shown only under `publicUsers`.
- Privacy page entry needed on opennoodle.de before launch: what Stripe receives, why, and how long the UG keeps it (German bookkeeping: 10 years for invoices).

## Measuring the designs

Gallery sends nothing home, so we count payments per design only. Because each person starts on a random design and switches by day, every design gets about the same exposure, so payment counts and totals per design (from a Stripe export by metadata) compare fairly. The flower is recorded the same way.

## Rollout (my calls)

- The checkout function's code lives in open-noodle/platform under `apps/supporter-checkout/` (moved there 2026-12-22 with the other deploy-side services), deployed as a bunny.net standalone Edge Script at `supporter.opennoodle.de`, with a script to make a signing key pair; the owner holds the Stripe and signing secrets and deploys it. Its key module is a copy of `server/src/gallery/utils/supporter-key.ts`; a shared test vector in both repos keeps them compatible.
- Server and web ship in one release behind the environment variable `GALLERY_SUPPORTER_ENABLED` (off by default) until the privacy page is live; then it defaults to on. demo.opennoodle.de keeps it off.

## Left to the builder

Function host and language; base32 details; how `returnUrl` reaches `/done`; exact component split under `web/src/lib/gallery/supporter/`; key file format details; translations in the nine overlay locales (`i18n/gallery/`), German first.

## Open


- Steuerberater questions above; Stripe's fee for post-payment invoices.

## Appendix: who can do what

Truth table for `server/test/medium/specs/gallery/supporter-role-matrix.medium.spec.ts`. Actors: admin, member, a member who has never signed in before. Signed-out callers are refused by the auth guard (401, controller spec).

| Switch | Operation | Any signed-in actor |
|---|---|---|
| off | every endpoint | 404, nothing written |
| on | read state | 200; names of givers only when `server.publicUsers` is on |
| on | redeem a valid key | 200, key stored with the caller; covers everyone |
| on | redeem an invalid key | 400, no key row, no key file write |
| on | not now, opened | 204, only the caller's own row changes |
