# Phone filters: a bottom bar like the app, a drawer over the page, one line of chosen filters

## Problem

On a phone (below 640 px) the filter panel is a 256 px column beside the page. It pushes the photos and squeezes them, and the chosen filters (chips, result count, Clear all) pile up in several rows. On the album page the top of that block can be cut by the top bar. The filter button and the magnifier sit at the top, while the mobile app has them in the bar at the bottom.

## Decisions

- Phone only (below 640 px). From 640 px up nothing changes. Between 640 and 768 px the page keeps what it has today: the filter button in the toolbar (when the panel is collapsed), no magnifier, the Years / Months / All pill and the size buttons at the bottom.
- The floating bar at the bottom is, from left to right: filters button, Years / Months / All, magnifier. All three are 44 px high, with the 24 px icons of the top bar. The button keeps its dot while a filter is on. There is no filter button or magnifier at the top.
- The two size buttons beside the pill (#1633, #1638) are left out below 640 px on every page. With them the bar is 411 px wide, more than a phone's 390. Pinch does the same there, and they were already hidden while filters are on, for the same reason.
- The magnifier opens the keyboard at once and a search that takes the whole page, like the general search: the field at the very top with a cross, a line, then the page's own suggestions. It is the page's `ScopedSearch` (search in place), so the field still names where it searches. Before the first letter it offers the first few people, places and tags of the page, or it would be blank. New text is also searched when the check above the iPhone keyboard lowers it. Searching, a pick, the cross, Escape or the keyboard going down closes it; the searched text stays in the chips row, and the magnifier opens it again with that text.
- The panel opens from the side over the whole page, its top bar too, and is the same component on every page and on the map (#964). It first stopped under the top bar, which cut the bar's rounded lower edge. The button is the one in the bottom bar.
- The chosen filters are one row at the top that scrolls sideways (count, chips, Clear all, Add all). It leaves a 16 px gap under an album's app bar (8 px under the header of a space or of its album) and scrolls from edge to edge, as wide as the bar above it. On the pages with a title (album, space, space album) its place is kept while nothing is chosen, so the title and the photos do not move when a filter is.
- A page offers only what it has: no search, no magnifier; no filters, no button.
- On a computer Photos has no magnifier beside Years / Months / All (the search bar at the top is there). On a phone it has one, `Search in your photos`: one new string, `search_in_photos`, in every language of `i18n/gallery`.

## Design

- `phone-bar.svelte.ts` (new): `PhoneBar`, set in the Svelte context by the page (`FilteredTimeline`, the space album page). It holds what the page offers (filters button state and callback, the search field's props) and whether the search is open.
- `phone-floating-bar.svelte` (new): the bar. Rendered by `Timeline` where the pill was, and by the page itself while text results or the no-match screen replace the timeline (without the pill during a text search, as on a computer). Buttons show below 640 px only (`usePhoneViewport`).
- `phone-search-field.svelte` (new): mounts `ScopedSearch` in its `page` form.
- `ScopedSearch` `variant="page"`: always in the page (hidden), so `show()` can focus the field in the very call of the touch, which iOS Safari needs to raise the keyboard. Field text is 16 px (iOS zooms below that). It fills the `visualViewport` (down to the keyboard), keeps the top safe area, and closes when the field loses the focus or the keyboard goes.
- `filter-drawer.svelte`: the map's drawer extracted (portalled to the body, scrim), now over the navigation bar and clear of the notch. Adds Escape, a focus trap that returns focus to the button, `overscroll-contain`, `touch-none` on the scrim. The column is 256 px, the panel's own width (it was 288 px, which left an empty 32 px strip).
- `phone-viewport.svelte.ts` (new): "window narrower than 640 px", same limit and method as the map.
- `FilteredTimeline`, space album page: below 640 px the panel is in the drawer. Open or closed is local state, never the saved "collapsed" preference. The add-photos pickers keep their button in the chips row.
- `FilteredMapPage`: uses `FilterDrawer`.
- `active-filters-bar.svelte` / `filter-toolbar.svelte`: below `sm` one nowrap scrolling row; the 60 px kept for the date scrubber (`pointer-fine:pe-15`) is dropped below 640 px.
- `FilterToggleButton` gets a `floating` look; `ScopedSearchButton` takes a `class`.

## Tests

Unit: bar (order, height, dot, only what the page offers, hidden while searching, size buttons from 640 px only), full page search (focus in the same call, 16 px, suggestions below and before typing, cross, Enter), drawer, active filters row. Playwright (mock server, 390x844 and 700x900): bar order and height, no button at the top, full page search focused at once and closed by Escape and the cross, drawer closes three ways, one scrolling row with Clear all reachable, tablet and desktop unchanged.

## Not done

Tablets (640 px and up) keep the beside-the-page panel. The picker keeps its own panel state. The keyboard itself and iOS behaviour were not tried on a real phone.
