# Native Android search: the iOS search system, drawn with Android's parts

**Date:** 2026-12-05
**Status:** Draft for the owner's review. Reviewed against the mockup, the code and the iOS build's progress (2026-12-05). The owner decided O1–O4 (section 2). Brought level with the finished iOS build on 2026-12-06 (sections 4.7 and 11).
**Area:** native Android app (`gallery-android/`). No server work.
**Follows:** the iOS search design, `specs/2026-12-05-ios-search-design.md` on `feat/native-ios`, cited here as "iOS 6.4" and so on, and the iOS build of it. As of 2026-12-06 both are uncommitted in the `native-ios-prototype` worktree. Every slice is built there. Where the iOS build and its spec differ, section 11 says which one Android follows.
**Interactive mockup:** [`mockups/2026-12-05-android-search-design.html`](./mockups/2026-12-05-android-search-design.html). It is drawn at **1 px = 1 dp on a 360 × 800 dp phone**, in light and dark, and every phone can be clicked. **What gets built must look like the mockup.** Section 10 maps each part of this spec to the phone and code that show it, lists what the mockup does not show, and gives the values to match. Where this text and the mockup disagree, this text wins; section 10.3 lists the known differences.
**Keeps:**
- [`2026-12-01-native-android-app-design.md`](./2026-12-01-native-android-app-design.md):
  - 4.8: state survives process death, and predictive back works on every layer;
  - the motion tokens and catalogue (section 6);
  - appendix A rows 12 and 21.
- [`2026-12-03-android-design-language-design.md`](./2026-12-03-android-design-language-design.md): all of it.
- [`2026-12-04-android-follows-ios-design.md`](./2026-12-04-android-follows-ios-design.md): Android follows the iOS app in behaviour and layout, with Android's own components and Material icons.

**Replaces** the screens of slice 21 as built, a Flutter-like search page with its own grid. What search *does* is still [`2026-10-23-mobile-search-redesign-design.md`](./2026-10-23-mobile-search-redesign-design.md).

## 1. What this is

On 2026-12-05 the owner settled iOS search over three rounds of mockups. It has four parts:
- **Search where you are:** tapping Search filters the page you are on.
- **Quick filters:** up to five icons above the field, each opening a picker that slides up from the bottom.
- **A Filters page of widgets:** each filter is a widget you can resize, reorder or hide, like the home screen.
- **⌘K-style typing:** recents, fuzzy matches, the `@ # / >` prefixes, and actions on the selection.

The owner asked for Android designs that follow the exact same system. This document does not restate it. **The iOS document is the specification for Android too:** every goal, anti-goal, rule, number, catalogue entry, decision (S1–S12) and test it lists applies to Android. This document adds:
- what is in Android's way (section 3);
- the Android part that stands in for each iOS part (section 4);
- what only Android has (section 5);
- where the code goes and how it is tested (section 6), including the numbers the iOS text leaves to its mockup (6.1);
- every surface of the Android app and what Search does on it (4.7);
- compatibility (section 7) and slices, with what iOS learned building them (section 8);
- the mockup map (section 10);
- what the finished iOS build settled that its text does not say, or says differently (section 11).

Where this document is silent, read the iOS one and translate its parts with section 4. Where the two disagree on Android, this one wins.

## 2. Decisions and calls

**Owner, 2026-12-05:**

| # | Question | Decision |
| --- | --- | --- |
| O1 | Where does the count sit while searching? | In the shared `Header`'s title slot, not a floating pill (as iOS built it) |
| O2 | The Filters page's header | The standard `LargePage`, as every page |
| O3 | A picker at half height covers the quick bar | It covers it. The sheet closes by dragging down or by Back; switching filters is close, then tap |
| O4 | Fuzzy ranking, decided once for both apps | The iOS text's order: words matched by prefix, then exactness, then count (6.1) |

**Calls**, each swapping an iOS idiom for Android's and open to change:

| # | iOS | Android | Why |
| --- | --- | --- | --- |
| A1 | Widgets jiggle in edit mode | No jiggle. Every widget is drawn with a 1 dp `outlineVariant` frame at 97 % size, with its − and resize badges | Android's home screen doesn't jiggle. It shows the widget's frame and its handles |
| A2 | The lifted widget tilts −1.5° | It grows 1.05× with an 8 dp shadow on its own surface, and no tilt | The same reason as A1 |
| A3 | Pickers have a ✓ | No ✓. Clear is a text button at the end of the header (O3 for closing) | The design language's `Sheet` has no confirm button, and choices apply at once |
| A4 | The prefix row sits on the keyboard (`inputAccessoryView`) | A row of suggestion chips along the bottom of the typing panel, just above the field | An app can't add a row to an Android keyboard |
| A5 | "Nothing matches" offers up to two actions | `EmptyState` with one `SecondButton`: "Without X · N" for the dropped filter that brings back the most photos, else "Clear filters". As iOS built it, only When and Photo or video know their count without them (11), so the others never offer a "Without" | The design language's `EmptyState` has at most one button. The field's tokens remove the rest |
| A6 | Edits can be undone by shaking (`UndoManager`) | Hide and Reset layout show a `Toast` with Undo. A move or a resize is undone by moving it back | Android has no shake-to-undo. Undo in a toast is the design language's form |
| A7 | The − badges are grey | The − badges are red (`error`) | That is how `BarScreen`, the Android navigation-bar settings page, draws the same − |
| A8 | Rows of the 4-column grid are 57 pt high with 9 pt gaps | Rows are 64 dp high with 8 dp gaps | Android's 8 dp grid |
| A9 | `searchLayout`'s stored ids and size names | iOS's, as built: ids `people when places favorites mediaType archived rating tags camera text albums untagged`, sizes `tile strip small row medium large`, and iOS's JSON text (11.2) | The iOS build fixed them. The mockup's `media`, `archive` and `c w s f m l` are not stored names |
| A10 | Recents live in `ServerCache` under `search/recents`, per account | Recents live in `AppSettings.search.recent`, per user, where Android keeps them today, in iOS's shape: searches and opened scopes (4.4, 11.2) | They are per user there already, and Android has no `ServerCache` |
| A11 | Opening search shows the search's answer to nothing at once: in the Library, the server's photos only | While the session asks nothing beyond what the page fixes (no filter, no text or reference photo, the newest first), the page keeps its own timeline and its own count ("126 photos" in the Library, the device's photos with the server's), its grid where it stands and its thumbnails as loaded: no search source is swapped in, and the search's answer to nothing never shows. The first filter, query or sort swaps the search's results in once they answer; clearing everything gives the page's photos back where they stood. A selection that never met results stays when the search ends (4.5, 21i's rule, now for every selection) | Opening search must not filter: photos that are only on the device vanished and every thumbnail reloaded (controller's call on the owner's report, 2026-12-06) |

## 3. What exists on Android and what is in the way

The pure search core is in `core/rest/.../search/`:
- `SearchState`, which is already JSON-serialisable;
- `SearchScope`, with every scope of the iOS table in 6.2;
- `SearchParams`, `SearchOptions`, `SearchServer` (capabilities) and `SuggestionMatcher`.

It passes the 552 recorded contracts. `feature/search` draws slice 21 as built.

