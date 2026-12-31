# Search results: open photo stays on top, Escape closes only the photo

## Problem

On a page with the in-page search (`?q=`), the results grid (`SpaceSearchResults`) opens a photo without a route change.

- A: the hovered thumbnail (z-index 2 from `motion.css`) was painted over the open photo, because the page stayed visible under the viewer.
- B: Escape also ran the page's own Escape action (clear the search), because `assetViewerManager.isViewing` stayed false.

Both come from the same gap: the results grid never told `assetViewerManager` that a photo is open. The route layout hides the page while `isViewing` is true, and the album page's Close action stands down while it is true.

## Change

`space-search-results.svelte` calls `assetViewerManager.setAsset` when the cursor is built and `showAssetViewer(false)` when the viewer closes or the grid is destroyed. The cursor is built asynchronously, so an answer that arrives after the viewer closed, after the grid was destroyed, or after a newer request is dropped. Hiding the page forgets the grid's scroll offset, so the offset is saved on open and restored on close.

No upstream file changes. Every page that shows search results goes through this component (photos, recently added, albums, spaces, space albums), through `SmartSearchResults`. Favorites and archive have no in-page search results and are not affected.

## Tests

`test/medium/specs/search/search-results-viewer.gallery.spec.ts` (photos and album): the viewer is the topmost element at the hovered thumbnail's point; Escape closes only the photo and keeps `?q=`; Escape with no photo open behaves as before; next, previous and Escape work and the scroll offset survives. The mock API gets a `searchSmartFacets` handler.
