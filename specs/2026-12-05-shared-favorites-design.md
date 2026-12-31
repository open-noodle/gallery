# Shared favorites in a Space

Status: proposed, 2026-12-05. Discussion: #1382. Builds on per-user favorites (#763,
`specs/2026-07-20-per-user-favorites-design.md`).

## Why

Since #763 a heart is a fact about (user, asset), private to the person who set it. That is the
right default. A family sharing one Space still wants "the photos either of us loved", which is how
the iCloud Shared Library behaves. Today the only way to get it is to copy hearts between accounts
with an external script, which breaks #763's write rule ("no write by user A can ever change what
user B sees").

## Decision

1. **A per-member setting, `shareFavorites`**, on `shared_space_member`, off by default. A member
   sets it on their own row only, through `PATCH /shared-spaces/:id/members/me/preferences`, like
   `showInTimeline` and `sharePersonMetadata`. Nobody else can switch it, in either direction: it
   exposes only the member's own hearts, so there is nothing for an owner to moderate.
2. **Read only.** Hearts stay per user. #763's "no cross-user write" is untouched: no path adds or
   removes another member's heart. The setting is a consented exception to "no cross-user read":
   a member's heart becomes visible to the other members of a Space where they switched it on, and
   only on that Space's photos.
3. **A third value in the Favorites filter**: All / Favorites / **Shared favorites**. On the wire it
   is `isFavorite=true` plus `withSharedFavorites=true`. An asset matches when the caller favorited
   it, or when it belongs to a Space S where:
   - the caller is a member of S,
   - another member M of S has `shareFavorites = true` on S,
   - M favorited the asset.

   With `spaceId`, S is that Space only. `withSharedFavorites` without `isFavorite=true` is a 400 on
   the timeline, `POST /search/options` and the search endpoints (metadata, statistics, random, large
   assets, smart); the filter suggestions ignore it.
4. **What does not change.** `isFavorite` in every response, the heart on thumbnails and in the
   viewer, the `/favorites` page and the sync streams all stay the caller's own, in the web and the
   mobile app.

## The predicate

`sharedFavoriteExistsFor(eb, viewerId, { spaceId? })`, a correlated `EXISTS` next to
`favoriteExistsFor`:

```sql
EXISTS (
  SELECT 1
  FROM asset_favorite
  JOIN shared_space_member            -- the member who shares
    ON shared_space_member."userId" = asset_favorite."userId"
   AND shared_space_member."shareFavorites"
  JOIN shared_space_member AS viewer_member  -- the caller, in the same Space
    ON viewer_member."spaceId" = shared_space_member."spaceId"
   AND viewer_member."userId" = :viewerId
  WHERE asset_favorite."assetId" = asset.id
    AND asset_favorite."userId" <> :viewerId
    [AND shared_space_member."spaceId" = :spaceId]
    AND asset.visibility IN ('archive', 'timeline')   -- spaceVisibilityGate, defense in depth
    AND (the asset is in that Space: direct, linked library or linked album, through
         spaceAssetPathBranches with scope { spaceIdRef: shared_space_member."spaceId" })
)
```

One helper, `favoriteFilterFor`, is the whole Favorites filter on every surface below: `NOT
favoriteExistsFor(viewer)` for `false`, `favoriteExistsFor(viewer)` for `true`, and with
`withSharedFavorites` `favoriteExistsFor(viewer) OR sharedFavoriteExistsFor(viewer)`. The member join
(`sharingMembers`) also gives the suggestions a cheap guard, `sharesFavoritesWith`: with nobody
sharing, no asset is scanned. The asset still has to pass the
surface's own scope and visibility gates: the predicate only narrows. A favorite never makes an
asset visible.

## Surfaces

