# Filters on a person's page (#1410)

## Problem

`/people/<id>` and `/spaces/<sid>/people/<id>` list every photo of a person with no way to narrow them. Photos,
albums, spaces, the map and Recently Added all have the filter panel.

## Decision

- Both pages render `FilteredTimeline` with a `FilteredTimelineController` (`person-timeline.ts`), like an album.
  `urlMode: 'filter-state'`: filters are in the URL, so back/forward and closing the viewer keep them.
- **The page's person is the scope, not a filter.** They are added to every request and never appear as a chip,
  in the People list, in the filter count or in the URL. A URL naming them is read without them.
- **People list.** `GET /search/suggestions/filters` ignores the people filter when it lists people, so here it
  would offer people who are in no photo with this one. The panel asks `POST /search/options` for the `people`
  dimension instead, which applies it. That list may name the page's person by another id (a `person:` token, or a
  space's profile of them), so they are recognised as the selected person that no filter names. Unnamed people are left out for the same reason. No server change.
- **"Unidentified people"** works as on the other pages: the photos of this person that also show somebody without a
  name. `POST /search/options` does not take that filter, so while it is on the People list may still offer somebody who
  is in no photo left.
- **Counts.** The number under the name stays the person's total; the filtered count is in the active-filters bar.
- **"Add all N to…"** shows without any filter (`implicitFilter`), as the global page did before, and collects the
  filtered photos once filters are set. The space page gets it too, as the space's own page has it; it collects inside
  the space only.
- **Space page** sends `spacePersonIds` with the page's person first. The server ignores a lone `spacePersonId`
  when the list is present.
- **Phone.** Without the toolbar the person sits where they did before the filters: no room kept for the toolbar, which a
  phone hides while it holds only the pill and "Add all". With it (its filter button or chosen filters), the header is
  closer to it. The photos keep the page's own side margins.

No text search on these pages: the panel's Text section covers file name, description and text in the photo.

## Version pairings

| Pairing               | Result                                                         |
| --------------------- | -------------------------------------------------------------- |
| New web, new server   | As described.                                                  |
| Older web, new server | Unchanged: no endpoint or DTO changes.                         |
| Mobile apps           | Unchanged.                                                     |

## Tests

- `person-timeline.svelte.spec.ts`: request, URL round trip, page person kept out of the filters, collect terms.
- `person-filter-config.spec.ts`: scope of every list, page person and unnamed people left out, space scope.
- Both page specs: a filter narrows the timeline and the header keeps the total.
- `person-detail-page.spec.ts`: a phone gets no empty toolbar row.
- `filter-section-parity.spec.ts`: both pages expose every section.
