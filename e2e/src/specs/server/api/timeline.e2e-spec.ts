import { AssetVisibility, type LoginResponseDto } from '@immich/sdk';
import { type Actor, type SpaceContext, authHeaders, buildSpaceContext, forEachActor } from 'src/actors.js';
import { createUserDto } from 'src/fixtures.js';
import { errorDto } from 'src/responses.js';
import { app, asBearerAuth, utils } from 'src/utils.js';
import request from 'supertest';
import { beforeAll, describe, expect, it } from 'vitest';

// Coverage for the timeline endpoints. T03 covers the access matrix (auth + spaceId
// scoping); follow-up tasks T04 (withSharedSpaces), T05 (visibility filters),
// T06 (filter passthrough with spaceId) extend this file.
//
// Important behavioural fact this file pins: timeline-family endpoints route
// through `requireAccess` (src/utils/access.ts:37-42) which throws BadRequestException,
// so non-members get 400 (not 403). Shared-space-family endpoints use
// `requireMembership` which returns 403. See the backlog "Observed invariants" section.

// Helper for summing bucket counts. Pure, hoisted to file scope so all
// describe blocks below can reference it (was duplicated 3× before).
const total = (body: unknown) => (body as Array<{ count: number }>).reduce((acc, b) => acc + b.count, 0);
type BucketSize = 'year' | 'month' | 'day';