| Surface | Request | In this change |
|---|---|---|
| Photos timeline | `GET /timeline/buckets`, `/timeline/bucket` with `withSharedFavorites` | yes |
| Space timeline | same, with `spaceId`: hearts shared in that Space only | yes |
| Filter suggestions | `withSharedFavorites` narrows the facets; new `hasSharedFavorites` | yes |
| Cities of a country, models of a make (`GET /search/suggestions`) | `withSharedFavorites`, sent by the web panel with `isFavorite` | yes, added after 6.0 |
| Text search on those two pages | `POST /search/smart` with `withSharedFavorites` | yes |
| Mobile search mode on Photos and in a space | `POST /search/options`, `/timeline/buckets`, `/timeline/bucket`, `/search/smart`, `/search/metadata` with `withSharedFavorites`; new `hasSharedFavorites` in the options' availability | yes |
| Map, albums, search page, `/favorites` | none | no: the chip is not offered |

The web panel offers the third chip when the suggestions say `hasSharedFavorites`. Only the Photos
and Space timelines pass it on (`buildMapFilterConfig(spaceId, { sharedFavorites: true })`), never
the map, and `isSharedFavoritesFilter` is the one test of the selected value. The Favorites section stays visible when the caller has
no favorite of their own but someone shares theirs. The URL carries the value as `favorite=shared`.

The switch lives in a new **Settings** tab of the Space, after Activity (asked in review: the ⋮ menu
was getting crowded). The tab takes every setting of the Space, moved from where it was, each
section shown to whom may change it:

