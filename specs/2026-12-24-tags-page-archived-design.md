# Archived photos under their tags on the Tags page (#1530)

## Problem

Since #651 (the fix for #647: Space members saw no photos under a tag owned by the Space's owner), the web Tags page
asks the timeline for `tagId` + `withSharedSpaces: true` + `visibility: timeline`. The visibility was pinned because
the server refused `withSharedSpaces` with visibility unset: an unset visibility admits archived photos, and archive
is the owner's private state. Pinning it also dropped the caller's **own** archived photos, which stock Immich and
Gallery before #651 show under their tags. A tag whose photos are all archived looked empty.

## Decision

`withSharedSpaces` with visibility unset is accepted on `/timeline/buckets`, `/timeline/bucket`,
`/timeline/bucket-covers` and in `POST /search/options` browse mode. It means: the caller's own photos in timeline +
archive (upstream's default, `withDefaultVisibility`), and the spaces' photos as the timeline shows them.

- **No query change.** The bucket filter already applies `withOwnArchiveOnly`
  (`server/src/gallery/utils/favorites-scope.ts`) on every widened request with visibility unset: an archived photo
  comes in only when the caller owns it. The Favorites screen has relied on it since the mobile search redesign
  (`specs/2026-10-23-mobile-search-redesign-design.md`, "Scope parameters"); only the service checks were limited to
  favourites. Both checks change together (`galleryTimeBucketChecks` in `server/src/gallery/utils/timeline-scope.ts`,
  `checkBrowseRequest` in `server/src/gallery/services/gallery-search.service.ts`), because `/search/options` must
  accept and refuse what `/timeline/buckets` does and count the same photos (the RBAC oracle checks both).
- **Still refused:** `withSharedSpaces` with an explicit `visibility: archive` (that is every member's archive:
  `withOwnArchiveOnly` applies only to an unset visibility) or with `isTrashed`.
- **`withPartners` is unchanged.** Upstream defaults a partner request with visibility unset to the timeline
  (immich-32565); changing that would change what stock clients get. A request with both flags keeps that default.
- **Web:** the Tags page drops `visibility: AssetVisibility.Timeline` and keeps `withSharedSpaces: true`, so #647
  stays fixed.

## Who can see what

Nobody gains access. The caller's own archive is already theirs to read (the Archive page). Another owner's archived
photo never comes in (`withOwnArchiveOnly`), hidden and locked photos stay out (`withDefaultVisibility`), trash stays
refused, and a shared link is refused on this request as before. So the change ships without an opt-in setting.

The RBAC oracle (`server/test/medium/specs/utils/rbac-oracle.medium.spec.ts`) enumerates it for every actor:
`sharedAnyVisibility` returns `shared` (the same request with timeline visibility) plus exactly the caller's own
archived photos (the owner's `ownArchived` and `spaceArchived`; nothing for members, the partner, album guests or the
stranger), and `tagPageSpaceAnyVisibility` returns for every actor what the #651 request `tagPageSpace` returned.
Mutation-checked: with `withOwnArchiveOnly` disabled, the oracle fails on `spaceEditor` receiving the owner's
`spaceArchived`. No existing oracle cell changed; the `/search/options` `shared` cell went from a refusal to counts
equal to the timeline's.

## Version pairings

| Pairing                       | Result                                                                                      |
| ----------------------------- | ------------------------------------------------------------------------------------------- |
| New web, new server           | Tags page shows the caller's archived photos under their tags; members as before (#647).    |
| Older web, new server         | Not a pairing: the web is served by its server. An older web keeps pinning timeline.        |
| Gallery apps, new server      | Unchanged: the apps send timeline visibility on these requests (favourites excepted).       |
| A client on an older server   | `withSharedSpaces` with visibility unset is a 400 there, so a client must not send it yet. |
| Stock Immich clients          | Unchanged: they never send `withSharedSpaces`.                                              |

No `/server/features` flag is added: no client needs to detect it yet (the web ships with its server). An app that
wants to show archived photos in Photos search with shared spaces adds the flag with that change, and keeps sending
timeline visibility to servers that lack it.

## Not changed here

- The apps' search (Photos scope: `SearchScope.sharedTimeline()` on iOS, `SearchScope.Photos` on Android, `PhotosSearchScope`
  in Flutter) still sends timeline visibility, so archived photos stay out of Photos search; this change makes it possible to include them.
- Query mode (`/search/smart`, `/search/options` with a query) keeps upstream's `not-locked` default.
- A Space member cannot open the owner's **parent** tag (`Travel` above `Travel/Brooklyn`): `checkTagAccess` and
  `TagRepository.getAll` reach only tags placed directly on a photo shared with the member. That is #651's rule, the
  same before and after this change.

## Tests

- Unit: `server/src/services/timeline.service.spec.ts` (unset accepted and passed through; with partners it still
  becomes timeline), `server/src/gallery/services/gallery-search.service.spec.ts` (accepted in browse mode).
- Medium: `server/test/medium/specs/gallery/tags-page-archived.medium.spec.ts` replays the issue through
  `TimelineService`: the owner's archived photo under its tag and its parent tag, a member still seeing the owner's
  photo but not the owner's archived one, explicit archive still refused. On the old rule its first two cases fail
  with the 400.
- Medium: `server/test/medium/specs/services/gallery-search-options.service.spec.ts` no longer lists the unset request
  among the refused ones; an explicit archive with either flag stays refused there, on both endpoints.
- Oracle: the variants and checks above.
- Web: `tags-page.spec.ts` asserts the page still sends `withSharedSpaces` (#647) and no longer sends `visibility`.
  The browser specs `web/test/medium/specs/filtered-views/selection.spec.ts` and `viewer.spec.ts` go back to upstream's
  rows for the Tags page: a photo archived there stays (from a selection) or the viewer advances past it. Gallery had
  changed them to "leaves" when #651's behaviour came in; the Favorites rows keep Gallery's "leaves".
- E2E: `e2e/src/specs/server/api/timeline.e2e-spec.ts` checks that `withSharedSpaces` with no visibility is accepted
  (your own timeline + archive, the spaces as the timeline shows them) and that an explicit archive with it is still a
  400.
- Search contract: the two fixtures that recorded the refusal are re-recorded under new names,
  `options-shared-without-visibility` and `timeline-buckets-shared-without-visibility` (in
  `mobile/test/fixtures/search_contract/`, written by `gallery-search-contract.e2e-spec.ts`); the iOS contract test
  replays them by hand, as it does the partner fixtures. No app sends these requests yet.

## Upstream diff

The one upstream file touched is the Tags page (`web/src/routes/(user)/tags/[[photos=photos]]/[[assetId=id]]/+page.svelte`):
its diff against `refs/upstream/v4.0.1` shrinks from 43 to 41 lines (the `visibility` line and the `AssetVisibility`
import go). `server/src/services/timeline.service.spec.ts` is upstream's spec; the two fork tests in it that pinned the
refusal were rewritten in place, and new fork tests went into fork files.
