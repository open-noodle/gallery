# One selection bar: albums

**Status:** in progress · **Scope:** Android (`gallery-android/`) and iOS (`gallery-ios/`) · **Issue:** #1630

## Problem

Selecting photos in an album offered less than selecting them in Photos. Share, Download, Favorite, Archive, Delete and Move to
locked folder were missing, although the action lists of both apps have them for albums. On Android they showed up only after
tapping Search in the selection bar.

## Why

Both apps have one selection bar that works from the action list. The album page drew a bar of its own instead, with a few buttons
written by hand.

- **Android:** the shared bar was already wired up on the album page, but was only drawn while the page was searched.
- **iOS:** the album page had a hook for the shared bar that nobody filled, and fell back to its own.

## Change

The album page shows the shared bar in both apps, and its own bar is removed.

| Action | Before | Now |
| --- | --- | --- |
| Share, Download, Favorite, Archive, Delete, Lock and the rest of the list | missing, or only while searching | on the bar or under More |
| Add to | on the bar | on the bar |
| Remove from album, Set as album cover (owner) | on the bar | under More |
| Slideshow | Android: on the bar. iOS: missing | under More |
| Search | on the bar | on the bar |

The bar itself is not changed. On Android it scrolls sideways when it does not fit, so on narrower phones More comes into view after
a swipe, as it does in Photos today.

Who may do what does not change: the action lists decide, as on every other page. A member who does not own the album gets Share,
Share link, Download and Add to, and nothing that changes the album.

On iOS, Remove from album now asks first, as the shared bar already did in a space's album and in a searched album. Add to still
leaves out the album the photos were selected in.

## Not in this change

Spaces and, on Android, a space's albums still draw their own bar. They follow in the next change, together with "Set as space
cover". After that the remaining pages are compared between the apps.

## Compatibility

No server call or stored value changes, and the only new strings are those of the What's new entry, so every pairing of app and server versions behaves as before.

## Tests

- **Android:** `AlbumPageTest` (the page draws no bar of its own), `SearchedAlbumActionsFlowTest` (the shared bar over the album
  page: what it offers, removing two photos, setting the cover, and the same while the album is searched), `SelectionSearchFlowTest` (searching with photos selected
  in an album).
- **iOS:** `AlbumSelectionBarTests` (what the owner and other members are offered, and what is said about the cover).