| Section | Who | Moved from | Component |
|---|---|---|---|
| Details: name, description, color, Save | owner, editors | the Edit Space modal (⋮ menu and the cover's ✎) | `space-details-settings.svelte` (was `SpaceEditModal.svelte`) |
| People: Show pets | owner, when faces are on and the Space has pets | ⋮ menu | the page |
| Permissions: what editors can do | owner | the Members tab | `space-member-permission-settings.svelte` |
| Your preferences: my timeline, share person names, share my favorites | every member | ⋮ menu (the third is new) | `space-member-settings.svelte` |

The ⋮ menu keeps the actions: Add all my photos, Leave, Delete. The cover's ✎ keeps the cover
(change, reposition) and its Edit Space opens the tab. Switches save at once and are put back when
the change fails or, for hiding from my timeline, when the confirmation is cancelled; the details
form saves on Save, which stays off until something changed. Face recognition on/off has no web
control today and gets none here. The native apps take only the member's switches (see Mobile below).

`TimelineManager.isExcluded` drops a loaded asset whose `isFavorite` does not match the filter. Under
Shared favorites a member's heart is not the viewer's `isFavorite`, so the check is skipped when
`withSharedFavorites` is set: the server already filtered. For the same reason the client cannot judge
an asset the server did not send, so under Shared favorites nothing is inserted from a live event (a new
upload) or a local change (an unstacked child, an unarchived photo): the timeline shows them on its next
load.

The map and the albums do not offer the chip: a `favorite=shared` that reaches them (the map pin of an
asset opened under the filter, a typed URL) reads as plain Favorites, which is what they show.

Text search (query mode) sends `withSharedFavorites` too, but its facets response has no
`hasSharedFavorites` yet: there the chip shows only while it is selected.

### `POST /search/options`

The native apps read their filters from `POST /search/options`, which takes `withSharedFavorites`
like the endpoints it stands for (400 without `isFavorite=true`, in both modes). Its availability gains
`hasSharedFavorites`, optional in the schema so a newer app reads an older server's answer: a probe on
the request the Shared favorites filter sends (the favourites scope of #763, plus the shared hearts), so
a favourited stack child counts as the filter shows it. The predicate sits in the probe's set rather than
in the probe itself, because it reads `asset.visibility` and `asset.libraryId`, which the shared
materialised set does not carry. `sharesFavoritesWith` is an uncorrelated condition, a one-time filter:
with nobody sharing, no asset is scanned. `hasFavorites` keeps probing the caller's own hearts, even
under Shared favorites. The unfiltered answer is cached per screen; switching `shareFavorites` moves the
`shared_space_member` watermark, so the next request recomputes it (served stale once, as any change).

### Mobile

The native apps carry the feature. The Flutter app is deprecated and is unchanged: it never sends
`withSharedFavorites` and ignores the new response fields. Both native apps do the same, with the same strings.

- **Your preferences.** The space's ⋮ menu has **Your preferences** in place of Hide from / Show on timeline:
  my timeline (no confirmation, as before), person names (new on mobile) and my favorites
  (`PreferencesModel`/`PreferencesScreen` on iOS, `SpaceModel.choose`/`PreferencesPage` on Android). Every
  member has it, whatever their role. Each switch shows its new state at once, saves alone, and goes back with a
  message when the server refuses; the switches wait while one is saved, and all wait offline. Person names and
  favorites are not synced: they come with the member's own row in the server's answer (`GET /shared-spaces` on
  iOS, `GET /shared-spaces/:id/members` on Android), kept for reading offline. A choice the answer does not carry
  is not shown.
- **The Favorites filter.** On Photos and in a space (`offersSharedFavorites`), once the page's availability says
  `hasSharedFavorites` (or while it is selected), the Favorites widget is a choice of two, Mine and Shared, in place
  of the switch; tapped again, a choice is taken back. The search field's token reads "Favorites" or "Shared
  favorites", and typing finds both by those names. The widget stays when only someone else's hearts exist.
- **Archived only** leaves the timeline, where shared favorites live: of the two, the one chosen last holds.
- **Moving a search.** Where a page has no such choice (an album, a person), shared favorites are the viewer's own;
  going back they are shared again, unless favorites were turned off or archived photos chosen meanwhile. A recent or
  restored search is fitted to its page the same way. It is stored as `favoritesOnly` plus `sharedFavorites`, so an
  older app reads it as plain favorites.

## Authorization truth table (rule 7)

Write gate, `PATCH members/me/preferences { shareFavorites }`:

| actor | result |
|---|---|
| owner, editor, viewer of S (every `SharedSpaceRole`) | 200, writes their own row only |
| non-member | 403, nothing written |
| server admin, not a member | 403, nothing written |

Read gate. World: Space S with the sharer M and the actor; asset P in S, favorited by M; asset Q,
M's photo that is not in S, favorited by M; Space S2 where M is a member but does not share, with
asset R in S2 only, favorited by M.

| actor | M shares in S | P in Shared favorites | Q | R |
|---|---|---|---|---|
| owner, editor, viewer of S | on | yes | no | no |
| owner, editor, viewer of S | off | no | no | no |
| non-member of S | on / off | no | no | no |
| server admin, not a member | on / off | no | no | no |

Every cell is checked on the Space tab (`spaceId`), the Photos timeline and search. The actor's own
favorites still show in every row (the Favorites filter keeps its meaning). The plain Favorites
filter (`isFavorite=true` alone) never shows P, Q or R. The medium matrix takes its expectations
from this table, snapshots the grid, and was mutation-checked with the `shareFavorites` join
removed.

## Version pairings (rule 6)

- **New server, older Gallery app or stock Immich app**: they never send `withSharedFavorites` and
  ignore the new optional `shareFavorites` and `hasSharedFavorites` response fields. The member
  sync payload (`SyncSharedSpaceMemberV1`) is unchanged, so nothing new reaches a client that
  cannot decode it.
- **New web, older server**: web and server ship in one image. A third-party client that sends
  `withSharedFavorites` to an older server gets my favorites only (the field is stripped).
- **New native app, older server**: the member response has no `shareFavorites`, so Your preferences has no
  favorites switch; the availability has no `hasSharedFavorites`, read as false, so the Favorites widget stays a
  switch. Only a search kept from a newer server can still send `withSharedFavorites`, which an older server strips.
- **Older native app and the Flutter app, new server**: the two-value filter and the ⋮ timeline item, as before; the new optional
  fields are ignored.

## Switching back

The column lives on a fork table, which `revert-to-immich.sql` drops whole. `down()` drops the
column: the setting is a fork-only fact with no Immich equivalent to move it to, as in
`1801400000000-AddSpacePersonMetadataAuthor`. A downgrade followed by an upgrade therefore turns every
member's sharing off, the privacy-safe side. No upstream table changes.

## Tests

- `server/test/medium/specs/gallery/shared-favorites-boundary.medium.spec.ts`: the edges of the read gate on
  every endpoint that takes `withSharedFavorites`, for every actor: a photo a non-member sees through another
  space, a heart outside the space, private photos, and sharing that ends (switched off, a member leaves or is
  removed, a photo or album leaves the space). Mutation-checked: dropping the viewer's membership or the
  `spaceId` scope fails it, and nothing else.
- `server/test/medium/specs/gallery/shared-favorites-matrix.medium.spec.ts`: the rule-7 matrix above,
  every `SharedSpaceRole` plus non-member and admin non-member, sharing on and off, over the Space
  tab, Photos, search and both suggestion scopes; the write gate; the grid snapshot. Mutation-checked:
  without the `shareFavorites` condition 11 tests fail, without the Space-path condition 4 do.
- The matrix also reads `POST /search/options` on Photos and the Space tab: the Shared favorites total
  and the `hasSharedFavorites` probe, from the same truth table.
- `gallery-search-options.service.spec.ts`: Shared favorites counts as `/timeline/buckets` and
  `/search/smart` return, the probe off and on, ignoring the favourite filter in both modes, and when
  every inline probe runs out of time; the 400; the favourites probe request without the shared hearts.
- `rbac-oracle.medium.spec.ts`: the only change is the new `hasSharedFavorites: false` field.
- The search contract fixtures the native apps replay (`mobile/test/fixtures/search_contract`): every `POST /search/options` availability gains
  `hasSharedFavorites: false` (nobody shares in the seed).
- Both native apps: the role table of every space control against the policy, with a refusal leaving nothing changed
  (`SpaceCallMatrixTests` on iOS, `SpaceRoleMatrixTest` on Android); each switch at once, alone, put back, and hidden
  for an older server (`SpacePreferencesTests`, `SpacePagesTest`); the parameters per page, the wire, the exclusion,
  storage and the divided widget per page and availability (`SearchStateTests` and `SearchWidgetsTests`,
  `SearchRulesTest` and `SearchWidgetsTest`); moving a search and typing through the shared fixtures `search_scope` and
  `search_typing`.
- Web: the three-chip component, `favorite=shared` in the URL, the options each surface sends, the
  Settings tab (`space-settings-page.spec.ts`: the sections by role, pets, permissions;
  `space-member-settings.spec.ts`: each switch, the hide confirmation and its cancel, a failed change
  put back; `space-details-settings.spec.ts`: the details form), guards that the ⋮ menu and the
  Members tab no longer carry what moved, `timeline-manager.gallery.spec.ts` (a loaded shared favorite
  kept, nothing inserted from a live event or a local change; mutation-checked) and
  `gallery/shared-favorites.spec.ts` (`favorite=shared` on the map and an album reads as Favorites).
- Server unit: `search-scope.spec.ts` for the 400 on the search endpoints.
- Docs: `shared-spaces.md` gets a "Space Settings" section and points the moved settings to it.
- e2e: `spaces-albums-timeline.e2e-spec.ts` hides and shows a Space through the Settings switch.

## Upstream diff

Lines changed against `refs/upstream/v3.4.2`, before → after this change (generated files aside):

| file | before | after |
|---|---|---|
| `server/src/repositories/asset.repository.ts` | 592 | 594 |
| `server/src/repositories/search.repository.ts` | 276 | 278 |
| `server/src/utils/database.ts` | 262 | 259 |
| `server/test/small.factory.ts` | 356 | 357 |
| `web/src/lib/managers/timeline-manager/timeline-manager.svelte.ts` | 196 | 203 |

Each is an option field or a single call into `src/gallery/utils/shared-favorites.ts`; `database.ts`
shrinks, its favorite ternary now being that call. The timeline manager carries three `withSharedFavorites`
conditions (`isExcluded`, `upsertAssets`, the Gallery list of `canInsertAssetFromLiveEvent`). The mobile
files the change touches are all fork files.

## Not in this change

- Showing who favorited a photo ("♥ Alex" in the viewer's info panel): a natural follow-up, read
  through the same predicate.
- The map and album surfaces.
