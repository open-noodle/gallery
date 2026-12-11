# Map: keep the markers out of deep reactive state

## Problem

On an iPhone the map page crashes the tab for libraries with a few hundred thousand geotagged assets
(#1216): Safari shows "A problem repeatedly occurred", Chrome (also WebKit) "This page can't be
opened". iOS terminates the page's WebContent process at its per-process memory limit. The kill comes
shortly after the markers arrive, zooming adds to it, and a narrower filter avoids it. In the
reporter's synthetic re-creation (WebKitGTK on Linux, generated markers, no basemap, not iOS) the map
page needed about 2.2 GB in the world view and about 0.9 GB without the deep proxies.

## Cause

The map page's `MapFilterController` held the fetched markers in deep `$state`
(`web/src/lib/gallery/filtered-map/map-filter-controller.svelte.ts`). `Map.svelte` builds its GeoJSON
source by reading every field of every marker, so Svelte created a proxy plus signals per marker.

`Map.svelte` had the same pattern for markers it fetches itself (on mount without markers, after a
settings change, after a delete or archive): it wrote them into its bindable `mapMarkers` prop. Svelte
deep-proxies a value written to an unbound bindable prop (`prop()` in
`svelte/src/internal/client/reactivity/props.js`: `runes && bindable ? proxy(value) : value`).

## Decision

The controller's `mapMarkers` is `$state.raw`. The markers are only ever replaced, never mutated.

`Map.svelte` keeps the markers it fetched in local `$state.raw` and builds the GeoJSON from those or
from the prop. Like a write to an unbound prop, a fetch wins until the parent passes a new array. The
prop signature stays, and no caller binds `mapMarkers`.

This is logic in an upstream file rather than a hook (AGENTS.md rule 5): the proxy is created by the
write itself, so the fix has to replace the three writes and the reads beside them. The diff of
`Map.svelte` against v3.4.2 grows from +24/−2 to +42/−10. Stock Immich has the same write and its map
page always loads the markers through it, so this part is a candidate for upstream.

Rejected: changing only the controller. It covers the initial load, but a delete or archive on the
map makes `Map.svelte` refetch all markers into the deep proxy again, which brings the crash back.
Follow-ups, not part of this change: render clusters and points as WebGL layers with HTML thumbnails
only for visible unclustered points (svelte-maplibre's `MarkerLayer` creates DOM markers for every
loaded tile), and cluster on the server per bounding box and zoom.

## Compatibility

Web only. No API, schema, sync or mobile change, so every client/server pairing behaves as before.

## Tests

`map-filter-controller.svelte.spec.ts` checks that the fetched array reaches `mapMarkers` unproxied.
`map.gallery.spec.ts` renders `Map.svelte` against stubbed svelte-maplibre parts (no WebGL) and checks
that the GeoJSON is built from the raw arrays, for parent markers, fetches and refetches. With deep
state in the controller both of its cases fail; with the previous write into the bindable prop four of
the five `Map.svelte` cases fail (the parent markers case covers a path that did not change).
