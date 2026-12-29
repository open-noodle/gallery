# One "No photos match your filters" screen on every page with the filter panel

## Problem

When the filters match nothing, each page said it differently, or not at all:

- **Photos**: a small "No results" placeholder.
- **Recently added**: the invitation to upload photos, which is false when the library has photos.
- **Albums, spaces, space albums**: a line of text and a link, each with its own wording.
- **Albums, seen on a real album**: nothing, a blank centre.

## Decisions

1. Every page with the filter panel shows the same thing in the centre: an icon, "No photos match your filters", a hint
   to clear them, and a "Clear filters" button. It is one new component, `FilteredEmptyState`.
2. The button removes every filter, like "Clear all", and the photos come back. It stays on the page or album.
3. With no filter and no photo, each page keeps its own screen (upload invitation, empty album, and so on).
4. A text search that finds nothing shows the same screen, on Photos, in a space and in both album pages. There the
   button also clears the text.
5. One new string, the hint (`filtered_empty_clear_hint`). The title and the button reuse existing ones.

## Cause of the blank centre

`FilteredTimeline` replaced the `<Timeline>` by the message while the filters matched nothing. Removing the timeline
destroys its manager, which resets `isInitialized`. The page then read "not loaded", mounted the timeline again, which
loaded, found nothing, and was replaced again: a loop of mount, load and unmount. Over a real network the screen is
blank for most of each turn. On a fast mock it showed as repeated requests to `/timeline/buckets` and Svelte
`derived_inert` warnings.

## Design

`FilteredTimeline` decides by itself: the controller has finished loading, holds nothing, and a filter is active (the
add-photos picker's filters while it is open). It then shows `FilteredEmptyState` and keeps the page's `<Timeline>`
mounted, wrapped in a hidden `div`, so its manager keeps its state. The `filteredEmpty` and `isFilteredEmpty` props are
gone, and so are the albums' and spaces' own wording.

The two album pages (album, space album) are the exception: the album's title, dates and description are the
`<Timeline>`'s leading content and must stay on screen. They pass `emptyInTimeline` (the space album page lays out its
own page and just does it), keep the `<Timeline>` visible and render `FilteredEmptyState` in its `empty` snippet, which
sits right under that content. The timeline stays mounted, so there is no loop. The two person pages (person, Space
person) do the same, so the person's photo and name stay on screen. While the add-photos picker is open
the album's header is not shown, and the picker keeps the hidden-timeline version above.

The space album page lays out its own page, so it does the same twice, once for the album and once for the add-photos
picker.

The page's own `empty` snippets are untouched: they show only when no filter is active.

## Tests

- `FilteredTimeline` through each page's unit spec: Photos, Recently added, Space, Space album (album and picker),
  Album picker.
- Playwright with the mocked server (`filtered-empty.spec.ts`): Photos, Recently added and Albums with a filter that
  matches nothing, the screen shows and stays, the button brings the photos back and keeps the page; a filter chosen in
  the album's panel; an empty library still invites the upload.