describe('/timeline', () => {
  let ctx: SpaceContext;
  let fixtureBuckets: Record<BucketSize, string>;
  const anonActor: Actor = { id: 'anon' };

  beforeAll(async () => {
    await utils.resetDatabase();
    ctx = await buildSpaceContext({ withPartner: true });
    // Drain metadata extraction before inner describes mutate tags/ratings on
    // ctx assets. Late metadata extraction calls applyTagList → replaceAssetTags
    // which DELETEs all tag_asset rows and re-inserts from EXIF (empty for test
    // PNGs), wiping any tags a nested beforeAll applied. Same root cause as the
    // filter-suggestions and tag-suggestions ARM flakes.
    await utils.waitForQueueFinish(ctx.admin.token!, 'metadataExtraction');

    fixtureBuckets = {} as Record<BucketSize, string>;
    for (const bucketSize of ['year', 'month', 'day'] as const) {
      const { body } = await request(app)
        .get(`/timeline/buckets?bucketSize=${bucketSize}`)
        .set(asBearerAuth(ctx.spaceOwner.token!));
      fixtureBuckets[bucketSize] = (body as Array<{ timeBucket: string }>)[0].timeBucket;
    }
  });

  describe('GET /timeline/buckets', () => {
    it('requires authentication', async () => {
      await forEachActor(
        [anonActor, ctx.spaceOwner],
        (actor) => request(app).get('/timeline/buckets').set(authHeaders(actor)),
        { anon: 401, spaceOwner: 200 },
      );
    });

    it('owner sees their own assets when no filter is applied', async () => {
      const { status, body } = await request(app).get('/timeline/buckets').set(asBearerAuth(ctx.spaceOwner.token!));

      expect(status).toBe(200);
      // spaceOwner has 2 assets total: ownerAssetId (not in space) + spaceAssetId (in space).
      // Both are owned by spaceOwner, so the unfiltered timeline should sum to 2.
      const total = (body as Array<{ count: number }>).reduce((acc, b) => acc + b.count, 0);
      expect(total).toBe(2);
    });

    it('accepts year, month, and day bucket sizes and returns counts-only (no representative fields)', async () => {
      for (const bucketSize of ['year', 'month', 'day']) {
        const { status, body } = await request(app)
          .get(`/timeline/buckets?bucketSize=${bucketSize}`)
          .set(asBearerAuth(ctx.spaceOwner.token!));

        expect(status, `bucketSize=${bucketSize}`).toBe(200);
        expect(total(body)).toBe(2);
        expect((body as unknown[]).length).toBeGreaterThan(0);
        expect(body[0]).toEqual(
          expect.objectContaining({
            timeBucket: expect.any(String),
            count: expect.any(Number),
          }),
        );
        // representative fields have moved to GET /timeline/bucket-covers
        expect(body[0]).not.toHaveProperty('representativeAssetId');
        expect(body[0]).not.toHaveProperty('representativeThumbhash');
        expect(body[0]).not.toHaveProperty('representativeRatio');
      }
    });

    it('GET /timeline/bucket-covers returns representative metadata for requested buckets', async () => {
      // Smoke-test: spaceOwner requests covers for the month bucket they own.
      // The endpoint should return representativeAssetId (and optionally thumbhash/ratio).
      const bucketsRes = await request(app)
        .get('/timeline/buckets?bucketSize=month')
        .set(asBearerAuth(ctx.spaceOwner.token!));
      expect(bucketsRes.status).toBe(200);
      const buckets = bucketsRes.body as Array<{ timeBucket: string }>;
      expect(buckets.length).toBeGreaterThan(0);

      const timeBuckets = buckets.map((b) => b.timeBucket).join('&timeBuckets=');
      const { status, body } = await request(app)
        .get(`/timeline/bucket-covers?bucketSize=month&timeBuckets=${timeBuckets}`)
        .set(asBearerAuth(ctx.spaceOwner.token!));

      expect(status).toBe(200);
      expect(Array.isArray(body)).toBe(true);
      expect((body as unknown[]).length).toBeGreaterThan(0);
      expect(body[0]).toHaveProperty('timeBucket');
      expect(body[0]).toHaveProperty('representativeAssetId');
      expect(body[0]).toHaveProperty('representativeThumbhash');
      expect(body[0]).toHaveProperty('representativeRatio');
    });

    it('GET /timeline/bucket-covers scoped to another userId returns no covers', async () => {
      // Access-control: requesting covers with someone else's userId should return
      // no covers (the timeline access check gates it to the requesting user's own assets
      // or assets they have access to). spaceEditor has no assets under spaceOwner's userId.
      const bucketsRes = await request(app)
        .get('/timeline/buckets?bucketSize=month')
        .set(asBearerAuth(ctx.spaceOwner.token!));
      const buckets = bucketsRes.body as Array<{ timeBucket: string }>;
      const timeBuckets = buckets.map((b) => b.timeBucket).join('&timeBuckets=');

      const { status } = await request(app)
        .get(`/timeline/bucket-covers?bucketSize=month&userId=${ctx.spaceOwner.userId}&timeBuckets=${timeBuckets}`)
        .set(asBearerAuth(ctx.spaceEditor.token!));

      // Non-member querying another user's userId via timeline endpoint gets 400
      // (timeline uses requireAccess → BadRequestException, same invariant as
      // spaceId access-matrix tests above).
      expect(status).toBe(400);
    });

    it('rejects an invalid bucket size', async () => {
      const { status, body } = await request(app)
        .get('/timeline/buckets?bucketSize=week')
        .set(asBearerAuth(ctx.spaceOwner.token!));

      expect(status).toBe(400);
      expect(body).toEqual(
        errorDto.validationError([
          { path: ['bucketSize'], message: 'Invalid option: expected one of "year"|"month"|"day"' },
        ]),
      );
    });

    it('spaceId access matrix returns the right status per actor', async () => {
      // The core of this PR: owner/editor/viewer get 200, non-member gets 400 (timeline
      // uses requireAccess → BadRequestException, NOT requireMembership → 403).
      await forEachActor(
        [ctx.spaceOwner, ctx.spaceEditor, ctx.spaceViewer, ctx.spaceNonMember, anonActor],
        (actor) => request(app).get(`/timeline/buckets?spaceId=${ctx.spaceId}`).set(authHeaders(actor)),
        { spaceOwner: 200, spaceEditor: 200, spaceViewer: 200, spaceNonMember: 400, anon: 401 },
      );
    });

    it('spaceId scopes assets to the space, not to the requesting user', async () => {
      // spaceOwner with spaceId should see only spaceAssetId (1 asset), NOT ownerAssetId.
      // If the implementation accidentally `WHERE asset.ownerId = auth.user.id` instead of
      // joining through shared_space_asset, the count would be 2 here.
      const { status, body } = await request(app)
        .get(`/timeline/buckets?spaceId=${ctx.spaceId}`)
        .set(asBearerAuth(ctx.spaceOwner.token!));

      expect(status).toBe(200);
      const total = (body as Array<{ count: number }>).reduce((acc, b) => acc + b.count, 0);
      expect(total).toBe(1);
    });

    it('non-owner space members actually see the space content via spaceId', async () => {
      // The PR #163 / #202 bug shape. spaceEditor and spaceViewer own no assets in this
      // space themselves, but as members they should see spaceAssetId via the join.
      // Pure status-code testing (test 3) is not enough — that bug class returned 200
      // with an empty body.
      for (const actor of [ctx.spaceEditor, ctx.spaceViewer]) {
        const { status, body } = await request(app)
          .get(`/timeline/buckets?spaceId=${ctx.spaceId}`)
          .set(asBearerAuth(actor.token!));

        expect(status, `actor=${actor.id}`).toBe(200);
        const total = (body as Array<{ count: number }>).reduce((acc, b) => acc + b.count, 0);
        expect(total, `actor=${actor.id} should see the 1 space asset`).toBe(1);
      }
    });
  });

  describe('GET /timeline/bucket', () => {
    // The bucket query needs a YYYY-MM-DD identifier corresponding to the start of the
    // selected period. Derive it from /timeline/buckets so rollover timing cannot make
    // this file ask for a period different from the actual fixture assets.
    it('requires authentication', async () => {
      await forEachActor(
        [anonActor, ctx.spaceOwner],
        (actor) => request(app).get(`/timeline/bucket?timeBucket=${fixtureBuckets.month}`).set(authHeaders(actor)),
        { anon: 401, spaceOwner: 200 },
      );
    });

    it('spaceId access matrix returns the right status per actor', async () => {
      // Mirror of /buckets test 3 — the risk being probed is that someone forgets to
      // apply the same scoping check on the singular endpoint. PR #260 is in this family.
      await forEachActor(
        [ctx.spaceOwner, ctx.spaceEditor, ctx.spaceViewer, ctx.spaceNonMember, anonActor],
        (actor) =>
          request(app)
            .get(`/timeline/bucket?timeBucket=${fixtureBuckets.month}&spaceId=${ctx.spaceId}`)
            .set(authHeaders(actor)),
        { spaceOwner: 200, spaceEditor: 200, spaceViewer: 200, spaceNonMember: 400, anon: 401 },
      );
    });

    it('non-owner space members see the space asset via the singular endpoint', async () => {
      // Pairs with /buckets test 5 — same bug class, different endpoint. Probes that
      // /bucket also joins through shared_space_asset and doesn't fall back to
      // `WHERE asset.ownerId = auth.user.id`.
      for (const actor of [ctx.spaceEditor, ctx.spaceViewer]) {
        const { status, body } = await request(app)
          .get(`/timeline/bucket?timeBucket=${fixtureBuckets.month}&spaceId=${ctx.spaceId}`)
          .set(asBearerAuth(actor.token!));

        expect(status, `actor=${actor.id}`).toBe(200);
        // Response is TimeBucketAssetResponseDto — parallel arrays with `id[]` at the top.
        const ids = (body as { id: string[] }).id;
        expect(ids, `actor=${actor.id}`).toContain(ctx.spaceAssetId);
      }
    });

    it('returns the asset arrays, not bucket counts', async () => {
      // Sanity check that /bucket and /buckets return distinct shapes — /buckets returns
      // [{timeBucket, count}], /bucket returns the parallel-array TimeBucketAssetResponseDto.
      const { status, body } = await request(app)
        .get(`/timeline/bucket?timeBucket=${fixtureBuckets.month}`)
        .set(asBearerAuth(ctx.spaceOwner.token!));

      expect(status).toBe(200);
      expect(body).toHaveProperty('id');
      expect(body).toHaveProperty('ownerId');
      expect(body).not.toHaveProperty('count');
      expect(Array.isArray((body as { id: string[] }).id)).toBe(true);
    });

    it('accepts year and day bucket sizes', async () => {
      for (const [bucketSize, timeBucket] of [
        ['year', fixtureBuckets.year],
        ['day', fixtureBuckets.day],
      ]) {
        const { status, body } = await request(app)
          .get(`/timeline/bucket?bucketSize=${bucketSize}&timeBucket=${timeBucket}`)
          .set(asBearerAuth(ctx.spaceOwner.token!));

        expect(status, `bucketSize=${bucketSize}`).toBe(200);
        expect(body).toHaveProperty('id');
        expect(Array.isArray((body as { id: string[] }).id)).toBe(true);
      }
    });

    it('rejects mismatched and invalid timeBucket values deterministically', async () => {
      const mismatched = await request(app)
        .get('/timeline/bucket?bucketSize=year&timeBucket=2000-02-01')
        .set(asBearerAuth(ctx.spaceOwner.token!));
      expect(mismatched.status).toBe(400);

      const invalid = await request(app)
        .get('/timeline/bucket?bucketSize=day&timeBucket=not-a-date')
        .set(asBearerAuth(ctx.spaceOwner.token!));
      expect(invalid.status).toBe(400);
    });
  });

  describe('GET /timeline/buckets — withSharedSpaces and withPartners', () => {
    // These flags are gated server-side: an explicit visibility=archive is a 400 with either flag. An unset
    // visibility means the timeline with withPartners (upstream), and with withSharedSpaces your own timeline +
    // archive and the spaces as the timeline shows them (#1530). Calls here pass `visibility=timeline` to keep
    // the counts to timeline assets.

    it('withSharedSpaces=true makes a non-owner member see space content via their own timeline', async () => {
      // spaceEditor owns 1 asset (editorAssetId, NOT in the space). Without withSharedSpaces,
      // their timeline shows just that one. With withSharedSpaces=true, the union picks up
      // spaceAssetId via the membership (which has showInTimeline=true by default).
      const { status: defaultStatus, body: defaultBody } = await request(app)
        .get('/timeline/buckets?visibility=timeline')
        .set(asBearerAuth(ctx.spaceEditor.token!));
      expect(defaultStatus).toBe(200);
      expect(total(defaultBody)).toBe(1);

      const { status, body } = await request(app)
        .get('/timeline/buckets?visibility=timeline&withSharedSpaces=true')
        .set(asBearerAuth(ctx.spaceEditor.token!));
      expect(status).toBe(200);
      expect(total(body)).toBe(2);
    });

    it('toggling showInTimeline=false hides space content from withSharedSpaces=true', async () => {
      // PATCH /shared-spaces/:id/members/me/timeline persists per-user. Snapshot + restore
      // in try/finally per the fixture lifetime contract, so this test doesn't pollute
      // sibling tests in the file.
      try {
        const disable = await request(app)
          .patch(`/shared-spaces/${ctx.spaceId}/members/me/timeline`)
          .set(asBearerAuth(ctx.spaceEditor.token!))
          .send({ showInTimeline: false });
        expect(disable.status).toBe(200);

        const { status, body } = await request(app)
          .get('/timeline/buckets?visibility=timeline&withSharedSpaces=true')
          .set(asBearerAuth(ctx.spaceEditor.token!));
        expect(status).toBe(200);
        // With showInTimeline=false, the space drops out of getSpaceIdsForTimeline,
        // so spaceEditor sees only their own 1 asset.
        expect(total(body)).toBe(1);
      } finally {
        await request(app)
          .patch(`/shared-spaces/${ctx.spaceId}/members/me/timeline`)
          .set(asBearerAuth(ctx.spaceEditor.token!))
          .send({ showInTimeline: true });
      }
    });

    it('withPartners=true makes spaceOwner see partner-shared assets', async () => {
      // partner has shared their library with spaceOwner via createPartner. spaceOwner
      // owns 2 assets (ownerAssetId + spaceAssetId); the partner has 1 (partnerAssetId).
      // With withPartners=true, total = 3.
      const { status, body } = await request(app)
        .get('/timeline/buckets?visibility=timeline&withPartners=true')
        .set(asBearerAuth(ctx.spaceOwner.token!));
      expect(status).toBe(200);
      expect(total(body)).toBe(3);
    });

    it('default (no withPartners) excludes partner-shared assets', async () => {
      const { status, body } = await request(app)
        .get('/timeline/buckets?visibility=timeline')
        .set(asBearerAuth(ctx.spaceOwner.token!));
      expect(status).toBe(200);
      expect(total(body)).toBe(2);
    });

    it('withSharedSpaces and withPartners can be combined', async () => {
      // spaceOwner owns 2; partner has 1; the space contributes 0 NEW assets to spaceOwner
      // (they already own spaceAssetId directly). Total still 3 — verifies the two flags
      // don't double-count assets that satisfy both branches.
      const { status, body } = await request(app)
        .get('/timeline/buckets?visibility=timeline&withPartners=true&withSharedSpaces=true')
        .set(asBearerAuth(ctx.spaceOwner.token!));
      expect(status).toBe(200);
      expect(total(body)).toBe(3);
    });

    it('withSharedSpaces=true with visibility=archive throws 400 with the right message', async () => {
      // An explicit archive would be every member's archive, so it stays refused; an unset visibility is accepted
      // since #1530 (see the visibility filters block). We check the error message specifically so a future
      // unrelated 400 (e.g. a DTO validation change) doesn't silently still satisfy the test.
      const { status, body } = await request(app)
        .get('/timeline/buckets?visibility=archive&withSharedSpaces=true')
        .set(asBearerAuth(ctx.spaceOwner.token!));
      expect(status).toBe(400);
      expect((body as { message?: string }).message).toMatch(/withSharedSpaces/);
    });

    it('withSharedSpaces=true without explicit visibility is accepted, as the Tags page sends it (#1530)', async () => {
      // spaceOwner owns 2 timeline assets, none archived; the space adds nothing new to them. Same total as the
      // explicit visibility=timeline case.
      const { status, body } = await request(app)
        .get('/timeline/buckets?withSharedSpaces=true')
        .set(asBearerAuth(ctx.spaceOwner.token!));
      expect(status).toBe(200);
      expect(total(body)).toBe(2);
    });

    it('withPartners=true without explicit visibility defaults to the timeline', async () => {
      // Upstream (immich-32565) now defaults the visibility to timeline for a timeline that includes other
      // users, instead of rejecting it; withSharedSpaces alone keeps your own archive (#1530). Same total as the explicit
      // visibility=timeline case.
      const { status, body } = await request(app)
        .get('/timeline/buckets?withPartners=true')
        .set(asBearerAuth(ctx.spaceOwner.token!));
      expect(status).toBe(200);
      expect(total(body)).toBe(3);
    });
  });

  describe('GET /timeline — cross-scope favorites (#763 slice 4)', () => {
    beforeAll(async () => {
      // spaceViewer favorites the space asset they can only READ (owned by spaceOwner);
      // spaceOwner favorites the partner's asset AND their own in-space asset.
      await request(app)
        .put('/assets/favorites')
        .set(asBearerAuth(ctx.spaceViewer.token!))
        .send({ ids: [ctx.spaceAssetId], isFavorite: true });
      await request(app)
        .put('/assets/favorites')
        .set(asBearerAuth(ctx.spaceOwner.token!))
        .send({ ids: [ctx.partnerAssetId!, ctx.spaceAssetId], isFavorite: true });
    });

    it('isFavorite=true + withSharedSpaces returns the NON-OWNED space favorite in the payload (E15)', async () => {
      const buckets = await request(app)
        .get('/timeline/buckets?visibility=timeline&withSharedSpaces=true&isFavorite=true')
        .set(asBearerAuth(ctx.spaceViewer.token!));
      expect(buckets.status).toBe(200);
      // spaceViewer owns nothing; their only favorite is the space asset → exactly 1.
      expect(total(buckets.body)).toBe(1);

      const timeBucket = (buckets.body as Array<{ timeBucket: string }>)[0].timeBucket;
      const bucket = await request(app)
        .get(
          `/timeline/bucket?visibility=timeline&withSharedSpaces=true&isFavorite=true&timeBucket=${encodeURIComponent(timeBucket)}`,
        )
        .set(asBearerAuth(ctx.spaceViewer.token!));
      expect(bucket.status).toBe(200);
      // §10.9: the non-owned favorite must actually be IN the payload, with the caller's flag.
      expect(bucket.body.id).toContain(ctx.spaceAssetId);
      expect(bucket.body.isFavorite[bucket.body.id.indexOf(ctx.spaceAssetId)]).toBe(true);
    });

    it('isFavorite=true + withPartners returns the partner-owned favorite (E16)', async () => {
      const buckets = await request(app)
        .get('/timeline/buckets?visibility=timeline&withPartners=true&isFavorite=true')
        .set(asBearerAuth(ctx.spaceOwner.token!));
      expect(buckets.status).toBe(200);
      // spaceOwner favorited partnerAssetId + their own spaceAssetId → 2.
      expect(total(buckets.body)).toBe(2);

      const timeBucket = (buckets.body as Array<{ timeBucket: string }>)[0].timeBucket;
      const bucket = await request(app)
        .get(
          `/timeline/bucket?visibility=timeline&withPartners=true&isFavorite=true&timeBucket=${encodeURIComponent(timeBucket)}`,
        )
        .set(asBearerAuth(ctx.spaceOwner.token!));
      expect(bucket.status).toBe(200);
      expect(bucket.body.id).toContain(ctx.partnerAssetId);
    });

    it('isFavorite=FALSE also composes with both scopes — the old guard tripped on false too (E16b)', async () => {
      // spaceViewer: readable timeline = the 1 space asset, which they favorited → not-favorited = 0.
      const spaces = await request(app)
        .get('/timeline/buckets?visibility=timeline&withSharedSpaces=true&isFavorite=false')
        .set(asBearerAuth(ctx.spaceViewer.token!));
      expect(spaces.status).toBe(200);
      expect(total(spaces.body)).toBe(0);

      // spaceOwner: own 2 + partner 1, minus their 2 favorites → 1 (ownerAssetId).
      const partners = await request(app)
        .get('/timeline/buckets?visibility=timeline&withPartners=true&isFavorite=false')
        .set(asBearerAuth(ctx.spaceOwner.token!));
      expect(partners.status).toBe(200);
      expect(total(partners.body)).toBe(1);
    });

    it('favorites + spaces + partners simultaneously, and an own-and-in-space favorite appears ONCE', async () => {
      const buckets = await request(app)
        .get('/timeline/buckets?visibility=timeline&withPartners=true&withSharedSpaces=true&isFavorite=true')
        .set(asBearerAuth(ctx.spaceOwner.token!));
      expect(buckets.status).toBe(200);
      // spaceAssetId is owned by the caller AND in the space (two scope branches) — it must
      // count once. partnerAssetId + spaceAssetId → exactly 2.
      expect(total(buckets.body)).toBe(2);

      const timeBucket = (buckets.body as Array<{ timeBucket: string }>)[0].timeBucket;
      const bucket = await request(app)
        .get(
          `/timeline/bucket?visibility=timeline&withPartners=true&withSharedSpaces=true&isFavorite=true&timeBucket=${encodeURIComponent(timeBucket)}`,
        )
        .set(asBearerAuth(ctx.spaceOwner.token!));
      const ids = bucket.body.id as string[];
      expect(ids.filter((id) => id === ctx.spaceAssetId)).toHaveLength(1);
    });

    // REVERSED 2026-09-06, deliberately. This test previously asserted that showInTimeline=false
    // hides space favorites "like any other space content". A tester hit that on pr-819-rc.2 and
    // reported it as a bug: favoriting inside a hidden space gave "Added to favorites" and the
    // photo never appeared under Favorites, with no way to reach it.
    //
    // Favorites are now EXEMPT from the hide, which is the same carve-out #1041 already makes for
    // Favorites/Archive/Trash: those are curation and recovery surfaces, where subtracting an asset
    // strands it instead of merely decluttering a browse. `showInTimeline` keeps its meaning for
    // every other query — the sibling test at ~:290 still pins that, and so does a unit test on
    // which resolver each browse calls. Favoriting is an explicit, per-asset act; a browse
    // preference should not silently annul it.
    it('showInTimeline=false does NOT hide your own favorites — they stay reachable (#763)', async () => {
      // Mirror the toggle pattern of the existing 'toggling showInTimeline=false' test in this
      // file (~:290) — same endpoint, same restore-afterwards discipline (try/finally).
      try {
        const disable = await request(app)
          .patch(`/shared-spaces/${ctx.spaceId}/members/me/timeline`)
          .set(asBearerAuth(ctx.spaceViewer.token!))
          .send({ showInTimeline: false });
        expect(disable.status).toBe(200);

        const { status, body } = await request(app)
          .get('/timeline/buckets?visibility=timeline&withSharedSpaces=true&isFavorite=true')
          .set(asBearerAuth(ctx.spaceViewer.token!));
        expect(status).toBe(200);
        // Still 1 — the same count the finally block asserts once the space is shown again, which
        // is the point: the toggle no longer changes what the favorites surface returns.
        expect(total(body)).toBe(1);
      } finally {
        const restore = await request(app)
          .patch(`/shared-spaces/${ctx.spaceId}/members/me/timeline`)
          .set(asBearerAuth(ctx.spaceViewer.token!))
          .send({ showInTimeline: true });
        expect(restore.status).toBe(200);

        const { status, body } = await request(app)
          .get('/timeline/buckets?visibility=timeline&withSharedSpaces=true&isFavorite=true')
          .set(asBearerAuth(ctx.spaceViewer.token!));
        expect(status).toBe(200);
        expect(total(body)).toBe(1);
      }
    });

    // Favorites search across spaces (specs/2026-10-23-mobile-search-redesign-design.md): visibility may be unset,
    // and since #1530 also without isFavorite; other owners' archived photos stay out (server/src/gallery/utils/favorites-scope.ts).
    it('withSharedSpaces + isFavorite WITHOUT explicit visibility is accepted', async () => {
      const { status } = await request(app)
        .get('/timeline/buckets?withSharedSpaces=true&isFavorite=true')
        .set(asBearerAuth(ctx.spaceViewer.token!));
      expect(status).toBe(200);
    });

    it('withSharedSpaces WITHOUT explicit visibility and without isFavorite is accepted too (#1530)', async () => {
      // spaceViewer owns nothing; the space shows them its 1 asset, as the timeline does.
      const { status, body } = await request(app)
        .get('/timeline/buckets?withSharedSpaces=true')
        .set(asBearerAuth(ctx.spaceViewer.token!));
      expect(status).toBe(200);
      expect(total(body)).toBe(1);
    });
  });

  describe('GET /timeline — favorited stack children surface standalone (#763 slice 4, E31)', () => {
    let stackUser: { accessToken: string };
    let primaryId: string;
    let childId: string;

    beforeAll(async () => {
      const login = await utils.userSetup(ctx.admin.token!, createUserDto.create('stack-fav'));
      stackUser = login;
      const [a, b] = await Promise.all([utils.createAsset(login.accessToken), utils.createAsset(login.accessToken)]);
      const stack = await utils.createStack(login.accessToken, [a.id, b.id]);
      primaryId = stack.primaryAssetId;
      childId = stack.primaryAssetId === a.id ? b.id : a.id;
      // Favorite ONLY the child.
      await request(app)
        .put('/assets/favorites')
        .set(asBearerAuth(login.accessToken))
        .send({ ids: [childId], isFavorite: true });
    });

    it('unfiltered withStacked timeline still collapses to the primary (regression)', async () => {
      const { body } = await request(app)
        .get('/timeline/buckets?withStacked=true')
        .set(asBearerAuth(stackUser.accessToken));
      expect(total(body)).toBe(1);
    });

    it('isFavorite=true + withStacked returns the favorited CHILD standalone (E31, §5.4)', async () => {
      const buckets = await request(app)
        .get('/timeline/buckets?withStacked=true&isFavorite=true')
        .set(asBearerAuth(stackUser.accessToken));
      expect(buckets.status).toBe(200);
      expect(total(buckets.body)).toBe(1);

      const timeBucket = (buckets.body as Array<{ timeBucket: string }>)[0].timeBucket;
      const bucket = await request(app)
        .get(`/timeline/bucket?withStacked=true&isFavorite=true&timeBucket=${encodeURIComponent(timeBucket)}`)
        .set(asBearerAuth(stackUser.accessToken));
      expect(bucket.body.id).toContain(childId);
      expect(bucket.body.id).not.toContain(primaryId);
    });
  });

  describe('GET /timeline/buckets — visibility filters', () => {
    // Dedicated user with 4 assets in different visibility states. Using a fresh user
    // (not spaceOwner) keeps the asset counts deterministic and avoids polluting other
    // describes that already assert specific spaceOwner counts.
    //
    // Tests assert on aggregate counts via `total(body)`, not on individual asset IDs,
    // so the asset references are scoped to beforeAll.
    let visibilityUser: LoginResponseDto;

    beforeAll(async () => {
      visibilityUser = await utils.userSetup(ctx.admin.token!, createUserDto.create('visibility'));
      // Three assets in distinct visibility states; created in parallel because none
      // depend on each other.
      await Promise.all([
        utils.createAsset(visibilityUser.accessToken),
        utils.createAsset(visibilityUser.accessToken, { visibility: AssetVisibility.Archive }),
        utils.createAsset(visibilityUser.accessToken, { visibility: AssetVisibility.Hidden }),
      ]);
      // Fourth asset gets soft-deleted (deletedAt set, asset moved to trash). Pulled out
      // of the Promise.all because we need its id for the deleteAssets call.
      const trashed = await utils.createAsset(visibilityUser.accessToken);
      await utils.deleteAssets(visibilityUser.accessToken, [trashed.id]);
    });

    it('default visibility (no param) returns Timeline AND Archive assets', async () => {
      // Non-obvious server behaviour: `withDefaultVisibility` at server/src/utils/database.ts:79-81
      // is `where('asset.visibility', 'in', [Archive, Timeline])` — NOT just Timeline.
      // The web UI's "main timeline" view must pass `visibility=timeline` explicitly to
      // exclude archived assets. Hidden + Locked are always excluded by the default filter,
      // and trashed assets are excluded via `deletedAt IS NULL`.
      //
      // This test pins the invariant. visibilityUser has 4 assets: timeline + archive +
      // hidden + trashed; default returns 2 (timeline + archive).
      const { status, body } = await request(app)
        .get('/timeline/buckets')
        .set(asBearerAuth(visibilityUser.accessToken));
      expect(status).toBe(200);
      expect(total(body)).toBe(2);
    });

    it('visibility=timeline returns only timeline-visible assets', async () => {
      // The strict view that the web UI's main timeline passes explicitly.
      const { status, body } = await request(app)
        .get('/timeline/buckets?visibility=timeline')
        .set(asBearerAuth(visibilityUser.accessToken));
      expect(status).toBe(200);
      expect(total(body)).toBe(1);
    });

    it('visibility=archive returns only archived assets', async () => {
      const { status, body } = await request(app)
        .get('/timeline/buckets?visibility=archive')
        .set(asBearerAuth(visibilityUser.accessToken));
      expect(status).toBe(200);
      expect(total(body)).toBe(1);
    });

    it('withSharedSpaces=true with no visibility keeps your own archive, like the default (#1530)', async () => {
      // What the Tags page asks for: timeline + archive of your own (hidden and trashed stay out), plus the spaces
      // as the timeline shows them (visibilityUser is in none).
      const { status, body } = await request(app)
        .get('/timeline/buckets?withSharedSpaces=true')
        .set(asBearerAuth(visibilityUser.accessToken));
      expect(status).toBe(200);
      expect(total(body)).toBe(2);
    });

    it('visibility=hidden returns only hidden assets', async () => {
      // Hidden visibility is normally used for the video part of live photos / motion
      // photos (per the AssetVisibility enum docstring at server/src/enum.ts:907-909).
      // Setting it on a regular image works at the schema level and the timeline filter
      // honours it — pin that here so a future refactor doesn't break the live-photo path.
      const { status, body } = await request(app)
        .get('/timeline/buckets?visibility=hidden')
        .set(asBearerAuth(visibilityUser.accessToken));
      expect(status).toBe(200);
      expect(total(body)).toBe(1);
    });

    it('soft-deleted (trashed) assets are excluded regardless of visibility filter', async () => {
      // Trashed assets have `deletedAt` set; the timeline query at asset.repository.ts:942
      // filters with `deletedAt IS NULL`, independent of visibility. Verify the exclusion
      // applies under both the default filter and an explicit visibility filter — a
      // regression in either path would inflate the count by 1.
      //
      // Both soft-delete and force-delete set `deletedAt` (asset.service.ts), so this
      // test characterises the deletedAt-based exclusion, which is what the timeline
      // actually depends on. Force-deleted assets are exercised by the trash spec.
      const defaultResult = await request(app).get('/timeline/buckets').set(asBearerAuth(visibilityUser.accessToken));
      expect(defaultResult.status).toBe(200);
      expect(total(defaultResult.body)).toBe(2); // timeline + archive, NOT trashed

      const timelineResult = await request(app)
        .get('/timeline/buckets?visibility=timeline')
        .set(asBearerAuth(visibilityUser.accessToken));
      expect(timelineResult.status).toBe(200);
      expect(total(timelineResult.body)).toBe(1); // only the live timeline asset
    });
  });

  describe('GET /timeline/buckets — filter passthrough with spaceId', () => {
    // T06 probes the PR #260 bug class: timeline.dto.ts has a *dedicated* `spacePersonId`
    // field separate from `personId`. The bug shape was matching a global `personId`
    // against a `shared_space_person.id`. The fork's fix introduced spacePersonId; tests
    // here pin that the two filters route to different code paths.
    //
    // We share the outer ctx (built once per file) but create our own person/tag
    // fixtures in beforeAll. The fixture lifetime contract is preserved because we don't
    // mutate ctx — we only add new rows attached to ctx.spaceId / ctx.spaceAssetId.
    let spacePerson: { globalPersonId: string; spacePersonId: string; faceId: string };
    let decoyGlobalPersonId: string;
    let spaceTagId: string;

    beforeAll(async () => {
      // 1. Add a named space person to the space asset via the T02 helper (inserts the
      // shared_space_person_face junction row that the timeline filter joins through).
      spacePerson = await utils.createSpacePerson(ctx.spaceId, 'Alice', ctx.spaceOwner.userId!, ctx.spaceAssetId);

      // 2. Decoy: a bare global person attached only to ownerAssetId (which is NOT in
      // the space). No shared_space_person row, no junction row. This is the asset that
      // the PR #260 boundary test in test 6 tries to reach by passing the global personId
      // alongside spaceId — it should NOT come back, because the spaceId scoping should
      // restrict the result set to assets in the space.
      const decoy = await utils.createPerson(ctx.spaceOwner.token!, { name: 'Decoy Bob' });
      decoyGlobalPersonId = decoy.id;
      await utils.createFace({ assetId: ctx.ownerAssetId, personGroupId: decoyGlobalPersonId });

      // 3. Create a tag owned by spaceOwner and apply it to spaceAssetId only. The tag is
      // owned globally — there's no "space tag" concept — so the timeline join goes
      // through tag_asset.
      const [tag] = await utils.upsertTags(ctx.spaceOwner.token!, ['T06SpaceTag']);
      spaceTagId = tag.id;
      await utils.tagAssets(ctx.spaceOwner.token!, spaceTagId, [ctx.spaceAssetId]);
    });

    it('spacePersonId filter restricts a space query to assets containing that person', async () => {
      // spaceOwner queries the space and filters by the space-person we just attached.
      // Only spaceAssetId has the face, so result = 1. The filter goes through
      // shared_space_person_face → asset_face → asset.
      const { status, body } = await request(app)
        .get(`/timeline/buckets?spaceId=${ctx.spaceId}&spacePersonId=${spacePerson.spacePersonId}`)
        .set(asBearerAuth(ctx.spaceOwner.token!));
      expect(status).toBe(200);
      expect(total(body)).toBe(1);
    });

    it('passing the GLOBAL personId on a space query stays scoped to space assets', async () => {
      // PR #260 boundary test, part 1. The decoy global person (Bob) is attached only
      // to ownerAssetId, which is NOT in the space. Querying with the decoy's GLOBAL
      // personId alongside spaceId should NOT return ownerAssetId, because the spaceId
      // restriction should fence the result set off to space-scoped assets.
      //
      // If a future regression breaks the spaceId scoping in the timeline query (the
      // PR #260 bug shape), this test would return 1 instead of 0 — the decoy's asset
      // would leak through. The other direction (test 1 returns 1) is also necessary
      // but not sufficient on its own; this test is the actual boundary pin.
      const { status, body } = await request(app)
        .get(`/timeline/buckets?spaceId=${ctx.spaceId}&personId=${decoyGlobalPersonId}`)
        .set(asBearerAuth(ctx.spaceOwner.token!));
      expect(status).toBe(200);
      expect(total(body)).toBe(0);
    });

    it('passing a global personId attached to a space asset still works via the asset_face join', async () => {
      // PR #260 boundary test, part 2. spacePerson.globalPersonId IS attached to
      // spaceAssetId (createSpacePerson inserts the asset_face row), so this query is
      // legitimately allowed to find spaceAssetId via asset_face. Result = 1.
      //
      // Together with the decoy test above, the two tests pin both the "in" and "out"
      // sides of the spaceId boundary on the global personId join: a non-space asset's
      // global person stays excluded, a space asset's global person is reachable.
      const { status, body } = await request(app)
        .get(`/timeline/buckets?spaceId=${ctx.spaceId}&personId=${spacePerson.globalPersonId}`)
        .set(asBearerAuth(ctx.spaceOwner.token!));
      expect(status).toBe(200);
      expect(total(body)).toBe(1);
    });

    it('spacePersonId without spaceId is allowed and matches via the junction join', async () => {
      // Without spaceId, timeBucketChecks defaults dto.userId to auth.user.id (spaceOwner).
      // The spacePersonId join then goes through shared_space_person_face → asset_face,
      // and matches every space-asset that has the spacePersonId on it — *not* restricted
      // to any single space, because the join itself doesn't carry a spaceId predicate
      // here. spaceOwner owns spaceAssetId, which has the face, so the result is 1.
      //
      // Note: this means a future test that puts the same spacePersonId on a second
      // space's asset would observe a count > 1. The current fixture only has one space.
      const { status, body } = await request(app)
        .get(`/timeline/buckets?spacePersonId=${spacePerson.spacePersonId}`)
        .set(asBearerAuth(ctx.spaceOwner.token!));
      expect(status).toBe(200);
      expect(total(body)).toBe(1);
    });

    it('tagIds with spaceId returns space-scoped assets having that tag', async () => {
      // We tagged only spaceAssetId, so the tag-filtered space query returns 1.
      const { status, body } = await request(app)
        .get(`/timeline/buckets?spaceId=${ctx.spaceId}&tagIds=${spaceTagId}`)
        .set(asBearerAuth(ctx.spaceOwner.token!));
      expect(status).toBe(200);
      expect(total(body)).toBe(1);
    });

    it("non-owner space member can filter space content by another user's tag", async () => {
      // The actual invariant being pinned: the timeline tag filter (`hasTags` at
      // server/src/utils/database.ts:228-241) joins through tag_asset → tag_closure with
      // **no `tag.userId` predicate at all**. Tag IDs are universally addressable on
      // the timeline filter — there's no per-user ownership check. spaceEditor passing
      // spaceOwner's tag ID alongside spaceId returns the tagged space asset.
      //
      // The shared-spaces UX consequence: one member labels a photo, all members can
      // filter by that label. Documented here as the load-bearing invariant — a future
      // refactor that adds an owner check to hasTags would break this UX silently
      // unless this test catches it.
      const { status, body } = await request(app)
        .get(`/timeline/buckets?spaceId=${ctx.spaceId}&tagIds=${spaceTagId}`)
        .set(asBearerAuth(ctx.spaceEditor.token!));
      expect(status).toBe(200);
      expect(total(body)).toBe(1);
    });
  });
});
