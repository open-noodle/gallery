# Parent tags in the Filter panel

**Date:** 2026-12-26
**Discussion:** [open-noodle/gallery#891](https://github.com/open-noodle/gallery/discussions/891)
**Scope:** server (the Filter panel's tag lists and the tag narrowing of its other lists, in `filter-suggestion.repository.ts` and `smart-facet.repository.ts`) and web (`web/src/lib/components/filter-panel/`: the tag list as a tree), plus their tests. No API shape, schema, migration or upstream file changes.

## Problem

Filtering by a parent tag already works everywhere: `withAnyTagId` (`server/src/gallery/utils/database.ts`) and `hasTags` (`server/src/utils/database.ts`) match through `tag_closure`, so `Travel` returns the photos tagged `Travel/Europe/Greece`. The web Filter panel just never offers the parent.

- `getFilteredTags` (`filter-suggestion.repository.ts`, `GET /search/suggestions/filters`, every browsing panel) and `getSmartFacetTags` (`smart-facet.repository.ts`, `POST /search/smart/facets`, the panel during a smart search) join `tag_asset` directly, so they list only tags attached to a photo, in practice the leaves. `2026-03-29-tags-filter-access-fix-design.md` chose that for `getAccessibleTags` ("for listing available tags, we want tags directly attached to assets") and the panel's lists followed it; it gives no reason beyond that.
- The panel shows those as a flat list of full paths, so a deep library is a long list of wrapping rows (`2026-07-30-filter-panel-tag-full-name-design.md` made them wrap to two lines).
- The phone apps already list every level: `POST /search/options` (`computeSearchOptions`) counts through `tag_closure`. So the same viewer sees `Travel` on the phone and not on the web.

A parent picked any other way (a filter URL carries tag ids, `?tags=`, `web/src/lib/utils/filter-url.ts`) also exposed a second gap: `buildFilteredAssetIds` narrowed the panel's other lists (people, places, cameras, ratings…) with `tag_asset.tagId = ANY(tagIds)`, exact ids. The timeline showed the whole branch, the lists beside it only the photos tagged with the parent itself, usually none.

## Decisions

| Question                         | Decision                                                                                             |
| -------------------------------- | ---------------------------------------------------------------------------------------------------- |
| Which tags the panel lists       | Every tag on a listed photo, and every level above it (`tag_closure` ancestors)                       |
| How a picked parent narrows      | By its whole branch, the same predicate as the timeline (`hasAnyTagOrChild`)                          |
| How the web shows a deep library | A collapsible tree: top levels first, a chevron opens a level in place, a closed level says "N inside" |
| What typing searches             | Each tag's own name at every level, with its path under it                                            |
| Which lists change               | The two panel lists. `GET /search/suggestions/tags` (`getAccessibleTags`) and `GET /tags` do not       |

The tree is option B of the round-2 mockups (`https://wormangel.github.io/gallery-private-mode/round-2/`), picked over a "Show parent tags" switch (one more setting, and six open levels make a long list) and a drill-down (one level at a time; the phone apps get that one, in their own PR).

### Rejected alternatives

- **Listing parents only on the web, from `GET /tags`.** The panel would mix two sources with different scopes: `GET /tags` lists every tag the user owns, photos or not, and a member's leaves only (#1600). The panel's list must follow the panel's scope (album, space, date range, the other filters), which only the suggestions query has.
- **Keeping the exact-id narrowing.** It was correct only while parents could not be picked from the panel.
- **A depth cap or `›` markers in the tree.** 12px a level fits six levels in the 256px panel; the indent alone reads as the hierarchy.

## Behaviour

### Server

- `getFilteredTags` and `getSmartFacetTags` add one join, `tag_closure.id_ancestor = tag.id` → `tag_asset.tagId = tag_closure.id_descendant`, over the same filtered asset set as before. A tag's levels always belong to the tag's owner (`upsertTags`, `TagRepository.insertTagWithClosures`), so a level reaches a viewer only together with a tag they already see, whose `value` already spells its name.
- A tag on no listed photo, and the levels above it, stay out, as before (a trashed photo's tag, an unused tag).
- `buildFilteredAssetIds` narrows by `hasAnyTagOrChild` (`server/src/gallery/utils/database.ts`), the predicate `withAnyTagId` now wraps. The tag list itself still drops the tag filter (`without(options, 'tagIds')`), so tags combine as "any of", as before.
- Smart facets already narrowed through the closure (`hasTags`, all of the chosen tags); unchanged.

### Web

- A list with levels shows as a tree. A tag goes under the nearest level the list names and shows the rest of its path; a list that names no levels is the flat list of full paths it always was, so a library without nested tags sees no change.
- A closed level with tags below it shows "N inside" (`filter_tags_inside`): the number of tags below it at every depth, not photos (photo counts per branch are not in the response).
- A branch holding a selected tag opens by itself, so a selection made elsewhere is in view; the reader can close it.
- Paging is unchanged: 10 rows, "Show N more" adds 50 (#1125). The tree pages its open rows. A selected tag beyond the page is pinned above the tree with its full path; moving it to the head, as the flat list does, would take it out of its branch.
- Two users' tags with one path (a space) keep a row each, as in the flat list.
- Typing switches to a flat list of matches on each tag's own name, with the path under it: "santo" finds `Santorini` once, where matching whole paths also returned `Fira` and `Oia` below it. The flat list keeps matching whole paths.

## Who sees a parent

The panel's lists keep their scope; a parent is listed to exactly the viewers, and in exactly the scopes, that already see a tag below it. The RBAC oracle's world has a nested tag (`tagParent/tagNested`, the owner's, on a space photo), and its snapshot pins it:

| Actor                                  | Scopes listing `tagParent` (and `tagNested`)         |
| -------------------------------------- | ---------------------------------------------------- |
| owner, owner elevated, stock owner     | default, shared spaces, shared + favourites, space    |
| partner                                | default, shared spaces                               |
| space editor, space viewer             | shared spaces, shared + favourites, space            |
| space viewer with the space off the timeline | space                                          |
| album editor, album viewer, stranger   | none                                                 |

Shared links appear in the oracle's grid (it calls the service), but the HTTP routes refuse them (`@Authenticated` without `sharedLink`). Before this change `POST /search/options` already listed `tagParent`, with its id and count, in the same 26 actor and scope entries that list `tagNested`: the web panel now shows what the phones were already sent. The oracle snapshot diff of this change adds `tagParent` to the 33 tag lists of "search suggestions and filter facets" that hold `tagNested`, and to no other; every other surface is byte-identical.

This adds no gate and widens no access check: no one reads a photo, a tag or a count they could not read before.

## Versions

- **Web and server** ship together; the web never meets an older server.
- **Native apps** use `POST /search/options`, unchanged. iOS calls `GET /search/suggestions/filters` only on an older Gallery server (`SearchCalls.suggestions`), which never has this change.
- **The deprecated Flutter app** falls back to `GET /search/suggestions/filters` when it cannot read `/server/features` (#1526, iOS 5.12.0 on a v6 server). It now gets the levels too: more entries of the same `{id, value}` shape, which its flat list shows and can pick, as it already does with `/search/options`. That narrows #1526's symptom (leaf tags only) without touching its cause.
- **Stock Immich** never calls these Gallery endpoints, and nothing in the database changes.
- **Third-party API clients** get more entries in the same array, never a changed field.

## Query cost

The levels come from `tag_closure` for the distinct tags on the listed photos (`tag_closure.id_descendant IN (SELECT tagId FROM tag_asset WHERE assetId IN …)`), not once per tagged photo: joining per photo returned the same rows but doubled the cost of a whole-library panel. Both columns of `tag_closure` are indexed. The filtered asset set and its `IN` are unchanged, and the narrowing predicate is the timeline's own.

Measured for the #1605 review with `EXPLAIN ANALYZE` (best of three, the medium tests' Postgres), on one library of 6,110 tags four levels deep on 20,000 photos, and the same at ten times the size (61,100 tags, 200,000 photos):

| Panel | Plan | 6,110 tags: before → after | 61,100 tags: before → after |
| --- | --- | --- | --- |
| A few photos (another user's, on the same server) | index scans; 9 `tag_closure` rows | 0.01 → 0.03 ms | 0.01 → 0.02 ms |
| One week of the big library | index scans at 10× | 1.7 → 2.6 ms | 0.4 → 1.1 ms |
| Narrowed by a leaf / a mid-level tag | bitmap index scans | 0.02 ms / 2.0 ms | 0.03 ms / 0.6 ms |
| Narrowed by a root (611 / 1,222 tags below it) | `tag_closure` bitmap, `tag_asset` hash join | 6.3 ms | 15 ms (before: no photos at all, exact ids) |
| The whole library | sequential scans, before and after | 12 → 17 ms | 177 → 263 ms |
| Smart search, every photo a candidate | dominated by the candidate search | 16 → 21 ms | 508 → 492 ms |

A whole-library panel reads every tagged photo before and after this change; the levels add the rest. Narrowing by a large branch scans `tag_asset` once, the planner's choice over a thousand index probes, as the timeline's `withAnyTagId` already does. `filter-parent-tags-query-cost.medium.spec.ts` keeps the small case: a panel over a few photos on a server holding 6,110 other tags reads fewer than 100 tag rows, for the browse list, the narrowing and the smart-search list; with `tag_closure_id_descendant_idx` dropped each reads 23,234 and fails. `space-scope-query-cost.medium.spec.ts` (EXPLAIN row budget for every statement of `getFilterSuggestions`) passes.

## Tests

- `server/test/medium/specs/gallery/filter-parent-tags.medium.spec.ts`: levels listed, unused and trashed tags left out, one row per level, narrowing by a parent (panel lists and the standalone suggestion lists), a space member and the owner's levels, smart facets. Eight of its ten fail on the code before this change; the two that pass pin what already held (tags on no listed photo, smart-facet narrowing).
- The RBAC oracle's nested tag, above.
- `server/test/medium/specs/gallery/filter-parent-tags-query-cost.medium.spec.ts`: the query-cost guard above, mutation-checked by dropping the index.
- `e2e/src/specs/server/api/filter-suggestions-parent-tags.e2e-spec.ts`: the list and the narrowing over HTTP.
- `e2e/src/specs/web/spaces-filter-panel.e2e-spec.ts`, "should include child tag photos when selecting a parent tag": it asserted only `if (await parentItem.isVisible())`, and the parent row never rendered, so it passed without checking anything. It now requires the row, its "1 inside", the chip and one result.
- Web: `tag-tree.spec.ts` (building, nearest listed level, flat lists, equal paths, open rows) and `tags-filter-tree.spec.ts` (top levels, opening, 12px a level to six levels, picking a parent, branches opening for a selection and closing again, own-name search with path, pinning beyond the page, flat libraries unchanged). Breaking the indent or the opening for a selection fails them.
