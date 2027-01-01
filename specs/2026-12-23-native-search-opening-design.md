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
   - A toggle (Favorites) flips and the keyboard stays. A picker or the Filters page puts the keyboard away while it is open.
   - The keyboard comes back once that filter is closed, whether something was picked or it was pulled down, and the field
     rises with it. With the keyboard down before, it stays down. A picker opened from the Filters page closes onto that page, without it.
   - iOS: it stays away too where the search ended or moved to another page meanwhile.
   - With photos selected they stay away, as before.
   - Android: in a window too low for the bar, the field and the keyboard together (a phone lying down), the bar gives way.
3. **An unused search is left in one tap.** Given the keyboard up and nothing asked, typed or selected, then the round button is ✕
   and ends the search. Otherwise it hides the keyboard, as before. Without this, (1) would make leaving take two taps. Back
   (Android) and Return (both) still put the keyboard away and keep the search open.
4. **Scrolling the photos puts the keyboard away.** Given the keyboard up, when a finger scrolls the photos behind it, in All, Months
   or Years, then the keyboard goes at once and the photos scroll on. The filters stay, and what is typed too: a tap on the field goes
   on from there. A tap, a pinch, a long press that selects and a scroll of the app's own (to the top for a new answer) leave the
   keyboard. The list of suggestions scrolls with the keyboard up, as before.
   - Thrown, the photos go on while the keyboard goes, on every page: an album, a space, a person, a place.
   - The iOS lists use `scrollDismissesKeyboard(.interactively)`, where the finger has to reach the keyboard to push it down. The
     photos show only in the upper part of the screen while it is up, so here the start of the scroll is enough.
   - A tap that opens a photo puts it away too, and it stays away once the photo is closed: the reader went on to the photos. A tap
     that selects or zooms in leaves it. On iOS the field and the quick filters go down with it, and the photo opens a moment later
     (0.12 s). On Android it goes while the photo opens; before, it stood on the open photo.
   - On iOS the button that hides the keyboard still takes the text with it, as before. Only scrolling and opening a photo keep it.
5. **The field rises into place.** On Android the field and the quick filters slide up and fade in as search opens, and the lists'
   field does the same. On iOS they fade in at the bottom, and the keyboard lifts them in one piece, the lists' field too:
   they are never above their place. With reduced motion they only fade. A search that moves to another page does not play it again.
   On iOS ✕ takes them down with the keyboard, as it already did on the lists, instead of at once. On Android closing is unchanged.

## A choice this reverses

`2026-10-23-mobile-search-redesign-design.md` says that entering search does not open the keyboard, marked "Builder's call", so that
filters and photos show first. (2) keeps the filters first in reach, which is why (1) and (2) are one change. The photos have less
room until the keyboard goes; Return, scrolling the photos or picking a filter gives it back.

## How

|                | iOS                                                                                                                                                                  | Android                                                                                                                                                                                  |
| -------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Keyboard       | `ShellModel.searchStarted`, called by `startSearch` only where it opens a session; the app sets `isTyping`                                                           | `PageSearch.typing` around the dock's start: `TypingModel.want()` only where a session opened. Asked for on a list's page it would stay set, and the next search of photos would take it |
| Quick filters  | `SearchLayer`, by `TypingModel.isUntouched`                                                                                                                          | `SearchControls`                                                                                                                                                                         |
| After a filter | `SearchSessionModel.filtersOpened` and `filtersClosed`, from the sheet's and the page's `onDismiss`                                                                  | `SearchControls`, from their `onLeave` (below)                                                                                                                                           |
| Scrolling      | `TimelineModel.onDrag`, told by the grid's `scrollViewWillBeginDragging`, by the scroll phase of Months and Years and by the scrubber; `SearchSessionModel.scrolled` | `LocalTimelineDrag`, told by `TimelineLayers`, which watches the finger and takes nothing; `TypingModel.scrolled`                                                                        |
| Round button   | `SearchSessionModel.leavesAtOnce`                                                                                                                                    | `SearchBar`                                                                                                                                                                              |
| Entrance       | `MotionPolicy.searchField`, shared by `SearchOverlay` and `ListSearchLayer`: a fade, the keyboard does the rest                                                      | `Modifier.rising()`, shared with `ListSearchBar`                                                                                                                                         |

On Android:

- `SearchControls` remembers that typing was open when a filter was opened, and asks for the focus and the keyboard again as soon as the
  last one starts to leave (`onLeave` of `PullUpSheet` and of the Filters page), not once it has gone: the wait was felt on a phone. The
  field always stands on the keyboard: it goes down with it behind the filter, and comes up with it.
- A grid whose room changes is laid out anew and stops. A person's page counted the keyboard in the room below its photos
  (`WindowInsets.safeDrawing` has it), so a keyboard that went stopped them after a row or two. Albums and spaces took the dock's
  room, except where there is no dock (a tablet, a phone lying down), and so did places. All of them now leave the keyboard out.
- `PhotoPutsKeyboardAway` follows the viewer's open photo, whichever page or card it was opened from, and closes typing as a scroll does.

## Tests

- Android: `TimelineLayersTest` (which touches count as a scroll), `TypingPanelTest`, `PersonScreenTest`, `CoverPagesTest` and
  `PlacesScreenTest` (the room below the photos while the keyboard goes), `SearchOpeningTest` (frame by frame), `PageSearchTest`, `SearchTypingFlowTest`, and the
  `typing-empty*` pictures drawn again.
- iOS: `ShellSearchTests` and `TypingModelTests` (run on pull requests); `SearchGridTests` of the bench; `TypingTests`, `SearchTests`, `ScrollTests`, `SearchScopeTests` and
  `KeyboardTests` of the screen tests (Mac only).

## Benchmarks

"search open" still opens without the keyboard in both benches, so its numbers compare with earlier ones; the keyboard has its own
scene on Android. Android's "search keyboard" scene now hides the keyboard through typing's own way out, because the button beside an
unused field is ✕. No benchmark was run for this change.

## Not covered

- The feel on a device, the keyboard and the entrance together, and a small phone at the largest text: the owner's approval is pending.
- The empty field's sections are a separate change. The `@ # / >` row is already gone (`2026-12-23-native-search-shortcut-row-design.md`).
