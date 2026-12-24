# The empty field of the native apps' photo search

**Scope:** `gallery-ios/`, `gallery-android/`, one shared fixture, one string, the user docs. No server change ·
**Discussion:** #1424

## Problem

With nothing typed, typing lists the recent searches and then "Recently opened": two albums or spaces. The list covers the photos
before anything was asked. The albums and spaces are a tap away in their tabs, and a name typed finds either.

## Behaviour

- With an empty field and nothing selected, typing lists nothing: no Recent, no Clear, no Recently opened.
- With photos selected, their actions still come before anything is typed.
- A letter brings the suggestions as before, and `@ # / >` still work.
- The apps no longer remember searches, nor which albums and spaces were opened. The people picker's own "Recent" people row is something
  else, and stays.
- The row of prefixes is already gone (`2026-12-23-native-search-shortcut-row-design.md`), so with nothing selected no panel shows at all.
- The keyboard still opens with the search, and the quick filters stay above the field until a letter is typed
  (`2026-12-23-native-search-opening-design.md`).

## What is lost

A past search is typed again: there is no list to tap. Up to ten searches per account go from each device, and cannot be brought back.

## Searches stored by earlier versions

They are erased, not only hidden.

- **Android:** `recent` in the settings file, for every account, at the first start (`SearchSettings.migrated`).
- **iOS:** the account's `search/recents` document in the server cache, at its next sign-in or start (`OldSearchRecents`). The cache has no
  way to take one document out, so an empty one stays.
- An older app installed again finds none and shows no section.

## Tests

- The shared fixture `search_typing.json`: `beforeTypingNothing` replaces the case of the two lists; the cases of clearing and of greyed
  recents go, with the `recents`, `recall` and `canClear` of the format.
- Android: `SearchLayoutTest` (the stored searches erased), `TypingModelTest`, `SearchTypingFixtureTest`, `SearchSessionTest`,
  `SearchTypingFlowTest`, `TypingPanelTest`; the `typing-empty*` pictures are drawn again.
- iOS: `TypingTests`, `TypingModelTests`, `SearchTypingFlowTests`, `OldSearchRecentsTests`; the screen test
  `testTheEmptyFieldListsNothing`.
- `search_recently_opened` leaves the ten overlay files that had it. `recent` and `clear` are upstream's strings, and still used.
