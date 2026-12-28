# Android: a photo opened from the map or a place goes on to the next

**Status:** implemented · **Scope:** Android (`gallery-android/`) · **Issue:** #1473

## Problem

A photo opened from the map could not be swiped to the next one. The same was so on a place's page.

## Why

Both pages hand over the photo and the list it is seen in (`OpenPhoto`). The app's side dropped the list and opened the photo
by its link (`Route.Asset`), which has no list to go through.

## Change

- `Places.kt`: `openAmong` opens the viewer with the list and the photo's own row, as the person page does. Places and the map
  share it.
- `MapScreen.kt`: tapping a single photo's marker uses the list below the map only when the photo is in it. The list follows the
  map a moment later, so it can still be that of where the map was. The viewer shows the first photo of a list that does not have
  the one asked for, so it would open the wrong photo. Then the list is the marker's own spot instead.

## Only Android

The iOS app opens these photos with their list already (`Features.swift`, `map.hooks.openPhoto`). No server call, string or
stored value changes, so every pairing of app and server versions behaves as before.

## Tests

- `PlacesTest`: a photo of the map and one of a place open with the list they are seen in, by their own row.
- `MapScreenTest`: a photo that is not in the list yet opens among those of its own spot.
