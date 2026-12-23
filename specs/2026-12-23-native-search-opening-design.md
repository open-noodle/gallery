# Opening search in the native apps

**Status:** implemented on both; not yet tried on a real device · **Scope:** `gallery-ios/`, `gallery-android/`,
the user docs. No server, string or fixture change · **Discussion:** #1424

## Problem

Tapping Search on a page of photos opens the field without the keyboard, so typing takes a second tap. Tapping the field then
hides the quick filters, so words and filters cannot be reached together. On iOS the field appears with no transition: its
transition sits inside a view that is itself inserted without an animation, so it never plays. On Android the tab bar slides
away while the field is simply there.

The lists (Albums, Spaces, People, Places) already open the keyboard at once in both apps.

## Behaviour

1. **The keyboard opens with the search.** Given a page of photos (the Library, an album, a space, a person, a place, Favorites and the
   other lists of photos), when Search is tapped in the bar, then the field has the focus. It does not open when the search has results
   to show first: similar photos, a tag, a search that moves to another page, or one restored after the app ended.
2. **The quick filters stay until something is typed.** Given the keyboard up and an empty field, then they stand between the
   panel and the field. Text typed, the suggestions take their place; the text deleted, they come back.
   - A toggle (Favorites) flips and the keyboard stays. A picker or the Filters page puts the keyboard away first.
   - With photos selected they stay away, as before.
   - Android: in a window too low for the bar, the field and the keyboard together (a phone lying down), the bar gives way.
3. **An unused search is left in one tap.** Given the keyboard up and nothing asked, typed or selected, then the round button is ✕
   and ends the search. Otherwise it hides the keyboard, as before. Without this, (1) would make leaving take two taps. Back
   (Android) and Return (both) still put the keyboard away and keep the search open.
4. **The field rises into place.** The field and the quick filters slide up and fade in as search opens. With reduced motion they
   only fade. A search that moves to another page does not play it again. Closing is unchanged. On Android the lists' field does the
   same; on iOS it already did.

## A choice this reverses

`2026-10-23-mobile-search-redesign-design.md` says that entering search does not open the keyboard, marked "Builder's call", so that
filters and photos show first. (2) keeps the filters first in reach, which is why (1) and (2) are one change. The photos have less
room until the keyboard goes; Return, a swipe of the system's or picking a filter gives it back.

## How

|               | iOS                                                                                                        | Android                                                                                                                                                                                  |
| ------------- | ---------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Keyboard      | `ShellModel.searchStarted`, called by `startSearch` only where it opens a session; the app sets `isTyping` | `PageSearch.typing` around the dock's start: `TypingModel.want()` only where a session opened. Asked for on a list's page it would stay set, and the next search of photos would take it |
| Quick filters | `SearchLayer`, by `TypingModel.isUntouched`                                                                | `SearchControls`                                                                                                                                                                         |
| Round button  | `SearchSessionModel.leavesAtOnce`                                                                          | `SearchBar`                                                                                                                                                                              |
| Entrance      | the transition moves to `SearchOverlay`, animated on the session being there                               | `Modifier.rising()`, shared with `ListSearchBar`                                                                                                                                         |

## Tests

- Android: `TypingPanelTest`, `SearchOpeningTest` (frame by frame), `PageSearchTest`, `SearchTypingFlowTest`, and the
  `typing-empty*` pictures drawn again.
- iOS: `ShellSearchTests` (run on pull requests); `TypingTests`, `SearchTests`, `ScrollTests`, `SearchScopeTests` and
  `KeyboardTests` of the screen tests (Mac only).

## Benchmarks

"search open" still opens without the keyboard in both benches, so its numbers compare with earlier ones; the keyboard has its own
scene on Android. Android's "search keyboard" scene now hides the keyboard through typing's own way out, because the button beside an
unused field is ✕. No benchmark was run for this change.

## Not covered

- The feel on a device, the keyboard and the entrance together, and a small phone at the largest text: the owner's approval is pending.
- The empty field's sections are a separate change. The `@ # / >` row is already gone (`2026-12-23-native-search-shortcut-row-design.md`).
