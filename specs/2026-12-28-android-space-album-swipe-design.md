# Android: a photo opened from an album in a space goes on to the next

**Status:** implemented · **Scope:** Android (`gallery-android/`)

## Problem

A photo opened from the page of an album in a space could not be swiped to the next one. From the album's own page, and from the
space's page, it could.

## Cause

The page of an album in a space hands over the photo without an album (`SpaceAlbumPage`), since the album may be none of the viewer's.
The app then opened the photo by its link alone (`Route.Asset`), which has no list to go through. The same was fixed for the map and
places in #1502.

## Behaviour

- **Given** an album in a space, **when** one of its photos is opened, **then** a swipe goes on to the next photo of that album.
- **Given** the album is not the viewer's own but only seen through the space, **then** it is the same.
- Albums, a space's page and links to a photo open as before.

## Design

- `Collections.kt`: the page's route already names the space and the album. `photoRoute` puts both into `Route.Asset`, which has
  fields for them. No page set both until now.
- `Viewer.kt`: `scopeOf` decides what a photo is seen among. With both set it is `TimelineScope.SpaceAlbum`, the list the page itself
  shows. It does not ask whether the album is the viewer's.

## iOS

No change. There the page opens the viewer over its own grid (`SpaceAlbumPage.swift`), with its list.

## Tests

`PhotoScopeTest`: what a photo is seen among, from an album in a space, an album, a space's page and a link.

## Version pairings

No server call, string or stored format changes. A route kept by an older version still reads.
