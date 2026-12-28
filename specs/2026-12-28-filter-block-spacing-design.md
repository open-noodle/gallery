# Spacing of the filter block on album pages

**Date:** 2026-12-28
**Scope:** web only, `web/src/lib/gallery/filtered-timeline/FilteredTimeline.svelte` and its album page test. No server, API or upstream file changes.

## Problem

On a page where the filter panel sits on the page background (the album page), two gaps are off.

- The panel's top edge sits 16px below the app bar. The Years / Months / All pill beside it sits 8px below (the toolbar's own `py-2`). The two tops do not line up.
- Below 768 px (phone and small tablet) the toolbar touches the bar above it.

## Decisions

| Question                  | Decision                                                                                          |
| ------------------------- | ------------------------------------------------------------------------------------------------- |
| Top of the panel          | `pt-2` instead of `py-4`: level with the pill. Below 768 px `max-md:pt-4`, level with the toolbar below. The bottom keeps `pb-4` (lifted off the window edge). |
| Space under the top bar   | `max-md:pt-4` on the toolbar (below 768 px), only where the panel is a floating surface (`surface`)               |
| Between 640 and 768 px    | Same fault seen at 700 px (chips against the top bar): the fix covers it                           |
| Other pages               | Unchanged: `UserPageLayout` pages have a card to blend into and keep `mb-2` alone                  |

## Tests

`page.route.spec.ts` (album page): the panel's wrapper has `pt-2` and `pb-4` and no `py-4`; the toolbar carries `max-md:pt-4`.
