# No row of `@ # / >` in the native apps' searches

**Scope:** `gallery-ios/`, `gallery-android/`. No server, string, fixture or user docs change · **Discussion:** #1424

## Problem

While typing a search of photos, a row offers "@ People · # Tags · / Albums · > Actions". It takes a line of a small screen, its
names are cut on iPhone, and it says with symbols what the quick filters and the Filters page say with buttons. On iOS the searches of
the Albums and Spaces lists have the same row with "@ People" alone.

## Behaviour

- A search of photos has no such row, in either app.
- `@`, `#`, `/` and `>` typed by hand work as before, and the user docs still describe them.
- The lists' searches on iOS lose their "@ People" too, so no field has a row over the keyboard; `PrefixRow` is gone. `@` typed in
  Albums or Spaces still offers the owners or members. Android's lists never had a button for it.
- Android: the row was the only content of the panel when there was nothing to list. With nothing to list there is now no card. The
  albums and spaces typing moves to are still followed while typing is open, card or not. iOS already hid its empty panel.

## What is lost

- People and tags have a filter each. `/` (search inside an album or a space) and `>` (actions) have no button in the Library any more:
  they are found by typing a name, or in the docs. In the lists, `@` has no button either, as on Android. In an album or a space the scope control still opens `/`.
- The keyboard keeps `@ # / >` behind "123", which is why the row was made.

## Tests

- Android: `TypingPanelTest` (no row, prefixes typed, no empty card, the lists followed); the `typing-*` pictures are drawn again.
- iOS: the screen tests `TypingTests`, `SearchScopeTests` and `ScrollTests` type the prefix. `TypingTests` and
  `ListSearchTests.testAlbumsOwnerToken` check there is no row.
