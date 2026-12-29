# Similar photos in the web app: a readable chip and the shared filter panel

From discussion #1410.

## Problem

**View similar photos** opens `/search` with a `queryAssetId` term. The page showed that term like any other: a chip
reading "Query Asset ID" followed by the photo's UUID. It also had no Filters button, so the only way to narrow the
results was to edit the URL.

## Decisions

1. The Filters button sits next to Years / Months / All, as on every page with this panel.
2. Active filters show in the shared bar, in the same toolbar. They are not added beside the "Similar photos" chip.
3. The panel is the one of the other pages, on a computer and on a phone: same component, same behaviour, same layout.
   No variant for this page.
4. The Text and Aspect ratio sections are there and work, which needs a small server change.

## Design

### The page

A similar search renders `SimilarPhotosTimeline`: the shared `FilteredTimeline` with the album page's settings (same
`<main>`, `surface` panel). Its toolbar, filter bar and panel are therefore the shared ones, driven by a
`FilteredTimelineController` (`similar-photos.ts`). Where an album puts its upstream `<Timeline>`, this page puts the
"Similar photos" chip and the same `GalleryViewer` as before, because the results are ranked by similarity and have no
timeline buckets.

What the shared code gained for this:

- `GalleryViewer`: `grouping` is bindable, and `externalGroupingBar` hides its own Years / Months / All, which the
  toolbar shows instead.
- `FilteredTimelineController`: `totalCount`, the result count for a route without a timeline manager; "Add all" also
  uses smart search when the terms hold a `queryAssetId`.

Only `/search` with nothing but a `queryAssetId`, while smart search is on, takes this path. Every other search,
and a link that carries other terms beside `queryAssetId`, keeps the search page's own layout, requests and chips.

### The chip

`SimilarPhotosChip` reads "Similar photos", shows a small thumbnail of the source photo, and keeps the ✕. It is the
first thing in the results, where an album shows its title.

- The thumbnail opens the source photo in the page's own viewer, so closing it returns to the same results. The viewer
  lives in `GalleryViewer`, so that stays mounted while the viewer is open even when the filters match nothing.
- When the thumbnail fails (no access, no file) the label stands alone. The UUID is never shown.
- The ✕ removes the source photo only. The filters stay, as an ordinary search.

### The filters

Filters live in the URL parameters every page uses (`people=`, `type=`, `aspect=`, …), beside the `query` parameter
that holds the source photo. The page adds them to its `POST /search/smart` request.

Panel options, the date rail and the result count come from one `POST /search/options` request, not from
`POST /search/smart/facets`: the facets take no `visibility`, and this page searches the timeline only, so they would
offer people and places found only in archived photos. That response also carries every city and camera model, so
opening a country or a make sends nothing.

The chosen filters stay on the toolbar's one line, on every page that has them. They used to wrap to a second line
that pushed the photos down. Now the chips scroll sideways (trackpad, mouse wheel, Tab), "Clear all" and "Add all"
stay at the end, and "Add all" shows only its plus when the bar is under 768 px. Under 320 px the count gives its place to the chips. Phones keep the two lines they had.

"Unidentified people" is the one choice this page does not offer: `POST /search/options` does not take it
(`2026-12-26-unidentified-people-filter-design.md`), so the panel never learns that such photos exist and hides the
choice. `unidentified=true` in the address is ignored here, or the photos would be filtered and the counts not.

### Server

- `POST /search/smart` takes `description` and `originalFileName`, with the limits of metadata search. The query
  builder already applied both; only the request schema dropped them.
- `POST /search/options` takes `aspectClasses` and has a new `aspectClasses` dimension: the classes present, with
  counts, ignoring its own filter, in browse and query mode. It already took the three text filters.

Text search inside the other pages is unchanged: `POST /search/smart/facets` has no text filters, so a description or
file name chip still does not narrow those results.

## Compatibility

Every new request and response field is optional, and `aspectClasses` is only computed when asked for. The native apps
name the dimensions they want, so they receive the same responses. No database change. Existing
`?query={"queryAssetId":…}` links open as before.

## Testing

- Server: request schema (unit); similar photos narrowed by each text filter and by aspect class, options total against
  `/search/smart` results; class counts in both modes (medium).
- `similar-photos.spec.ts`: which searches qualify, URL to terms, option mapping.
- `SimilarPhotosChip.spec.ts`: label, thumbnail, opening by mouse and keyboard, failed thumbnail, removal.
- `page.similar.gallery.spec.ts`: panel to URL, requests and toolbar chips; Text and Aspect ratio; button and grouping in
  one toolbar; filtered URL; removals; empty results; three ordinary searches unchanged.
- `active-filters-bar.spec.ts`: the wheel scrolls the chips only when they are cut off.
- `filter-section-parity.spec.ts`: every section, no exclusion.
- `test/medium/specs/gallery/similar-photos.spec.ts`: open the source photo, close, reload, with and without results;
  many filters on one line beside the open panel.
