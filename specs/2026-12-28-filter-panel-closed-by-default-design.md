# Filter panel closed on arrival (web)

## Problem

The filter panel starts open and takes 256 px from the photos before the person asked for it. Its state is also one saved choice for
every page: opened in an album, it opens again on the timeline, in a space and on the map.

## Behaviour

- The panel is closed each time you arrive on a page that has it: photos, albums, spaces, map. The filter button opens it.
- It stays as you left it while you are on that page: opening a photo and coming back, searching or filtering does not close it.
- Going from one album or space to another counts as an arrival.
- The panel of the "add photos" picker still starts open, and phones still open theirs on demand.

## Change

- `FilteredTimelineController` and `MapFilterController` start with `filterCollapsed = true`; the first sets it again when `entityKey` changes.
- `loadFilterCollapsed`, `saveFilterCollapsed` and the panel's `persistCollapsed` go away. `gallery-filter-collapsed` in the browser's
  storage is no longer read.