| # | In the way | How this design handles it |
| --- | --- | --- |
| D1 | Search is a page of its own laid over the page it searches, with its own grid fed by `ResultsIndex` (`SearchScreen.kt:120-125`, `app/Search.kt:104`) | The session feeds the current page's `TimelineView`. `ResultsIndex` becomes the search `TimelineSource`, the "paged server search" kind of the Android spec's 4.2. Remote rows already exist: the viewer fetches what isn't synced (appendix A row 21). So iOS's riskiest slice, 21a, is mostly done on Android (8) |
| D2 | Search is the dock's fixed last item and opens that page. While searching, a phone's dock folds into its one circle, and a tablet's steady bar keeps Search as one of its places (`Dock.kt:87-96`) | Search becomes a button that starts the session on the current page (4.1). The dock leaves entirely for the field and the quick bar on every window: phones, and tablets' steady bar too (the owner, 2026-12-06: the field drew over the steady bar). The field's ✕ and Back end the session |
| D3 | Album, space and space-album pages draw Years, Months and All in their own `PageDock` (follows-iOS 8) | While searching, that choice moves into the count's menu, as on iOS (S12) |
| D4 | `Sheet` is modal, and the guard test refuses `ModalBottomSheet(` outside `ui/design` unless a `// design:` comment waives it, as today's search sheet does (`feature/search/Sheets.kt:110-111`; `DesignGuardTest.kt:87-90`) | Pickers need the grid behind them to stay live. A new non-modal **`PullUpSheet`** in `ui/design` has two stops, half and full, and joins the design language's modals. The waiver in `Sheets.kt` goes with the old sheet, and no new one is added |
| D5 | The back order is zoom → details → viewer → selection → search → tab → leave | It grows with search's own layers (5.1). As on iOS, Back on a page search opened pops that page, and the search goes with it (from 21h) |
| D6 | Soft keyboards don't reliably report Backspace in an empty field | The field notices a deletion at its start, so Backspace in empty text can remove the last token with any keyboard (5.2) |
| D7 | A Material `Badge` is red by default | The Filters badge is `primary` on `onPrimary`. Red stays for removal (design language) |
| D8 | The face (`feature/people/Faces.kt:84`, public but out of other features' reach), the album row (private, `collections/albums/AlbumsTab.kt:401`), the skeleton (twice: `collections/Parts.kt:226`, `sharing/Parts.kt:136`), the tag chip and star row (`feature/viewer/PhotoDetails.kt:388`, `:416`). No feature depends on another | They move to `ui/design` and are used from there, never copied (iOS 6.12) |
| D9 | `SuggestionMatcher` (`core/rest/.../search/Suggestions.kt:47`) ranks by prefix, then word prefix, then a match inside a word, then count (`:148-162`) | It is replaced by the fuzzy matcher (iOS 6.7, 6.1 here), shared with iOS through fixtures (6). Its `@`/`#` scoping and month and decade rules stay, with iOS's limits (6.1) |
| D10 | `AppSettings.search: SearchSettings` (`core/api/AppSettings.kt:35`, `:153-176`) already holds Flutter's Manage sections (`folded`, `hidden`), the people and places sorts as two booleans (`peopleByName`, `placesByName`), `peopleType`, `pane`, and `recent`: texts only, at most 8, per user | `searchLayout` goes in `SearchSettings`. The old `hidden` maps into its `hidden` once; `folded` and `pane` are dropped (the pane goes, 4.3). The sorts and `peopleType` stay as they are (iOS stores the same choices as `count`/`name` and `all`/`people`/`pets`). `recent` becomes 4.4's format |
| D11 | Of 4.6's symbols, `ui/design/components/Icons.kt` has `Person`, `Search`, `Close`, `Check`, `Spaces`, `Back` (`ArrowBack`), `Camera` (`:131`), `Slideshow` and `PhotoLibrary`. Others are feature-private copies or missing. Today's filter button is `Icons.Tune` (`Icons.kt:65`, used at `feature/search/Head.kt:242`) | The missing search symbols are added to `Icons.kt`, and the feature copies move there (6) |
| D12 | Album, space, space-album, person and place pages each have their own search button (`AlbumPage.kt:156`, `SpacePage.kt:136`, `SpaceAlbumPage.kt:93`, `PersonPage.kt:122`, `PlaceScreen.kt:60`), which pushes a search page. The list pages (Favorites, Videos, Recently added, Recently taken, Archive: `feature/library/ListPage.kt:125`) have no search, though their scopes exist (`SearchScope.kt:85-115`) | The dock's Search starts the session on each of them (4.7). The album, space, space-album and place buttons go. The person page keeps its button, which searches the Library with that person (iOS 6.11) |
| D13 | Albums, Spaces, People and Places filter with a field at the top of the page (`AlbumsTab.kt:263`, `SpacesTab.kt:262`, `PeoplePage.kt:150`, `PlacesScreen.kt:85`), matching by substring (`AlbumLists.kt:28`, `:63`; `namedLike`; `Places.kt:21` `placesLike`) | The top fields go. List search uses the bottom field and the fuzzy matcher (4.7, 11.3) |
| D14 | The entry points of iOS 6.11 are missing: Similar photos falls through to `else` (`app/Viewer.kt:310`), tag chips can't be tapped (`PhotoDetails.kt:420-426`), and "Show that day" (`app/Search.kt:132` `searchDay`) is only called from a test | They are built in 21i (4.5) |

## 4. Each iOS part and its Android part

### 4.1 Shell, field and bar (iOS 6.1–6.4)

| iOS | Android |
| --- | --- |
| The Search tab acts as a button (C1, C2) | The dock's Search item is a button. `navigate { search(...) }` gives way to starting a session (D2). Android draws its own dock, so C2 doesn't arise |
| The tab bar hides, and the field and quick bar rise | The dock leaves on `Spring.Dock`, on phones and tablets alike (D2), and the field and bar rise on `ChromeIn`. The quick icons follow 35 ms apart (the catalogue's "Search" row) |
| Bottom placement: `SelectionBar`'s 20 pt insets and maximum width | `SelectionBar`'s: 16 dp sides and at most 480 dp wide (`feature/actions/SelectionBar.kt:141`), above the navigation-bar inset |
| The system field (`.searchable` / `UISearchTextField`) | A Material 3 search bar input, 56 dp: a pill with a leading `Search` icon, the placeholder in `onSurfaceVariant`, a trailing clear ✕ once text is typed, and `ImeAction.Search`. It holds the scope pill, the filter tokens and the text in one row that scrolls sideways when full. It is our own control, so the tokens need no workaround (iOS C9) |
| The round ✕ (`SelectionHeader`'s 44 pt glass circle) | `RoundButton` with `Close`, on a filled 56 dp circle the height of the field: the new container form of 6. It becomes `KeyboardHide` while the keyboard is open |
| Glass on the field, ✕, bar, count and panel | No glass and no blur. The field, the ✕, the quick bar and the typing panel are solid `surfaceContainerHigh` with the dock's surface: 9 dp shadow and a 1 dp `outlineVariant` ring at α 0.35 (`Dock.kt:231-251`). Nothing changes under any accessibility setting |
| Scope control: `.button(.secondary, small: true)` | A small tonal pill (`secondaryContainer`) with the album or space icon, the name and `ArrowDropDown`. It is a new `small` form of `SecondButton` in `ui/design` |
| Filter tokens | Material input chips, 32 dp: `shapes.small`, the filter's leading icon, the name, a trailing close. A tap selects one; its close or a second tap removes it |
| Placeholder | The same strings: "Search in Library", "Search here", "Search spaces". With photos selected: "Search or act on 12" |
| The count capsule as a `Menu` in place of the rolling title (O1) | The count stands in the shared `Header`'s title slot (`feature/shell/Header.kt:231`, title text `:251-273`; the title is `headlineLarge` today, and the count is drawn smaller): `titleLarge` bold, tabular digits, `ArrowDropDown`. It sits on the see-through band whenever photos are under it (follows-iOS 3), and on the page colour when there are none. Its text follows iOS 21b: "Searching…" while busy, "412 photos" in the Library or with nothing set (with nothing set, the page's own count: A11), "38 matches" on a page with a filter, "{count} · Months" outside All (`search_count_grouping`). While photos are selected the slot reads "12 selected", as everywhere. Its menu is a Material `DropdownMenu` with two radio sections, **Show** (`search_show`: Years, Months, All) and **Sort**. On album and space pages, the count is the collapsed top bar's title line and the cover's count line. Changed (the owner, 2026-12-06): a failed answer reads "Couldn't search" (`search_mode_failed`) here and in a picker's subtitle, and the Filters page's button reads Show and closes, never "Searching…"; and while an album or a space is searched, its cover, the words on it and the albums row under it give way (`PhotosPage`, while the page's title holds the count), so the results start under the bar and the count is said once. iOS keeps the cover while searching |
| The Filters button: `line.3.horizontal.decrease`, `.circle.fill` and an accent badge | `FilterList`. While filters outside the bar are active, it becomes a tonal circle (`secondaryContainer`) with a `primary` badge counting them (D7). Tonal rather than filled, so the badge stays visible. The badge counts active widgets not in the bar, leaving out the text query and the page's fixed filters; TalkBack reads "Active: N" (`active_count`) |
| A quick filter's active state | A filled `primary` circle with an `onPrimary` icon. People shows the first chosen face, ringed in `primary`, with a count badge from two people |
| Busy and failure (iOS 6.3) | The grid keeps the previous answer dimmed to 0.45 and the count reads "Searching…". A failure is a `Notice` with a `SecondButton` Retry |
| VoiceOver reads "People, Anna and Ben" | TalkBack reads the same: `contentDescription` is the name, and `stateDescription` is the value |
| Long-press a quick icon to edit | After the system long-press timeout, with `Haptic.LongPress`, it opens the Filters page in edit mode, and the press doesn't also tap. TalkBack has it as the custom action "Edit filters" (`search_edit_filters`) |
| Which icons the bar shows | At most 5, defaults People, When, Places. A stored icon hidden on this page (fixed by the scope, unsupported, or empty for the whole scope) is skipped and doesn't count towards the five. A toggle icon flips at once; any other opens its picker. The bar hides while typing and while selecting |
| Keyboard on opening | The keyboard does not open when search opens. It opens when the field is tapped, and at once from the selection bar's Search item and in list search |

### 4.2 Pickers (iOS 6.5)

| iOS | Android |
| --- | --- |
| The system sheet: medium and large detents, background interaction up to medium | `PullUpSheet` (D4): a standard, non-modal bottom sheet with two stops, half and full, `surfaceContainerLow`, `shapes.large` top corners. It covers the quick bar (O3); the grid above it stays visible, scrollable and tappable. It follows the finger 1:1 and supports predictive back. It is 640 dp at most, centred on wide windows |
| Header: navigation title and subtitle, ✓ trailing, Clear leading | The `Sheet` header: a drag handle, the name in `titleLarge` with the total as a `bodyMedium` line under it, and **Clear** (`QuietButton`) at the end while the filter is set. No ✓ (A3). It closes by dragging down or by Back (O3) |
| The searchable field in the navigation bar drawer | A search field pinned under the header, staying while the list scrolls, for the descriptor's `searchable` lists. Focusing it takes the sheet to its full stop, so the list stays above the keyboard |
| `ContentUnavailableView.search` | `EmptyState` with the search icon and "No results for “…”". Chosen values stay chosen while hidden |
| Chosen rows: an accent checkmark; secondary counts | Value rows with no leading icon: the name in `bodyLarge`, the count in `onSurfaceVariant`, `Check` in `primary` at the end. They are `ActionRow` with its icon made optional |
| Faces (`FaceView`), the Recent row (`PeopleShelf`) | The People page's face, moved to `ui/design` (D8), and `PeopleShelf`'s row. Four columns, with chosen faces ringed and ticked |
| When's quick ranges as a segmented picker | `SingleChoiceSegmentedButtonRow` without the selected ✓ (`icon = {}`): Today, This week, This month, This year. Months are a 12-cell grid on `surfaceContainerHigh`, `shapes.small`, `primary` when chosen, greyed when they would leave nothing |
| The custom date range at the large detent | Material's `DateRangePicker` inline in the sheet at its full stop, not in a dialog: the design language keeps dialogs for confirming |
| Text: three inputs | Three fields in the sheet (in the photo, file name, description); file name and description are disabled during a text search |
| `Skeleton` while loading | The shared skeleton, moved to `ui/design`. Never a spinner |
| The sheet's sort menu (People, Places) | A `DropdownMenu` from a sort `RoundButton` in the header: by count (the server's order) or by name (folded, unnamed last). While a name is typed, the fuzzy order wins over the chosen sort |
| What iOS's pickers do, as built (11.1) | The same here. Pickers send no request; they read the loaded options. A row whose count is 0 and that isn't chosen is greyed and can't be tapped. Generic lists are a tree when nothing is typed (cities under countries, models under makes, indented) and fuzzy-ranked on "parent + name" when typed. People: the All / People / Pets segment only when the server tells pets apart and a pet exists (or the segment isn't All); a Recent row of the 7 most recently updated people the filters leave, hidden while typing; the page's fixed person first and not tappable; "pick more than one" hint from two chosen. Places: typing opens a country at its matching cities ("kyto" opens Japan at Kyoto); tapping the chosen place again clears it. When: one period at a time, tapping the chosen one clears it; This week starts on the locale's first weekday; when the date range's ends cross, the other end moves along. Rating always lists 1–5, and tapping the current minimum clears it. Tags: an "any of these" hint while browsing, "all of these" with a text query |

### 4.3 The Filters page (iOS 6.6)

| iOS | Android |
| --- | --- |
| `fullScreenCover`, zooming from the Filters button | A full-screen page in `LargePage` (O2). It grows from the Filters button as a container transform on `Spring.Photo`. Predictive back shrinks it back into the button |
| Clear leading; Edit, then ✓, trailing | `LargePage`'s bar as built (`ui/design/components/Rows.kt:165-223`): back at the start, "Filters" in `headlineMedium` bold, then **Clear** (`QuietButton`, while filters are set) and an `Edit` `RoundButton` at the end, which becomes `Check` tinted `primary` in edit mode |
| Show N photos as a floating `.button(.main)` | `MainButton` ("Show 412 photos"), full width at the bottom, 24 dp sides, above the navigation-bar inset, over a short fade of the page colour. It is hidden in edit mode |
| Widgets: `.background.secondary`, `Corner.large`; 57 pt rows, 9 pt gaps | Cards on `surfaceContainer` with `shapes.medium` (16 dp), the design language's card. Rows are 64 dp with 8 dp gaps (A8). Active widgets fill with `primary`, their content in `onPrimary` |
| Value chips (the tag chip), stars (the details star row) | The viewer details' tag chip and star row, moved to `ui/design` (D8) |
| What a widget shows at each size, as iOS built it | Tile: the icon and short name, or the first value and "+N". Strip: a toggle shows a switch and the count; a list shows up to 3 chips; Text shows its value. Small: 4 values in one column. Medium: 6 in two columns. Large: 12 in two columns and "View all". Row: a single choice of at most 3 options shows segments with "All" first, else up to 20 chips scrolling sideways. Chosen values that would be cut take the first places. Custom: People Small 4 faces without names, Medium 5 with names, Large 12 in four columns; When year bars, oldest at the start, 8 in Small and 14 otherwise, and Large adds the chosen or latest year's months in 6 columns; Places Small 3 countries, Medium 6 places by count, Large 9 with cities and "View all"; Rating's row is a star row; Text's row is one field with a menu to switch between in the photo, file name and description. A tap off the values opens the picker (or flips a toggle); values apply at once; nothing reacts in edit mode |
| Long-press: the system context menu | After the system long-press timeout: a `DropdownMenu` anchored to the widget, below it or above when there is no room. Rows: Edit filters (`Edit`); Size (`AspectRatio`), expanding in place into radio rows of the offered sizes ("Small · 2×2"); Add to search bar or Remove from search bar, Add greyed while the bar is full; Hide (`VisibilityOff`). Dragging before lifting the finger closes the menu and lifts the widget into edit mode, as Android's launcher does |
| Jiggle, ±1.1° | None (A1) |
| − at the top start (grey); the accent resize handle at the bottom end | `RemoveCircle` in `error` (A7) at the top start. A `primary` handle at the bottom end. Both draw at 22 dp and take touches in 48 dp, and where they overlap the handle wins |
| Lift: hold 0.15 s, 1.06×, −1.5° | In edit mode, a 150 ms hold with 10 dp slop lifts it: 1.05×, 8 dp shadow on its own surface, no tilt (A2). An active widget keeps its fill |
| The dashed gap | A dashed `outline` frame in `shapes.medium` |
| The gap rule, autoscroll, the packer, the resize distance, the 0.45 bias, the right-edge rule | Unchanged, in dp, with the details of 6.1. These are the same pure functions with the same fixtures (6) |
| `snappy` reflow and fly-in | `Spring.Snappy` |
| The size label in Cleanup's hint capsule | Cleanup's hint pill (`SessionPage.kt:407`: `inverseSurface`, `CircleShape`), near the bottom |
| Haptics: `.dragStart`, `.fastTick`, `.end`, `.reject`, `.confirm` | `Haptic.DragStart`, `FastTick`, `End`, `Reject`, `Confirm` (`ui/motion`) |
| The quick-filter row, the + list, Hidden, the five-limit footer: `BarScreen`'s rows | **The quick row:** a `surfaceContainer` card in `shapes.medium` holding the fixed `FilterList` at half alpha, then the bar's icons as 36 dp circles on `surfaceContainerHigh`, 4 dp apart, each with a 20 dp red −. **The rest is `BarScreen`'s** (`feature/settings/BarScreen.kt:258-278`): `Group`s under `GroupHeading`s ("Quick filters", "Widgets", "Hidden"), rows with a leading `AddCircle` (`primary`, `outline` when full), the icon and the name. "Add a quick filter" is a row under the quick row, because five icons and a + don't fit in one row on a 360 dp phone. The "full" footer turns red and is announced (polite live region) when an add is refused |
| Reset with `.confirmationDialog` | A "Reset layout…" row, red (`danger = true`), last after a divider. It opens `Confirm(danger = true)` with "Reset", followed by a Toast with Undo (A6) |
| Undo by shaking | Toasts (A6) |
| Leaving edit mode: Done, a tap on empty space, or Escape | The same, plus Back; never in the middle of a drag. In edit mode the page can't be dragged closed and Show N is hidden |
| Restore from Hidden | At the widget's default size, at the end. A widget a new version adds to the catalogue is put at the end at its default size, or into Hidden with a "New" badge (`search_edit_new`), as its descriptor says; it never joins the bar |
| Large text: 2 columns at accessibility sizes | 2 columns when `fontScale ≥ 1.5`, with the same mapping |
| iPad: content capped at 430 pt | On windows wider than 600 dp, the content is capped at 480 dp and centred. The pane slice 21 shows beside the photos goes away (D10): one design everywhere |

### 4.4 Typing (iOS 6.7, 6.7.1)

| iOS | Android |
| --- | --- |
| A glass list panel above the field, with no dim | A solid `surfaceContainerHigh` card with `shapes.large` corners, standing on the field. The field stands on the keyboard (`imePadding`). No dim, no scrim |
| Rows: the Library's rows; `AlbumRow` with `PhotoCover` | `LibraryRowItem`, and the collections album row with its cover (D8): albums in `shapes.small`, spaces round. Section headings are `labelMedium` in `primary`; Recent's Clear is a `primary` text action at its heading's end |
| The prefix row in `inputAccessoryView` | Suggestion chips at the bottom of the panel: **@ People · # Tags · / Albums · > Actions** (A4) |
| The hide-keyboard chevron | `KeyboardHide` in the round button. System Back also closes the keyboard first and returns to the bar, with the tokens kept |
| Backspace on empty text removes the last token | The same with any keyboard (D6, 5.2). It never removes the scope or a fixed filter |
| Return applies an exact match, else "looks like"; the row it runs shows a hint | The IME's Search action does the same (6.1's exact-match rule). That row shows a small `KeyboardReturn` hint |
| Top hit card: Search in it (`.main`, small), Add N (`.secondary`, small) | Small `MainButton` and `SecondButton` forms; "+ N" on album rows is the small `SecondButton` too. All tonal or filled, none outlined |
| "Add to album…" and "Create album" as subpanels; `AddToSheet` rows, `NewAlbumSheet`'s field | The rows of Android's add-to picker (`feature/collections/pick/AddToSheet.kt`) and its new-album field, inside the panel, under a "‹ Add N photos to" heading. The album subpanel: empty, it offers "New album…"; typed, it offers "New album “x”" with Return, unless an album has exactly that name, which then comes first and takes Return; targets are fuzzy-ranked. The space subpanel lists spaces you may add to, minus the current one. Create album takes the typed text as the name and lists same-name albums under it ("Already exists"), without refusing. Coming from "New album…" keeps the typed text; going back empties it. Return on Create keeps the keyboard until it is done |
| Toasts: `Toasts`, a bottom capsule clearing the field and bar | `ToastHost` (`shapes.medium`, `inverseSurface`), its bottom inset clearing the field and quick bar while searching, and the panel while typing |
| After an action | On success the panel closes, the text empties, the selection clears, the keyboard goes and a toast says what happened ("Added to X", "Already in X", "Album created", plus "N not read" when some photos are gone); the search stays. On a partial failure everything stays |
| "Add all N to an album…" above 5,000 | `Confirm` first (`search_add_all_ask`). Declining leaves the panel and adds nothing |
| Delete confirmation | `Confirm(danger = true)` |
| Recents per account (`ServerCache`) | In `SearchSettings.recent` (A10, D10), per user: `{"searches":[{"filters":{…},"query":…}],"opened":[<scope>]}`, newest first, at most 10 searches and 8 opened scopes, of which 2 show. A search keeps filters and the query, not the scope or the sort; a "looks like this photo" query is not kept. A search is recorded when the session ends or changes scope, not when a photo is opened or filters change on the same page; a duplicate moves to the top. Opened keeps albums, spaces and space albums. Decoded per item, an unreadable one dropped. Today's text entries decode as query-only searches. Recalling one translates its people to the current scope, with the dropped-people toast |
| When a search is kept as recent | When the session ends or moves to another scope, once; changes on the same page keep nothing. The field's text empties when the search ends (iOS fix, 2026-12-06) |
| The lists typing reads (albums, spaces) | Followed only while the typing panel is open, by one collector at a time, cancelled when it closes. iOS fixed a bug (2026-12-06) where every opening left both lists followed for good, so each later database change re-read every album and space and slowed every page after it. A test opens and closes the panel three times and sees at most one live reader, and none after closing |
| Greyed recents | A recent naming a person, tag, country or city missing from the loaded lists is greyed. A list not loaded yet greys nothing |

