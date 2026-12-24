# Android: the memories stay while photos are selected

**Status:** implemented · **Scope:** Android (`gallery-android/`) · **Issue:** #1468

## Problem

Holding a photo near the top of the Photos tab selected several photos instead of one.

## Why

The photo grid drew the row of memories only while nothing was selected. Holding a photo selects it, so the row went away
under the finger, and every photo below moved up by the row's height. The finger was still down, and a held finger that is
over another photo selects by dragging. So the photos that had moved under it were selected too.

## Change

The row of memories stays while photos are selected (`PhotosTab.kt`). Nothing moves when a selection starts or ends.

Two other ways were left out:

- **Starting the drag only after the finger moved some distance.** The photos would still jump, and the one that was held would
  no longer be under the finger.
- **Scrolling by the row's height as it goes.** It hides the jump at the top of the list only, and moves the list again when
  the selection ends.

## Only Android

The iOS app (`PhotosTab.swift`, `placeLane`) and the Flutter app (`photosMemoryLaneVisibleProvider`) never tied the row to the
selection. No server call, string or stored value changes, so every pairing of app and server versions behaves as before.

## Tests

`PhotosTabTest`: with a row of memories above the grid, a photo of the first row is held and the finger moves by a few pixels.
One photo is selected, and the row is still there.