### 4.5 Scopes, lists, selection, entry points (iOS 6.8–6.11)

These are unchanged, including the people translation and the dropped-filter notice. The notice is a `Toast`.

On Android:
- **A pushed page** opens with no shared-bounds cover transition, as iOS's push without zoom (C6). Back pops it, and the search follows (D5).
- **The Library jump from another tab** goes to the **Photos tab**, where the Library scope lives (`Tab.Photos`; `Tab.Library` is the shelves page), and keeps the tab left's stack. Android has no per-tab stacks (follows-iOS, Decisions), so the jump keeps the tab's open page in the saved state, and "Back to …" reopens it. The same mechanism serves a page without a scope (4.7, 8 21b).
- **List search** (Albums, Spaces, People, Places) uses the same bottom field, and drives the existing list models' queries in place of each page's own top field (D13). The segmented rows are `SingleChoiceSegmentedButtonRow`, which becomes a dropdown when the text is large. Its rules are 4.7's list table.
- **Selecting** replaces the quick bar with `SelectionBar`; the field stays and reads "Search or act on 12", and the count slot reads "12 selected". Results are selectable on every page. A selection made before search opened keeps the page's photos until a filter or text is set, and survives the end of the search; one made among the results is cleared when the search ends.
- **The selection bar** gets a `Search` item on every page that has a selection bar, as iOS 6.10 says (the iOS build has it only on the Photos tab and in a space album, 11). It starts the search on the page if none is open and opens typing with the selection kept.
- **Entry points** (iOS 6.11, built in 21i, D14), each starting a Library search on the Photos tab at its first page and replacing any open search:
  - the viewer's **Similar photos** (`view_similar_photos`): the query is that photo, Photo or video is Photos, the sort is relevance; the field shows two tokens;
  - a **tag chip** in a photo's details: that tag alone, every other filter dropped;
  - the **person page's Search button** (`PersonPage.kt:122`): the Library with that person, not the person's own page (that is the dock's Search). A space person whose space isn't shown in the timeline can't be searched there: a toast says so and nothing opens;
  - Cleanup's **Show that day** (`searchDay`, `app/Search.kt:132`): the Library with When set to that day. Android only; iOS's Cleanup has no such row.

  Changed (the owner, 2026-12-06): an entry point keeps the stack it left as the search's way back, as the Library jump does (a `SearchStopAt` with the tab's pages, named by the page's scope: the person's for a person's Search). Ending the search, by ✕ or by Back, on the Library's page with no way back in the Photos tab (`Navigation.endSearch`, `SearchAt.returnStop`) shows that tab and its pages again, the page the search started from on top; typing's "Back to …" takes the search there. Before, the Spaces tab's stack was lost: a space person's Search left the user on the Library, Back left the app, and Spaces was back at its list. iOS keeps a stack per tab, so its ✕ stays on the Library. The same holds for the typing `/` Library jump from another tab.

### 4.6 Symbols, type, motion (iOS 6.13, 6.16)

**Symbols.** The Material Symbols are drawn as the app's own path icons in `ui/design/components/Icons.kt` (D11). Each descriptor names one, and the catalogue test checks it against this list:

| Widget or part | Symbol |
| --- | --- |
| People | `Person` |
| Pets | `Pets` |
| When | `CalendarToday` |
| Places | `LocationOn` |
| Tags | `Sell` |
| Untagged | `LabelOff` |
| Camera | `PhotoCamera` |
| Rating | `Star` (outlined and filled) |
| Favorites | `Favorite` (outlined and filled) |
| Archived | `Archive` |
| Photo or video | `Image` / `Videocam` |
| Albums | `PhotoAlbum` |
| Spaces | the app's `Spaces` |
| Text | `DocumentScanner` |
| Filters | `FilterList` |
| Recent | `History` |
| Photos that look like | `Search` |

The chrome also uses `ArrowBack`, `Close`, `Check`, `Edit`, `ArrowDropDown`, `KeyboardHide`, `KeyboardReturn`, `AddCircle`, `RemoveCircle`, `AspectRatio`, `VisibilityOff`, `RestartAlt`, `MoreHoriz`, `ChevronRight`, `SelectAll`, `Slideshow` and `PhotoLibrary`. Not `AutoAwesome`, which the app already uses elsewhere.

**Type:**
- The count: `titleLarge` bold, tabular digits.
- The Filters title: `headlineMedium` bold (`LargePage`).
- Widget names: `labelLarge`.
- Values and counts: `bodySmall` in `onSurfaceVariant`.
- Rows: `bodyLarge`, with the count in `bodyMedium`.
- Sheet titles: `titleLarge`.
- Group headings: `GroupHeading`.
- Prefix chips: `labelLarge`.
- Toasts: as `Toast`.

**Motion,** iOS 6.13 row by row, in the app's tokens (`Spring.*` and `Duration.*`, `ui/motion/Tokens.kt`):

| Moment | Motion |
| --- | --- |
| Search opens | As in 4.1 |
| A quick icon fills, a badge changes | The fill fades on `Duration.Quick`, and the badge pops on `Spring.Bouncy` |
| Sheets | `PullUpSheet` follows the finger 1:1 and settles on `Spring.ChromeIn`; predictive back |
| Filters page | The container transform on `Spring.Photo` |
| Edit mode | `Spring.Snappy` for the gap, the reflow, the fly-in and resizing; the size label fades on `Duration.Quick` |
| Typing | The panel rises on `Spring.ChromeIn`, sections cross-fade on `Duration.Quick`, and a picked suggestion flies into the field |
| Results land | They dim, then `Duration.Wave` (the Android catalogue's search row) |

**Reduced motion** (`MotionPolicy`): movement ends at once, `quick` fades stay, and finger tracking stays.

### 4.7 Every surface, and what Search does there

The dock's Search is one button with three outcomes, decided by the page on top, as the iOS build maps it (`PageSearch`). Every page of the Android app falls in exactly one row below, so every surface is searchable: its own photos, its own list, or the Library. A page the user put in the bar (`Tab.kt:9`, Android only) behaves as the same page pushed.

**1. A search session on the page** (server search, the page's own grid, 21b). Today the dock's Search always searches the Library (`app/Search.kt:99-105`).

| Page | Android today | Scope (`SearchScope.kt`) | Fixed filter | Placeholder |
| --- | --- | --- | --- | --- |
| Photos tab | `PhotosTab.kt:127` | `Photos(libraryView)` | none | "Search in Library" (`search_mode_field_hint_in` + `library`) |
| Album | `AlbumPage.kt:109` | `Album` | Albums | "Search here" (`search_here`) |
| Space | `SpacePage.kt:102` | `Space` (people sent as space-person ids) | none | "Search here" |
| Space album | `SpaceAlbumPage.kt:65` | `SpaceAlbum` | Albums | "Search here" |
| Person | `PersonPage.kt:66` | `PersonalPerson` | the person, first and not removable | "Search {name}'s photos" (`search_mode_field_hint_person`, `_unnamed`) |
| A space's person | `PersonPage.kt:66` (`ofSpace`) | `SpacePerson` | the person | as Person. The iOS build sends this page to the Library; Android follows the iOS spec (11) |
| Place (a city) | `PlaceScreen.kt:42` | `Place` | Places | "Search in {city}" |
| Favorites | `ListPage.kt:125` | `Favorites` | Favorites | `search_mode_field_hint_favorites` |
| Archive | `ListPage.kt:125` | `Archive` | Archived | `_archive` |
| Videos | `ListPage.kt:125` | `Videos` | Photo or video | `_videos` |
| Recently added | `ListPage.kt:125` | `RecentlyAdded` (ordered by upload) | none | `_recently_added` |
| Recently taken | `ListPage.kt:125` | `RecentlyTaken` | none | `_recently_taken` |

With photos selected, every placeholder becomes "Search or act on {count}" (`search_or_act_on`). The scope pill shows only on album, space-album and space pages; it hides its name once a token exists or at `fontScale ≥ 1.5`, and a tap types `/` and opens typing. The memory lane hides while the Photos tab is searched (iOS 6.1).

**2. List search** (a local filter of the list, no quick bar, no typing panel, 21j). The keyboard opens at once and the dock leaves. Matching is the fuzzy matcher's (6.1): an item stays if **one** of its names holds every typed word, and the list keeps its own order. A leading `@` opens a people panel of the list's owners or members, ordered by how many items they're on, then fuzzy; picking one adds a token and clears the `@…` text, and the list is not filtered by the `@` text itself.

| List | Android today | Placeholder | Matched on | `@` tokens | Filter row | Nothing matches |
| --- | --- | --- | --- | --- | --- | --- |
| Albums | `AlbumsTab.kt:105`, field `:263` | `search_albums` | name or description | owners; an album matches **any** chosen owner; an album whose owner isn't synced is left out once a token is set | All · Shared with me · My albums, always shown, applied before the search | `album_search_not_found`, button "All albums" (`all_albums`), which clears the text, the tokens and the filter row, and keeps search open |
| Spaces | `SpacesTab.kt:109`, field `:262` | `spaces_search_hint`; tokens read "with {name}" (`search_with_member`) | name | members other than you; a space must have **every** chosen member | All · My spaces · Shared with me, only while searching, reset by ✕ and by Clear | `spaces_no_match`, button "Clear"; the count line reads "{count} of {total}" (`spaces_page_filtered_count`) |
| People, and a space's People | `PeoplePage.kt:104` (`ofSpace` for a space), field `:150` | `search_people` | name; unnamed people only while nothing is typed | none | All · People · Pets while searching, when the server tells pets apart; **kept** after ✕ | `search_no_people_named` |
| Places | `PlacesScreen.kt:71`, field `:85` | `search_places` | city or country; the country shows under the city while searching | none | none; the map card hides while text is typed | `no_places` |

The list keeps its own sort while searching: what matches stays where it was. Return with `@` and exactly one person offered picks that person and keeps the keyboard; otherwise it closes the keyboard. Backspace in an empty field removes the last token. Opening an item covers the list search, and Back returns to the list still filtered; Search on that item starts a session there, with the list search waiting underneath. The list search ends with ✕, Back on the list, tapping the list's own tab or another tab, the list leaving the stack, or read-only mode. On closing, the list returns to the scroll position it had when search opened. A list search is not kept across process death.

**3. Search goes to the Library** on the Photos tab (iOS 6.2): Search switches to the Photos tab, searches its top page if that page has a scope, otherwise returns it to its first page and searches the Library. The tab left keeps its open page, and "Back to …" in the `/` list reopens it (4.5).

Pages: the Library shelves page (`LibraryPage.kt:107`), the Collections page (`LibraryPage.kt:142`), Map, Memories and the memory player, Folders, Trash, the locked folder, device albums and a device album, a partner's photos, Partners, Shared links, a space's members, album activity, Cleanup (every page), Backup, Settings, and the viewer. Trash is an explicit no-scope, as on iOS.

**4. Pages that keep a field of their own**, as the iOS build keeps its older search bars. The dock isn't shown in modal sheets, so Search can't be reached there.

| Where | Today | Under this design |
| --- | --- | --- |
| A space's albums and folders (`SpaceAlbumsPage.kt:125`, field `:173-175`) | substring | Keeps its field. Search from the dock goes to the Library, as on iOS |
| Add to album or space (`AddToSheet.kt:126`, field `:177-179`) | substring | Keeps its field; matching becomes the fuzzy matcher, as iOS 6.7 says ("and in the album and space pickers"). The iOS build still matches by substring (11) |
| Link albums to a space (`SpaceAlbumsPage.kt:388-393`) | substring | As Add to |
| Pin picker (`PinnedRow.kt:214`), backup album selection, tag editor (`DetailEditors.kt:195-201`), time-zone picker, language list | their own | Unchanged |
| Add photos to an album or space (`AddPhotosPage.kt:83`) | none | A picking flow, not a page of the library: Search isn't offered. Android only |

**Read-only mode** refuses Search with `Haptic.Reject`, and turning it on ends both a session and a list search.

## 5. Only on Android

### 5.1 Back

Predictive back on every layer, previewing what it closes. While searching, Back closes, in order:
1. the keyboard;
2. the context menu or count menu;
3. the sheet;
4. edit mode;
5. the Filters page;
6. the selection;
7. a page search pushed (the page pops and the search follows; from 21h);
8. the search itself, which stays on the page.

The next Back leaves the page. This is the Android spec's 4.8 order with search's layers in its "search" step, and iOS 6.2's table.

On the page where search started, the predictive-back preview shows the search closing, not the page leaving. iOS had to replace its back button there and lost the edge swipe; Android keeps the gesture.

### 5.2 Keyboard and input

The field and panel ride on the keyboard's inset, including its animation (`WindowInsets.ime`). Gesture and three-button navigation both leave the bar above the navigation inset.

For D6, the field holds the text as a `TextFieldState` and notices a deletion where the cursor is at the start. It doesn't rely on `KEYCODE_DEL`, which IMEs may not send for an empty field. This is the builder's choice of mechanism, tested with Gboard and Samsung Keyboard.

A hardware keyboard also gets:
- Escape for Back;
- Enter on a focused widget to open its picker;
- the TalkBack custom actions (5.3).

### 5.3 TalkBack, Switch Access

iOS 6.14's actions become `customActions` on each widget and quick icon: Move earlier, Move later, Move to start, Move to end, Hide. Each move is announced through a polite live region ("People, position 3 of 11").

The resize handle is adjustable (`progressBarRangeInfo` with `setProgress`), stepping through the sizes and announcing "Medium, 4 by 2".

Switch Access reaches the same actions.

### 5.4 Windows and state

- **Phones lying down:** use the rail, which hides while searching. The field and bar keep their 480 dp maximum.
- **Tablets:** the steady bar leaves while a search or a list search is open, as the dock does on phones, and comes back when it ends (D2, the owner, 2026-12-06). The field and bar keep their 480 dp maximum, centred.
- **Restoration:** the session (scope stack, `SearchState`, selection, each page's pre-search anchor) is saved as ids. It survives rotation, resize, fold and process death (Android spec 4.8). It is restored only when its page is again the top page of its tab, at the same depth, and the app isn't read-only; otherwise it is dropped (iOS 21b). A scope this version can't read drops the session; every other key decodes leniently. An open sheet, the Filters page, the keyboard and a list search aren't restored. Restored text comes back as a token, with the field empty.
- **Settings:** `searchLayout` is one more value in `SearchSettings` (D10), per device and per app, in the iOS JSON with A9's names and iOS 6.6's versioning rules. The two apps share the format and the fixtures, not a stored value.
- **Read-only mode:** disables the Search item (appendix A row 12), ends an open search or list search, and stops the warm-up.
- **Dynamic colour:** `primary` comes from the wallpaper where the user chose it. Every active state follows it.

## 6. Where the code goes and how it is tested

- **Pure logic** goes in `core/rest/.../search/`, beside `SearchState`, so it runs as JVM tests: the widget catalogue, the packer and edit operations, `searchLayout`, the fuzzy matcher, the typing list builder and its registries, recents, and the scope stack with people translation.
  - The catalogue is a `SearchWidgetId` enum whose only exhaustive `when` is `descriptor`. Everything else iterates (iOS 6.15). Adding a widget touches the same five things.
  - A reflection test fails for any `SearchFilters` property no descriptor binds.
- **UI** goes in `feature/search`: the session, field, bar, `PullUpSheet` contents, Filters page, typing panel and the search `TimelineSource` (from `ResultsIndex`). `Sheets.kt`'s contents become the pickers' contents.
- **`app/Search.kt`** wires the hooks: page scope, grid and anchor from the shell; opening album and space pages; actions through `feature/actions`; the three new targets (add to a named album or space, create an album with a name); go-to places.
- **`ui/design`** gets:
  - `PullUpSheet`;
  - the small `MainButton` and `SecondButton` forms;
  - `RoundButton`'s container form (a filled circle with the dock's surface, 56 dp beside the field, 48 dp elsewhere);
  - `ActionRow` with an optional icon;
  - the search symbols in `Icons.kt` (D11);
  - the moved face, album row, skeleton, tag chip and star row (D8).

  The design-language guard keeps them there.
- **Shared fixtures with iOS** (Android spec section 8). iOS has built all of this, but tests it with Swift test cases only: there are no search fixtures in either `fixtures/` folder, and iOS's `FixtureCoverageTests` has nothing pending. Android writes the fixtures, **taking every case from the iOS tests**, so both apps start from the same answers:
  - `gallery-android/fixtures/search_layout/`: packer and first-run positions (iOS `SearchLayoutTests:17-20`), packed order, gap, resize, edit operations (`SearchLayoutEditingTests`), `searchLayout` decode and encode, including 11.2's default text;
  - `search_fuzzy/`: folding, matching, ranking and the Return rule (`FuzzyMatchTests`; `ListSearchTests`);
  - `search_typing/`: the typing list (`TypingTests`), typed dates and the widgets' suggestions (`SearchWidgetsTests`);
  - `search_scope/`: the scope stack and people translation (`SearchMovesTests`), recents (`SearchRecentsTests`).

  iOS's `FixtureCoverageTests` fails on any new file under `gallery-android/fixtures/` until iOS lists it. So each fixture lands with a matching `pending` entry on `feat/native-ios`, and iOS swaps its Swift cases for the fixture when it next touches that code. A case either app changes fails the other until both agree. The 552 search contracts in `mobile/test/fixtures/search_contract/` stay the request contract for both; iOS also checks, per widget, that choosing it sends what the recorded walk sent (`SearchWidgetContractTests`), and Android adds the same test.
- **Device tests** (`bench`, the existing `SearchStage`), the same scenarios as iOS 9:
  - every scope page opens and closes with its scroll position kept, and scrolls with a sheet at half height;
  - Filters page picking, drag, resize, hide, restore, Reset, and relaunch;
  - typing with recents, `@`, `/` and back, and an action on a selection;
  - a selection taken into the field;
  - predictive back at each layer, and cancelling it.
- **Pictures** (new in `feature/search`, which has none today; `src/test/pictures` as in `ui/timeline`), light and dark, font 1.0 and 1.5, phone and tablet: the bar idle and active; each picker; the Filters page; edit mode mid-drag and mid-resize; the typing panel. **Each is compared with the matching mockup phone (10.1) before a slice is called done**, using 10.4's values.
- **Catalogue tests**, as iOS's: ids unique and stable; each widget's sizes sorted by area and holding its default; every name key in `i18n/en.json` or `i18n/gallery/en.json`; every symbol in 4.6's list; clearing makes a widget inactive; every `SearchFilters` property bound (the reflection test above); only Photo or video and Rating are adjustable; stock Immich shows exactly Favorites, Photo or video, Archived, Rating, Text and Untagged.
- **Performance:** `SearchStage`'s scenes (search open, search keyboard, search type, plain field type, search results, search fling: `SearchStage.kt:214-291`) moved onto the page's own grid, plus a new drag in edit mode.
- **Owner check:** each slice's screens are checked against the mockup on the A52, and the feel is approved on a device (Android spec 6.10).

### 6.1 Numbers the iOS text leaves to its mockup

As the iOS build settled them, and fixed by the fixtures for both apps (6). Where the earlier draft of this section decided otherwise, the iOS build wins (11).

- **Words.** Remove combining marks (U+0300–U+036F after NFD), map the letters Flutter's `removeDiacritics` table maps (ø, ß, æ, ł and the rest; iOS `plainByLetter`), lowercase, then split on anything that isn't a letter or digit: "#Kyoto-trip 2024!" is `kyoto`, `trip`, `2024`.
- **A typed word matches a name's word**, best first:
  1. whole;
  2. by prefix;
  3. as the ending of a number, for 2 digits or more and shorter than the number ("24" and "024" match 2024; "02" doesn't);
  4. with one edit (a letter missing, extra or wrong, or two neighbours swapped), against the word's prefixes of the typed length and ±1. Only for 3 letters or more, and not for digits only. Below 4 letters the first letter must be right, unless the first two are swapped ("ebn" finds Ben).

  Every typed word must match some word of the name, in any order.
- **Ranking (O4):** first how many typed words match by prefix or whole; then exactness, which counts whole-word matches, plus one when the typed words are exactly the name's words; then the count; then the list's own order. Blank text keeps the list as it is. iOS's cases are the fixture: "anna" over Hanna 20, Annabel 9, Anna 2 gives Anna, Annabel, Hanna; "2024 summer", "sumer 24" and "24" find "Summer 2024"; "kyto" finds Kyoto and "#kyoto-trip"; "x100" finds "Fujifilm X100V"; "pro iphone" finds "Apple iPhone 15 Pro"; "kxotx", "kx", "yo", "jun" (for Untagged), "2022" (for 2023) and "bn" (for Ben) find nothing.
- **Return.** It runs the one row whose name and the text fold to the same words, when there is exactly one such row with an action: a filter suggestion, or an `@`/`#` row. Otherwise it runs "Photos that look like", never with empty text. Under a prefix there is no such row, so only an exact `@` or `#` match runs. The field refuses to submit text starting with `@ # / >`. A new text query sets the sort to relevance.
- **Typing lists**, per iOS's registry (`TypingRegistry.standard`), sources in this order: selection, recent, opened, top hit, filters, search in, scopes, actions, go to, looks like, people, tags, and the album, space and create subpanels. Sections are ordered selection and top hit 0, recent 5, opened 8, filters 10 (and people and tags under their prefix), search in 15, scopes 20, actions 30, go to 40, looks like 90.
  - Before typing: with photos selected, the first 4 selection actions and "More actions" (which types `>`); recent searches; the 2 most recently opened albums or spaces.
  - Typed: the top hit from 3 letters (the best album or space, by score then count; on its own page it reads "Searching here"); the filter suggestions, at most 4; scopes, at most 3 besides the top hit, never the current one; actions from 2 letters, at most 3, matched on their words and English keywords; "Photos that look like" always. Changed (the owner, 2026-12-06): "Photos that look like" only where `/server/features` says `smartSearch`; elsewhere, and before the features are read, the same row reads "File names containing “…”" and sets the Text widget's file name (any text query ends), and Return runs it in place of the look-alike. A look-alike on a server without smart search only failed ("Smart search is not enabled"). iOS still lists the look-alike always; the shared typing fixture's server has smart search.
  - `@` lists People and `#` Tags: everything, unranked, until a name follows, then ranked. Nothing when that widget is hidden here. `/` lists Library (unless you're in it) and "Back to {name}" when there is one, under "Keeping filters", then every scope but the current one. `>` lists every offered action, then Go to.
  - **Filter suggestions**: server lists by fuzzy score; fixed options and toggles by their names, from 3 letters; stars are never typed; Text has none. When: "2020s" or "20s" gives that decade if it has photos; digits give the years they match, newest first; a month name (2 letters or more, in the app's language or English) gives the latest 3 months with photos.
  - **Selection actions**: Add to album, Create album, Add to space (only if some space takes them), then the selection bar's actions with Share first. **Results actions**: Select all N, Add all N to an album…, New album from these N, Slideshow of these. **Go to**: Settings, Trash, Backup, Map, People, Places, Favorites, Archive; going there ends the search. An action that can't run here (offline, nothing to add to) is listed greyed.
  - There is no request per keystroke and no debounce: every list is built from what is loaded.
- **Gap.** A candidate insertion index packs the others with the lifted widget at that index; its distance is from the lifted copy's centre to that packed frame's centre. The gap moves when the new best is at least 16 dp nearer than the current index's and has stayed best for 100 ms.
- **Resize.** The wanted columns and rows are the starting span plus the distance moved over the pitch, measured from the grid's top at the touch so autoscroll doesn't skew them; columns clamp to 1–4 (1–2 at large text) and rows to 1–4. Near the right edge (24 dp), once moved at least half a column, the columns become the full width. The score is the distance, minus 0.45 of a cell for the current size. On a tie, the larger area wins when dx + dy > 0, else the smaller, then the smaller stored area. The next size by area, wrapping, is the handle's tap and TalkBack's step.
- **Autoscroll:** min(600, depth × 10) dp/s, where depth is how far into the 60 dp zone the finger is.
- **Holds:** entering edit mode from a quick icon or a widget uses the system long-press timeout (`ViewConfiguration.getLongPressTimeout`). Lifting inside edit mode is 150 ms with 10 dp slop.
- **Layout edits:** a resize stores only the dragged widget's size; hide keeps its slot in the bar; restore appends at the default size; reset is the defaults followed by any ids this version doesn't know. A change that changes nothing isn't saved; a refused add to a full bar saves nothing.
- **Results** (21a), where iOS's numbers apply to `ResultsIndex`: pages of 100 for smart and metadata searches, read 2 pages ahead of the furthest row reached; at most 3 months in flight; the grid redrawn at most every 120 ms while answers land; a server row's thumbhash taken only up to 100 base64 characters; unsynced results held for the session up to 60,000, oldest dropped first. Options that fail are asked again after 2, 4, 8 and 16 s, then every 30 s.
- **Warm-up:** when the Photos tab first shows: capabilities, then availability and every dimension, once. Warming the same scope again asks nothing. Capabilities are read again each time a search opens.

## 7. Compatibility

As iOS section 8: Gallery with `searchOptions`, older Gallery, stock Immich. Widgets that need what a server lacks are hidden (fail closed). Server capabilities are read when a search opens; a failed read counts as stock Immich. No server change, and no new endpoint or request field: the iOS build uses only the calls `SearchServer` already makes.

As built on iOS:
- **Stock Immich** shows exactly Favorites, Photo or video, Archived, Rating, Text and Untagged, sends only upstream parameters, and asks no options.
- **Older Gallery** (no `searchOptions`) uses the suggestions endpoint, months from the timeline and cities asked per country. Without counts, "nothing matches" offers only "Clear filters".
- **Albums** needs a Gallery server as well as photos both in and out of albums.
- **A widget gated by a server feature:** `SearchCapabilities` gains `features`, the names of the `/server/features` booleans that are true, which a descriptor's `requires` may test. No widget uses it yet; it is how a later widget waits for its server.

## 8. Slices

The same letters as iOS 10.2. iOS has built every slice (uncommitted on `feat/native-ios`, 2026-12-06), so each Android slice ports a finished iOS slice: read its code and tests in `gallery-ios/Sources/CoreModel/Search/`, `Sources/FeatureSearch/` and `App/SearchWiring.swift`, and follow section 11 where they differ from the iOS text.

| # | Android note |
| --- | --- |
| 21a | Mostly built (`ResultsIndex`, remote rows, months). Left: feed the page's own `TimelineView` instead of search's grid, and 6.1's results numbers. Check `ResultsIndex` against iOS 21a's rules: metadata pages are sorted by day, keeping the server's order within a day; a photo named twice shows once; re-reading never shows a shorter list than the last; the page's photos stay until the first answer; a result's day is `localTakenAt` (the wall clock), else `takenAt` in the device's zone, and the upload day for recently added; unsynced rows take the thumbhash average as their colour. Keep `ResultsIndex`'s lazy month stand-ins: Android's way suits large libraries better |
| 21b | The dock's Search button, the session on the current page (4.7, table 1, including the five list pages that have no search today, D12), the count in the header with its menu (O1), busy and failure, predictive back (5.1) and process death (5.4). As on iOS until 21h, a page pushed over the search's page ends the search. Search on a page without a scope goes to the Photos tab (4.7, table 3), and so do the four list pages until 21j. Opening asks nothing, so the page keeps its own photos and count until something is asked (A11, 2026-12-06). The warm-up reads capabilities first, then availability and every dimension in parallel; a failed dimension is marked failed, not hidden |
| 21c | The catalogue in `core/rest`, `SearchSettings` (D10), and the shared fixtures with their iOS `pending` entries (6) |
| 21d | The quick bar, `PullUpSheet` and the pickers, reusing `Sheets.kt`; relevance order (as iOS 21d): results flow as one group with day headings off, Years and Months greyed in the count menu (`search_sorted_by_relevance`), the scrubber reading "N of M" (`search_relevance_position`), and the earlier choice restored when the sort leaves relevance |
| 21e, 21f | The Filters page and edit mode, with A1–A9 and 6.1 |
| 21g | Typing, with the prefix chips (A4), the Backspace rule (D6), the matcher (6.1) and recents (4.4) |
| 21h | Moving the search onto pushed pages, the scope pill and the `/` list, the people translation and its toasts, the Photos-tab jump keeping the other tab's page (4.5) |
| 21i | Typing's actions and subpanels (4.4), including "New album from these N"; selection on every results page; the selection bar's Search item on every page (4.5); the four entry points (D14) |
| 21j | List search on Albums, Spaces, People (and a space's People) and Places (4.7, table 2), and the fuzzy matcher in the add-to and link-albums fields (4.7, table 4) |

Each slice adds strings to `i18n/gallery/en.json` and the nine locales, **reusing the keys and texts iOS added word for word**, so the overlay merges cleanly whichever branch lands first. iOS added these search keys (with the nine locales, uncommitted on `feat/native-ios`): `search_add_all_ask`, `search_add_all_to_album`, `search_add_count`, `search_add_photos_to`, `search_add_to_album`, `search_add_to_space`, `search_album_created`, `search_album_exists`, `search_albums_and_spaces_title`, `search_all_your_photos`, `search_back_to`, `search_count_grouping`, `search_edit_add_to_bar`, `search_edit_filters`, `search_edit_hidden`, `search_edit_hide`, `search_edit_move_to_end`, `search_edit_move_to_start`, `search_edit_new`, `search_edit_position`, `search_edit_quick_full`, `search_edit_quick_title`, `search_edit_remove_from_bar`, `search_edit_reset_layout`, `search_edit_reset_layout_ask`, `search_edit_reset_message`, `search_edit_size_label`, `search_edit_size_value`, `search_edit_widgets`, `search_go_to`, `search_hide_keyboard`, `search_in_it`, `search_keeping_filters`, `search_kind_album`, `search_kind_space`, `search_more_actions`, `search_new_album`, `search_new_album_from`, `search_new_album_named`, `search_not_in_album`, `search_not_in_library`, `search_not_in_space`, `search_not_searched_here`, `search_or_act_on`, `search_recently_opened`, `search_relevance_position`, `search_return_hint`, `search_searching_here`, `search_select_all`, `search_show`, `search_slideshow_of_these`, `search_sorted_by_relevance`, `search_top_hit`, `search_widget_size_tile`, `_strip`, `_small`, `_row`, `_medium`, `_large`, `search_with_member`, `search_with_photos`, `search_without_filter`, `spaces_page_filtered_count`, `my_spaces`. Everything else search shows is an existing key (4.7 and 11.2 name them). Whichever branch lands second drops its copies of the keys the first one added.

## 9. Left to the builder

The same as iOS section 14, plus:
- the Backspace mechanism (5.2);
- `PullUpSheet`'s internals;
- the container transform's implementation;
- exact dp where neither the system nor 10.4 gives one.

## 10. Where it is in the mockup

All references are to [`mockups/2026-12-05-android-search-design.html`](./mockups/2026-12-05-android-search-design.html), by phone id and by JS function or CSS class; search the file for the name.

**How it is drawn.** Every phone is a 360 × 800 dp screen at **1 px = 1 dp**: `.phone` is 376 px wide with an 8 px bezel (`.scr{inset:8px}`). Type is at its Material role sizes. The colours are `ColorPreset.Indigo`, light and dark, so a size, colour or radius measured in the mockup is the value to build.

**How the script works:**
- **The phones.** Each phone is built by `mount(id, mk({…}))` at the end of the script; `mk` holds the starting state.
- **The data.** The widget catalogue is `F` (kind, sizes by area, `def`), with `SPAN`, `SZN`, `DEF_TILES` and `DEF_QUICK`.
- **Back.** Escape stands in for Back on the phone last touched.

The counts and photos are fake. Where this text and the mockup disagree, this text wins; the differences are listed under "Where the mockup differs".

### 10.1 Map

| Spec | Phone · how to get there | Code |
| --- | --- | --- |
| 4.1 count in the `Header`'s title slot, over the see-through band | `#live` | `backdrop`, `capLabel`, `chrome`; `.hband`, `.hdr`, `.htitle`, `.acct` |
| 4.1 count menu: Show (Years / Months / All) and Sort | `#live` → tap the count; `#n2` → tap "38 matches" | `countMenu`, `overview`; `.cmenu`, `.rad`; the `cmenu` click positions it |
| 4.1 "12 selected" in the title slot | `#t3`, `#n1` | `backdrop`, `selTxt` |
| 4.1 field, ✕, quick bar, placeholder | `#live` | `view`, `bar`; `.field`, `.closeb`, `.qbar`, `.qb`, `.qbar .sep`, `.elev` |
| 4.1 active quick icon, People face, count badge | `#s1` → Back; `#live` → person → Anna, Ben → Back | `bar`; `.qb.on`, `.qb .face`, `.qb .n` |
| 4.1 Filters button, tonal with a `primary` badge (D7) | `#s2` → Show N photos (badge 2) | `bar`; `.qb.fb.on` |
| 4.1 toggle quick filter | `#live` → filter icon → pencil → Add a quick filter → Favorites → ✓ → back | `quick` action, `tog` |
| 4.1 long-press an icon → edit mode | `#live` → hold an icon | `pointerdown` (`lp`) |
| 4.1 scope pill, filter tokens | `#n2`; `#t4` | `scopePill`, `toksOf`; `.scope`, `.tok` |
| 4.2 `PullUpSheet`: half and full stops, header, Clear, covering the field and bar, drag | `#s1`; drag the handle or the header up or down | `picker`; `.sheet`, `.grab`, `.sh`, `.clr`; `pointerdown` (`shd`), `end` |
| 4.2 search field pinned under the header | `#s1`; `#live` → pin; scroll the list | `picker` (`pin`); `.spin`, `.srch`; `focusin` takes the sheet to full |
| 4.2 People | `#s1` | `picker` (people branch); `.seg`, `.pgrid`, `.pp`, `.pp.on::after` |
| 4.2 When: ranges, years, months | `#live` → calendar → months | `picker` (when branch); `.ranges`, `.list`, `.li`, `.car`, `.mgrid` |
| 4.2 Places, cities under countries | `#live` → pin; type "lis" | `picker` (places branch); `.li.sub` |
| 4.2 generic picker, fuzzy search in it | `#live` → filter icon → tap the Tags or Camera title; type "kyto", "x100" | `picker` (generic branch); `F.searchable`, `fuzzy` |
| 4.2 rows that would leave nothing, greyed (#910) | `#live` → person → Ella → Back → pin | `picker`; `.li.dim`, `.pp.dim`, `.mgrid .dim` |
| A5 nothing matches | `#live` → person → Ella → Back → pin → South Africa, cities → Cape Town → Back | `view` (`.estate`, `.btn2`) |
| 4.3 Filters page as `LargePage` (back, title in the bar, Clear, Edit) | `#s2` | `center`; `.lpband`, `.lpbar`, `.rb`, `.lt`, `.tbtn`, `.cbody` |
| 4.3 Show N photos and the fade above it | `#s2` | `center`; `.showb`, `.center::after` |
| 4.3 sizes, defaults, first-run layout | `#s2` | `F`, `SPAN`, `SZN`, `DEF_TILES`; `.wg` |
| 4.3 content per size, picking inside, active fill | `#s2` → tap a face, a bar or a star; resize in `#s3` | `widget`; `.w`, `.w.on`, `.w.c`, `.vc`, `.bars`, `.stars`, `.segw`, `.sw`, `.lr`, `.wtext` |
| 4.3 long-press menu; Size in place; "Add to search bar" greyed when full; drag on into edit mode | `#s2` → hold a widget (then Size); fill the bar to five, then hold one not in it; hold and move | `wmenu`, `pend`; `.cmenu`, `.r.sub`, `.r.off` |
| 4.3 edit mode (A1, A7): outline, red −, `primary` handle, 48 dp touch areas; ✓ tinted `primary` | `#s3` | `widget` badges, `center`; `.jig`, `.bdg.minus`, `.bdg.size`, `.bdg::after`, `.rb.pri` |
| 4.3 move: hold, lift (A2), gap, reflow, autoscroll, fly in | `#s3` → hold a widget, then drag | `begin`, `lift`, `updateGap`, `loop`, `placeGhost`, `end`, `gridBox`, `centreOf`; FLIP in `render`; `.ghost`, `.w.ph` |
| 4.3 resize by the handle, size label | `#s3` → drag the dot at a corner, or tap it | `resizeStep`, `resize` action; `.rzpill`, `.w.rzon` |
| 4.3 quick row, "Add a quick filter", five-limit note | `#s3`, the top; add one more, then Add again | `center` (`.qedit`, `.grp`, `.qaddrow`, `.note.err`); `qrm`, `qmenu`, `qadd` |
| 4.3 Hidden, restore at default | `#s3` (Untagged is hidden) | `hide`, `unhide`, `wHide`; `.gh2`, `.grp`, `.add.lead` |
| A6 Hide and Reset with Undo | `#s3` → tap a red −, then Undo; `#s2` → hold → Hide | `toast`, `snap`, `restore`, `undo` action; `.toast.pg`, `.ta` |
| 4.3 Reset layout: red row after a divider, `Confirm(danger = true)` | `#s3` → the bottom → Reset layout… | `resetAsk`, `reset`; `.divider`, `.li.red`, `.scrim`, `.dlg`, `.tbtn.err` |
| 4.3 leaving edit mode | `#s3` → ✓, a tap on empty space, or Escape | click handler; window `keydown` |
| 4.4 panel, prefix chips (A4), hide keyboard | `#type`, `#t1` | `typedView`, `keyboard`; `.tstack`, `.cmd`, `.cmdl`, `.qt`, `.tfield`, `.tclose`, `.kbd` |
| 4.4 before typing | `#t1`; `#t3` (12 selected) | `cmdPanel` (empty branch); `RECENT` |
| 4.4 section order, top hit | `#t2`; `#n1`; `#type` → "summer", "add" | `cmdPanel` (default branch), `topHit`; `.top` |
| 4.4 fuzzy ranking: words matched by prefix, then exactness, then count | `#n1` ("2024 sumer"); `#type` → "kyto" | `words`, `ed1`, `wordHit`, `fuzzy`, `albHits`, `filterHits` |
| 4.4 filter suggestions, Return hint | `#type` → "anna", "jun"; "kyoto" | `filterHits`, `sugRow`, `exactHit` |
| 4.4 album rows with + N (tonal) | `#type` → 12 photos selected → "summer" | `albRow`; `.mini`, `.cov`, `.cov.sp` |
| 4.4 prefixes | `#type` → the @ # / > chips | `cmdPanel` (prefix branches); `pfx` |
| 4.4 Return (the IME's Search) | `#t2` → search key; `#type` → "kyoto" → search key | `ret`, `smart` |
| 4.4 tokens, Backspace (D6) | `#t4`; `#type` → add Anna → hardware Backspace (the drawn ⌫ doesn't remove tokens) | `typedView`, `rm`, `keydown` |
| 4.4 actions: toast, selection clears | `#t3` → Share; `#t4` | `ACT_SEL`, `actRes`, `NAV`, `runCmd`; `.tstack .toast` |
| 4.4 album picker; create album named from the typed text | `#type` → 12 selected → Add to album… → type "trip" → New album… | `cmdPanel` (modes), `toAlbum`, `doCreate`; `.newal` |
| 4.5 album page: the cover's count line, and the collapsed bar | `#n2`; scroll the photos up | `backdrop` (page branch); `.pgs`, `.cover`, `.ct`, `.pgbar.col`, `.lt2`; the `scroll` listener |
| 4.5 pushed page, Back, the `/` list, Library | `#n1` → Search in it; `#n2` → ←; `#n3` → Library | `goto`, `back`, `toLibrary`, `pageOf`; `.backb` |
| 4.5 selection taken into typing | `#type` → "12 photos selected" | `#selctl` (stands in for selecting) |
| 5.1 back order | Escape on any phone | the window `keydown` handler: menu → count menu → dialog → typing → edit mode → sheet → Filters page → page |

### 10.2 In the spec, not shown in the mockup

The builder follows the text for these:
- **4.1:**
  - the dock's Search button;
  - the dock leaving and the field rising;
  - ✕ ending the search;
  - greyed and hidden quick icons;
  - TalkBack names and states;
  - the band turning see-through only once the grid has scrolled.
- **4.2:**
  - People's Recent row and the sort menus (People, Places);
  - the custom range;
  - the skeleton;
  - space people;
  - the Text picker's three inputs;
  - the 640 dp cap;
  - predictive back on the sheet.
- **4.3:**
  - the container transform;
  - haptics;
  - #910 greying of widgets (only faces are dimmed);
  - 2 columns at `fontScale ≥ 1.5`;
  - the 480 dp cap on wide windows;
  - Enter on a widget.
- **4.4:**
  - greyed recents;
  - per-account recents;
  - diacritic folding (`words` doesn't fold);
  - a suggestion flying into the field;
  - the Delete confirmation;
  - "Add to space…" as a picker;
  - the "Add all" prompt above 5,000;
  - the full Go to list.
- **4.5:**
  - people translation and its notice;
  - the Library jump across tabs;
  - list search;
  - the selection bar and its Search item;
  - the entry points.
- **5:**
  - predictive-back previews;
  - riding the keyboard's inset;
  - the rail;
  - restoration;
  - TalkBack and Switch Access actions;
  - the adjustable resize handle;
  - dynamic colour;
  - read-only mode.
- **Results:**
  - busy ("Searching…");
  - the failure `Notice` with Retry;
  - dim, then `wave`.

### 10.3 Where the mockup differs (the spec wins)

These are prototype shortcuts:
- ✕ clears the filters and stays in search. In the product, ✕ ends the search.
- A token is removed on one tap. In the product, a tap selects it, and its close button or a second tap removes it.
- Quick icons reorder by swapping as the finger passes over one, not by the lift-and-gap rule.
- Tags' generic Small and Medium show chips without counts, and Medium shows 5.
- Text is a list of words, not three inputs.
- Tapping a recent replaces the filters but doesn't translate people.
- Delete only says it asks first. The other actions run and clear the selection.
- The see-through band is always on over photos. In the product it appears once the grid has scrolled (follows-iOS 3).

Mockup-only:
- the counts and their formula;
- the sample lists (10 people where Large shows 12);
- month suggestions fixed to 2025;
- the fixed "Recently opened";
- coloured squares in place of photos;
- the phone chrome and the drawn Gboard;
- a toast that may still be showing when a sheet opens.

### 10.4 Measured values (px = dp)

| Part | Value |
| --- | --- |
| Screen | 360 × 800. Status bar 32. Gesture inset 24 (the handle 108 × 4, 10 from the bottom) |
| Header | Row at y 40, 58 high, 18 from the start, 14 from the end. Count `titleLarge` 700, 22/28, tabular, white, with `arrow_drop_down` 24; it shrinks to 0.7 before it is cut. Account picture 32 in a 48 target. See-through band 94 high: black .36 to .22 at 54, then fading out, with blur. With no photos under it, the Header is `onSurface` on the page colour |
| Count menu | `surfaceContainer`, 4 corners, level 2, 212 wide; anchored 4 under what was tapped, at least 8 from the edges. Headings 12/16 500 `onSurfaceVariant`, 8 / 16 / 4 padding. Rows 48, 14/20 500, a 20 radio (2 border; on = `primary`). Divider 1 `outlineVariant`, 8 above and below |
| Field | 56 high, `CircleShape`, 16 from the start, 80 from the end, 36 from the bottom (inset 24 + 12). Search icon 24 `onSurface`. Placeholder `bodyLarge` 16 `onSurfaceVariant`. Clear ✕ 24 at the end once text is typed |
| ✕ / hide keyboard | 56 circle, 8 from the field, 16 from the end, 36 from the bottom; icon 24 |
| Search chrome surface | Field, ✕, quick bar and typing panel: `surfaceContainerHigh`, the dock's 9 dp shadow, and a 1 `outlineVariant` ring at α .35 |
| Quick bar | 56 high, `CircleShape`, 16 from the start, 10 above the field (102 from the bottom), 3 padding, hugging its content. Icons 48 circles with 24 symbols `onSurfaceVariant`; separator 1 × 24 `outlineVariant`, 4 each side |
| Active quick icon | 48 `primary` circle, filled symbol in `onPrimary`. People: a 32 face with a 2 `primary` ring |
| Badge | 16 high (at least), `primary` / `onPrimary`, 500 11/16, a 2 ring in the bar's colour, 2 from the top end |
| Filters button, active | 48 `secondaryContainer` circle, `onSecondaryContainer` symbol |
| Scope pill | 32 high, `secondaryContainer`, 16 corners, 10 / 4 sides; icon 18, name `labelLarge` 14 (at most 140 wide), then `arrow_drop_down` 18 |
| Token | 32 high, 8 corners, 1 `outlineVariant`; leading icon 18 `onSurfaceVariant`, name 500 14/20, close 18 |
| Sheet | Covers the field and bar. Half stop 56 % (448), full 88 %. `surfaceContainerLow`, 28 top corners. Drag handle 32 × 4 `onSurfaceVariant` at 40 %, 16 above and 10 below |
| Sheet header | Name `titleLarge` 600 22/28, total `bodyMedium` 14/20 `onSurfaceVariant`, tabular; 24 at the start, 12 at the end, 12 below. Clear: a 48 high text button, 600 14 `primary` |
| Pinned search field | 56 high, `CircleShape`, `surfaceContainerHigh`, icon 24, `bodyLarge` 16; 24 sides, 12 below |
| Segmented | 40 high, 20 corners, 1 `outline`; `labelLarge` 14; chosen `secondaryContainer`. People's type has equal segments with a ✓ 18. When's ranges size to their words, with no ✓ |
| People grid | 4 columns, gaps 16 × 8. Faces 64, name 14/20, count 12/16 `onSurfaceVariant`. Chosen: a 3 gap and a 3 `primary` ring, plus a 24 `primary` tick with a 2 ring, at the face's lower end |
| List in a sheet | A `Group`: `surfaceContainerHigh`, 28 corners. Rows 56, 18 at the start, 14 at the end; name 500 16/24; count 14/20 `onSurfaceVariant` tabular; ✓ 24 `primary`; "months" / "cities" 500 14 with a 24 caret. City rows indented 40. Greyed rows at 38 % |
| Months grid | 4 × 3, gaps 8, 16 sides; cells 8 corners on `surfaceContainerHighest`, month 14/20, count 12/16; chosen `primary` / `onPrimary`; empty months at 38 % |
| EmptyState | Centred between the Header (98) and the bar (166 from the bottom), 24 sides. `search_off` 48 `onSurfaceVariant`, title 600 22/28, one line 14/20 `onSurfaceVariant`, one tonal 52 high button (`secondaryContainer`, 16/24 500, 24 sides) |
| Filters page bar (`LargePage`) | Row at y 40, at least 56 high, 6 at the start, 10 at the end, 8 between. Back and Edit are 48 `RoundButton`s with no surface and 24 icons; ✓ is tinted `primary` in edit mode. Title `headlineMedium` 700 28/36, letter-spacing −0.4. Clear: a text button, 600 14 `primary`. Content starts at 116 under a `surface` band 126 high (solid to 80 %) |
| Filters page content | 24 sides. Widget grid 4 columns × 72, rows 64, gaps 8 (A8) |
| Widget | `surfaceContainer`, 16 corners, padding 8 × 12. Name 500 14/18 with an 18 icon `onSurfaceVariant`. Values 12/16 `onSurfaceVariant`. Tile: icon 24, label 500 12/16. Active: `primary`, contents `onPrimary` (secondary text at 85 %) |
| Widget value chip | 1 `outlineVariant`, 8 corners, 12/16, 2 × 8 padding. Chosen `secondaryContainer`; on an active widget, `onPrimary` with `primary` text |
| Show N photos | `MainButton` 52 high, `CircleShape`, 24 sides, 40 from the bottom, 500 16/24 tabular. A 112 fade to `surface` behind it |
| Edit mode | 1 `outlineVariant` outline at 0.97 scale. − is `remove_circle` 24 in `error` on a `surface` disc at −8, −8. Handle: a 12 `primary` dot with a 2.5 `surface` ring, its box at −8, −8 from the bottom end. Touch areas 48 |
| Lifted copy | 1.05×, the level-4 (8 dp) shadow, the widget's own surface |
| Gap | 1.5 dashed `outline`, 16 corners |
| Resizing | The widget gets a 2 `primary` outline at 2 offset. Label pill: `inverseSurface`, 20 corners, 8 × 14 padding, 500 14/20, level 3, 32 from the bottom |
| Edit-mode headings | `GroupHeading`: 700 18/24, 6 in, 22 above (4 for the first), 8 below |
| Quick row | `surfaceContainer` card, 16 corners, at least 64 high, 12 × 8 padding, 4 between. Filters icon at 50 %; icons 40 on `surfaceContainerHigh`; − 20 at −6, −6 |
| Add rows (+, Hidden) | `Group` rows 56: a leading `add_circle` 26 (`primary`; `outline` when the bar is full), the widget's icon 24, name 500 16/24. "Add a quick filter" is in `primary` |
| Five-limit note | 12/16 `onSurfaceVariant`, `error` once refused; 8 below the group, 6 in |
| Reset | A 1 `outlineVariant` divider (16 above and below), then a `Group` row: `restart_alt` 24 and "Reset layout…", both `error` |
| Confirm | Scrim black at 32 %. Dialog `surfaceContainerHigh`, 28 corners, 312 at most, padding 24 / 24 / 16. Title 400 24/32. Text 14/20 `onSurfaceVariant`. Cancel `primary`, Reset `error`, at the end |
| Toast | `inverseSurface` / `inverseOnSurface`, 16 corners, 16 sides, at least 48 high, text 14/20, Undo 600 14 `inversePrimary`. On search, 8 above the bar (166 from the bottom). On the Filters page, 100 from the bottom (40 in edit mode). While typing, 8 above the panel. 4 s |
| Typing panel | 12 sides, 8 above the field, from y 106 at most. 28 corners. Rows 60, 16 sides, icon 24, `bodyLarge` 16, covers 40 (albums 8 corners, spaces round). Headings 500 12/16 `primary`, 12 / 16 / 4 margins; Recent's Clear 600 14 `primary` |
| Prefix chips | 32 high, 8 corners, 1 `outlineVariant`, `labelLarge` 14 `onSurfaceVariant` with the prefix in 700 `primary`, 8 apart, spread across. Above a 1 `outlineVariant` divider, 10 / 12 / 12 padding |
| Top hit | `surfaceContainerLowest` card, 16 corners, 12 padding. Cover 56 (8 corners; a space is round). Name 500 16/24, kind and count 14/20. Buttons 40 high, `CircleShape`, 8 apart: Search in it `primary`, Add N tonal. The + N on a row is tonal, 32 high |
| Keyboard (drawn) | 272 high; the field and ✕ stand 8 above it (280 from the bottom) |
| Album page | Cover 320 with shading; title 700 28/36 white, 24 sides, 20 from the bottom; count line 14/20 with ▾. Collapsed bar once the cover has scrolled 222: `LargePage`'s smaller title (700 18/24) over its line (600 13/18 at 78 %) |

## 11. What the iOS build settled (2026-12-06)

The iOS build is complete but uncommitted. Read against its spec, it differs in the places below. **Android follows the column on the right**; each row that keeps the iOS text over the iOS build is something to tell the iOS session, so the two apps meet again.

### 11.1 Where the build and the iOS text differ

| # | iOS text | iOS build | Android |
| --- | --- | --- | --- |
| B1 | 6.2: a space person's page searches that person in the space | Searches the Library (`App/SearchWiring.swift:20-21`), though `PageSearch` maps it | **The text:** `SearchScope.SpacePerson` exists here, so the page searches its person (4.7) |
| B2 | 6.10: the selection bar's search button on every page that has a selection bar | Only the Photos tab and a space album (`App/Features.swift:434`, `:560-565`) | **The text** (4.5) |
| B3 | 6.7.1: "New album from these N" | Listed, never runnable, always greyed | **The text:** it creates the album with the typed or asked name and adds the results, through the same hook as Create album (21i) |
| B4 | 6.7: fuzzy matching also in the album and space pickers | Only typing's subpanels; the Add-to sheet and the link-albums page still match by substring | **The text** (4.7, table 4) |
| B5 | 6.3: each widget gives its "count without me" | Only When and Photo or video; the others give none | **The build** (A5): counts without the others would need a request per widget |
| B6 | 6.7: a typo in the first letter needs four typed letters | Also forgives the first two letters swapped at three | **The build** (6.1) |
| B7 | 6.7 ranking: prefix count, then exactness, then count | Exactness counts whole words, plus one for the whole name | **The build** (6.1, O4) |
| B8 | 6.7.2: section orders 0, 10, 20, 30, 90 | Adds recent 5, opened 8, search in 15, go to 40 | **The build** (6.1) |
| B9 | 6.7 Return: exactly one Filters row | Exactly one row with a name and an action: a Filters row or an `@`/`#` row | **The build** (6.1) |
| B10 | 6.7 recents: "Recently opened: the two" | Shows 2, keeps 8 | **The build** (4.4) |
| B11 | 6.9: an `@` panel for owners and members | Albums match any chosen owner; Spaces need every chosen member | **The build** (4.7, table 2) |
| B12 | 6.9: the page's own filter row keeps its choice after ✕ (Spaces' resets) | As written, and Albums' "All albums" button also resets the filter row | **The build** (4.7, table 2) |
| B13 | 6.2: switching tabs ends the session | Also: tapping a list search's own tab ends it | **The build** (4.7) |
| B14 | 6.8 people translation: Library, albums, owner pages, spaces | Also Place, Videos and Favorites, treated as the Library | **The build:** 11.3 |
| B15 | 6.15: a widget hidden when `requires` is false or its dimension is missing | As written; availability not yet loaded still shows. Albums also needs a Gallery server | **The build** (7) |
| B16 | 6.6 generic Large: "12 options and All"; custom Places Large: "countries with their cities" | "View all"; 9 places with cities and "View all" | **The build** (4.3) |
| B17 | 6.5 People sorted by most photographed or A to Z | While typing, the fuzzy order wins and the Recent row hides | **The build** (4.2) |
| B18 | Typing "works like ⌘K" | No key opens search; Escape closes | **The build.** No shortcut opens search; 5.2's keys stand |
| B19 | 6.15: `activeIcon(filters)` | Split into an active symbol and an active face | Either; a descriptor gives both |

### 11.2 Stored values and ids

- **`searchLayout`**, one per device, iOS's JSON with its keys sorted and `/` unescaped. The first-run value is exactly:

  ```
  {"hidden":[],"quick":["people","when","places"],"v":1,"widgets":[{"id":"people","size":"small"},{"id":"when","size":"small"},{"id":"places","size":"medium"},{"id":"favorites","size":"tile"},{"id":"mediaType","size":"strip"},{"id":"archived","size":"tile"},{"id":"rating","size":"row"},{"id":"tags","size":"strip"},{"id":"camera","size":"strip"},{"id":"text","size":"row"},{"id":"albums","size":"tile"},{"id":"untagged","size":"tile"}]}
  ```

  It packs to (row, column, columns × rows): People 0,0 2×2; When 0,2 2×2; Places 2,0 4×2; Favorites 4,0 1×1; Photo or video 4,1 2×1; Archived 4,3 1×1; Rating 5,0 4×1; Tags 6,0 2×1; Camera 6,2 2×1; Text 7,0 4×1; Albums 8,0 1×1; Untagged 8,1 1×1. The mockup's first-run layout follows the same list.

  Reading: `v` must be 1; bad JSON, a missing key, another `v` or an id that isn't a string give the defaults, and the stored text is kept until the first edit. Unknown ids and sizes are kept in place and written back. A size no longer offered is drawn at the nearest offered one (by √(Δc² + Δr²), the default on a tie) and stays stored. A gated id is neither drawn nor listed in Hidden, and keeps its slot. A duplicate is drawn once. At large text the sizes map to 2 columns: tile 1×1, strip and row 2×1, small and medium 2×2, large 2×4.
- **Widget ids** `people when places favorites mediaType archived rating tags camera text albums untagged`; **size ids** `tile strip small row medium large` (A9). Widget sizes (the default starred) are iOS's table: People and When tile, small*, medium, large; Places tile, small, medium*, large; Favorites, Archived, Albums and Untagged tile*, strip; Photo or video tile, strip*, row; Rating tile, strip, row*; Tags tile, strip*, small, medium; Camera tile, strip*, small; Text tile, strip, row*.
- **Option ids:** toggles `on`; places `country` or `country` U+001F `city`; camera `make` or `make` U+001F `model`; When `2024`, `2024-6` (no zero), `2020s`; rating `1`–`5`; Photo or video `image`, `video`; Albums `inAlbum`, `notInAlbum`.
- **Server-facing ids, which must match:** person filter tokens `person:<id>` and `space-person:<id>`; the dimensions `total time people tags places cameras ratings mediaTypes`.
- **Recents:** `{"searches":[…],"opened":[…]}` (4.4). iOS writes Swift's own shape for enums (`{"year":{"_0":2024}}`); Android writes `SearchState`'s kotlinx JSON. The stores are per app, so the shapes need not match unless a shared fixture names one; none does.
- **People and places sorts** stay Android's two booleans and `peopleType` (D10).
- **Test tags** for device tests mirror iOS's accessibility ids, so scenarios read alike: `search-close`, `search-back`, `search-hide-keyboard`, `search-retry`, `search-clear`, `search-without-<widget>`, `search-recent-clear`, `search-prefix-<char>`, `selection-search`, `picker-clear`, `filters-clear`, `filters-edit`, `quick-add`.

### 11.3 People translation, as built

When the search moves to another page (or a recent is recalled), each chosen person becomes:

| Into | Your own person | A space's person |
| --- | --- | --- |
| A space, a space's person | dropped | its bare id if it is the same space, else dropped |
| An album, a space album | its bare id | `space-person:<id>` while browsing; with a text query only if the space is shown in the timeline |
| The Library, a place, Videos, Favorites | `person:<id>`, or the bare id when no space is shown in the timeline | `space-person:<id>` only if the space is shown in the timeline |
| A person, Archive, Recently added, Recently taken | its bare id | dropped |

While the spaces list isn't loaded, space people are dropped. Filters the page fixes (Albums, Places, Favorites, Archived, Photo or video) are set aside on the way in and come back on the way out unless replaced. A dropped person or filter is told in a toast: `search_not_in_space`, `search_not_in_album`, `search_not_in_library` or `search_not_searched_here`, with the names listed and an unnamed person read as "Unknown".

