# Native iOS search: search where you are, quick filters, a widget Filters page, typed commands

**Date:** 2026-12-05
**Status:** Draft for the owner's review. Reviewed for correctness, consistency, extensibility, the editing interaction and the app's design language (2026-12-05).
**Area:** native iOS app (`gallery-ios/`). No server work.
**Interactive mockup:** [`mockups/2026-12-05-ios-search-design.html`](./mockups/2026-12-05-ios-search-design.html). Open it in a browser; every phone is clickable. Section 7 maps each part of this spec to the phone and code that show it. Where this text and the mockup disagree, this text wins; section 7.3 lists the known differences. The mockup's counts and photos are fake.
**Keeps** from the iOS spec [`2026-12-01-native-ios-app-design.md`](./2026-12-01-native-ios-app-design.md):
- 4.8: the system's search field, no blur of our own over the grid, search and selection restored with the scene;
- 12.5: read-only mode disables search;

with two changes. Back on a page that search opened pops the page and the search follows it (6.2), where 4.8's back order would end the search first. And the search capsules use the system glass effect and join section 5's list of measured glass (6.1).
**Replaces:** the "Search" row of the iOS spec's section 5 and the screens of its slice 21, which waited for "the Android search design". What search *does* is still [`2026-10-23-mobile-search-redesign-design.md`](./2026-10-23-mobile-search-redesign-design.md) (the Flutter spec, "parity required, its look is not"): every filter, count, scope and request rule. This document decides how it looks and feels on iOS, plus the additions under Goals. The iOS spec's rows 21.1–21.8 still apply as behaviour, except where 10.1 says otherwise. In this document they are cited as "iOS row 21.x"; this document's own slices are 21a–21j.

## 1. Why

The Flutter search works: a field, a row of chips and sheets. It does the job, and nobody enjoys it. The owner wants iOS search to be the reason people stop opening the web filter panel: intuitive, a little creative, and as powerful as the web. Three rounds of mockups on 2026-12-05 settled the shape:

- **Search where you are.** Tapping Search never takes you anywhere. The page you are on stays, scrolled where it was, and becomes the thing you search: the Library, an album, a space, a person. On a list page (Spaces, Albums, People, Places) it searches the list.
- **Your own quick filters** sit as icons above the field. Each opens a picker that pulls up from the bottom while the photos stay visible.
- **The Filters page is made of widgets** you resize, reorder and hide, like the home screen.
- **Typing works like ⌘K on the web.** It offers recent searches, fuzzy matches across everything, the `@ # / >` prefixes, and actions on the selected photos ("add these 12 to Summer 2024") without leaving the timeline.

Success: a user who remembers roughly what they want (a person, a time, a place, an album) finds it on the phone in a few taps. They see results the whole time, never wait on a spinner to see options, and can act on what they found from the same field.

## 2. Goals

1. Search opens on the current page, scoped to it. Closing it on the page where it started returns that page exactly as it was: scroll position, Years/Months/All, and the tab's navigation stack.
2. Results show in the page's own grid while filtering, with the page's own selection, viewer and Years/Months/All.
3. A bar of icon quick filters sits above the field: the Filters button first, then up to five quick filters in the user's order.
4. Each quick filter opens a picker sheet at half height, and the results above it update live.
5. The Filters page shows every filter as a widget. Widgets come in sizes, and bigger ones let you pick inside them. The user reorders, resizes and hides widgets and arranges the quick filters, and the layout is kept. The editing feels like the home screen: a lifted widget follows the finger, the gap shows where it will land, and the corner handle drags the widget to its size.
6. Typing shows recents, then fuzzy matches grouped as top hit, filters, albums and spaces, actions, and "Photos that look like …". The prefixes are as on the web: `@` people, `#` tags, `/` albums and spaces, `>` actions.
7. Actions on the selection run from the field; with nothing selected, they act on the results. An album or space found by typing offers "Search in it" and "Add N".
8. Albums and spaces are where you search. Picking one moves the search there with its filters, and going back returns with them.
9. Every filter of the Flutter spec and the web filter panel is reachable, on every scope of `SearchScope`. The Flutter spec's parity tables are the checklist.
10. **A new widget, typing source or action never edits the packer, persistence, edit mode, quick bar, typing panel or token field** (6.15, 6.7.2).

## 3. Non-goals

- Server changes. In particular, an album or space as a *filter* inside the Library (see 6.8), and filtering the Library by several albums.
- Search on device-only albums, trash, the locked folder, the backup and cleanup screens, the map's sheet, folders and a partner's page (as in the Flutter spec).
- Saved searches as their own list. Round 2 had them; the owner chose the round 3 design without them, and recents cover the common case.
- New filters such as aspect ratio, lens or screenshots. Section 5 of the iOS spec leaves aspect ratio to the owner. Each would be the first test of the widget catalogue (6.15), not part of this design.
- Typed `key:value` tokens (`city:Kyoto`), as on the web's deferred list.
- The space person page's own grid. It shows a placeholder today because its photos come only from server search; it is iOS rows 22.2–22.3, which will use 21a's server source as the page's normal content. Search works on it like any other page once it exists.

## 4. Anti-goals (a failure even if it works)

- **Losing the user's place.** Starting search, or jumping to the Library from it, must not drop a tab's navigation stack or scroll position. Today `ShellModel.go` drops the stack of the place it leaves (`Sources/FeatureShell/ShellModel.swift:226-229`).
- **Results and counts that disagree.** The grid and every count beside it use the same scope and filters (a Flutter spec anti-goal).
- **Options that vanish while you pick.** The #910 rule applies: hide what is empty for the whole scope, grey what is empty because of other filters. All five stars and all three media options always show.
- **Spinners between filter levels.** Year to month and country to city open at once, from data already loaded.
- **Scrolling that stops working.** Scrolling up and down works in every state: on results, with a sheet at half height, in the Filters page in edit mode, and after closing search (owner, 2026-12-05). `Bench/Drive/ScrollTests.swift` grows with this.
- **Editing that flickers or lies.** While a widget is being moved, the gap is exactly where it will land and the layout does not jump back and forth (6.6).
- **An action the user may not take**, offered anyway. A viewer of a space never sees "Add to space" for it.
- **Scope widened by accident.** A space person never reaches owner-only endpoints, and requests never combine parameters the server rejects (`SearchParams.init` already enforces this). A filter that would silently return nothing in a scope is dropped with a notice, not sent (6.8).

## 5. What exists and what is in the way

The data layer is complete and tested, and nothing uses it yet:

- **`Sources/CoreModel/Search/`:**
  - `SearchState`: filters, query, sort, `submit`, `pick`, `backspace`.
  - `SearchScope`: every scope, `fixedSections`, `fixedPerson`, `SearchParams.init(scope, state, on:, clock:)` and `SearchPlan`, which picks the timeline, smart or metadata source.
  - `SearchOptions`: availability first, then per-dimension parts.
  - `SearchChips` / `SearchSheets`: `PeopleSheet` (with its recent row), `WhenSheet`, `PlacesSheet`, tag choices, `CameraSection`, `toggledRating`, and `SearchSheetPrefs` sorts.
  - `SuggestionMatcher`: local matching with `@` and `#`, month names and decades.
- **`Sources/CoreREST/Search/SearchCalls.swift`:** `capabilities`, `options`, `suggestions` (older servers), `cities`, `buckets`/`bucket`, `smart`, `metadata`, `total`. Contract tests replay the recorded Flutter traffic.
- **Hooks already waiting:** `PeopleHooks.search` (`FeaturePeople/PeopleBook.swift:44`), `DetailsHooks.openTag` (`FeatureDetails/PhotoEdits.swift:43`), `ActionSurface.search` (`CoreModel/Actions/SelectionActions.swift:45`).
- **Strings:** about 120 search keys are in the i18n overlay (`search_mode_field_hint*`, `search_here`, `filter_*`, `cmdk_*`, `add_all_search_results`). Upstream's `i18n/en.json` has `recent_searches` and `clear_all_recent_searches`.

What the design has to get around, found while reading the code:

| # | In the way | How this design handles it |
| --- | --- | --- |
| C1 | `ShellModel.select(.search)` switches place, and `go` drops the stack of the place it leaves (`ShellModel.swift:203-229`) | Search starts a session on the current place and does not switch (6.1) |
| C2 | Any `Tab` whose selection is refused may still draw as selected; the Search tab also has `role: .search` (`ShellView.swift:69`) | Slice 21b checks the system's behaviour first. Fallback: the Search button lives outside the TabView's selection, as an overlay or in the bottom accessory (6.1) |
| C3 | Grids show only rows in the local database (`IndexSnapshot` is keyed by `RowKey`); server results are DTOs | A server-backed `TimelineSource` maps results to local rows by remote id, and shows unsynced ones as remote rows the viewer fetches (6.3, slice 21a) |
| C4 | `ListPhotosGrid` sets `selectable = false` (`FeaturePhotos/ListPhotos.swift:146`); album and space pages have their own small selection bars | Results are selectable on every page, with the shared `SelectionBar` while searching (6.10) |
| C5 | `SearchState` is not `Codable` and `Route` has no search case, but iOS spec 4.8 requires search and selection to be restored | `SearchState` and the session become `Codable` (missing keys decode to defaults) and are saved with `ShellModel.Saved` (6.2) |
| C6 | `ZoomOrigin.space` is a global namespace set by whichever list appeared last (`UITimeline/Cards.swift:56`) | Pages opened from search push without the zoom (6.8) |
| C7 | A feature may not import another feature (`modules.json`, `GraphTests`) | A new `FeatureSearch` talks to Albums, Spaces, Actions and the shell through hooks wired in `App/Features.swift` (6.12) |
| C8 | `ActionHooks.addTo` only opens the existing album-and-space picker (`FeatureActions/PhotoActions.swift:42`); there is no "add to this named album", "add to this space" or "create an album named X" | New hooks for those three (6.7.1, 6.12) |
| C9 | `UISearchTextField` tokens share one tint, have no tap callback, and Backspace deletes any of them | The scope is a leading control outside the field's tokens, and removing a filter token is our own control (6.1, 6.8) |
| C10 | The model has five parallel lists of filters with switches over them (`SearchSection`, `SearchMainChip`, `SearchExtraFilter`, `SearchSheetSection`, `activeFilterCount`) | Four of them collapse into one widget catalogue; `SearchSection` stays as the key of `fixedSections` (6.15) |

## 6. The design

### 6.1 Entering and leaving search

- **The Search tab is a button, not a page.** Selecting Search starts a search on the current place (its top page) and does not switch places. `ShellModel.Saved.place` is never `.search`, and the search tab's root (`App/Registry.swift:52-53`, an empty message today) is never shown.
  - *First thing in 21b:* check how iOS 26.5 and 27 draw a Tab whose selection is refused, with and without `role: .search`. If either draws it as selected or turns it into its own field, the Search button moves out of the TabView's selection: an overlay over the bar's last slot, or the bottom accessory.
- **Read-only mode** disables the Search button (iOS spec 12.5).
- **While searching:**
  - **The bottom of the screen.** The tab bar hides. In its place sit, bottom up:
    - the **search field** with a round **✕** beside it (`SelectionHeader`'s 44 pt glass circle, `UITimeline/Chrome.swift:309-317`);
    - the **quick filter bar** (6.4).

    No Years/Months/All row is shown while searching; it would cost a row of photos. The choice moves into the count capsule's menu (6.3) (owner, 2026-12-05). The row lives in the tab bar's bottom accessory (`ShellView.swift:80`), so it hides with the tab bar and comes back when search ends.

    They use `SelectionBar`'s geometry: 20 pt side insets and `Approved.Selection.barWidth` maximum width (`FeatureActions/SelectionBar.swift:28-32`).
  - **The field** is the system's, as iOS spec 4.8 requires.
    - *First in 21b:* try iOS 26's toolbar placement of `.searchable`, which puts the system field at the bottom.
    - Only if that can't host the scope control and filter tokens, fall back to `UISearchTextField` in a glass capsule. It holds the text and the filter tokens, and its `inputAccessoryView` carries the prefix row (6.7).
    - **Its magnifying glass is ours** (B16): the system's field drops its own at accessibility text sizes, with or without a token. Ours stands at the field's leading edge, grows with the text up to what the field's height holds (`Approved.Search.glassMost`), and in a right-to-left language stands at the right and is mirrored (U14). The Return hint in the typing panel (6.7) is mirrored too.
    - **Contrast** (U9): the field's glass takes half the page colour (`.regular.tint`, `Approved.Search.fieldTint`), light or dark, and the placeholder and the glass are the label colour at 72% (`placeholderInk`), not the system's grey, which was hard to read over the photos.
  - **The scope control.** On album, space and space-album pages, a **scope control** sits at the field's leading edge, outside its tokens: `.button(.secondary, small: true)` with the album or space icon, name and a chevron (C9; 6.8).
  - **Materials.** Nothing draws its own blur or dim over the grid (4.8). The typing panel is a glass surface over the photos with no dim behind it. The Filters page is a full-screen cover on the page colour. The field, ✕, quick bar, count capsule and typing panel join section 5's measured glass list, and turn solid under Reduce Transparency.
  - **The page stays:** its title, cover (album, space) and scrubber, all working on the results, and its Years, Months and All views, chosen from the count capsule's menu. The memory lane hides for as long as search is open (Flutter rule).
  - **The placeholder** says where you search: "Search in Library" on the Photos tab, "Search here" on an album or space page, "Search spaces" on the Spaces list.
  - **The keyboard does not open.** Tapping the field opens it (6.7).
- **Leaving:** ✕ ends the search. Filters, query and the selection made during the search are cleared. The page shows its own photos again and the tab bar returns.
  - On the page where search started, the grid returns to the scroll position it had before search began. That position is saved with the session, so it survives a relaunch.
  - On a page search moved to, the grid starts from its top.
  - Back and other navigation are in the table in 6.2.
- **Long-press** on a quick filter icon opens the Filters page in edit mode (6.6).

### 6.2 The search session

One **search session** exists at a time. It is owned above the pages (the shell, wired in App), not by a page.

- **What it holds:**
  - the `SearchState` (filters, query, sort);
  - the scope it is searching, and the scope stack (6.8);
  - the selection;
  - each page's pre-search scroll anchor;
  - the options and results it has loaded.
- **Where the scope comes from:** the page.

  | Page | Scope |
  | --- | --- |
  | Photos tab | `.photos(libraryView)` |
  | Album | `.album` |
  | Space | `.space` |
  | Space album | `.spaceAlbum` |
  | Person | `.person` / `.spacePerson` (the person shown selected and fixed, more people addable: `SearchScope.fixedPerson`) |
  | Place | `.place` |
  | Favorites, archive, videos, recently added, recently taken | their own scopes |

  - A page with no scope (settings, trash, backup, cleanup, device albums, locked, folders, map, partner) sends Search to the Photos tab, where it searches the Library *(builder's call; the alternative was a disabled button)*. The tab left keeps its stack, as for the Library jump (6.8).
  - List pages run a list search instead (6.9), which is not a session.
- **Saved and restored** with the shell's state, selection included (iOS spec 4.8, C5). An open sheet, the Filters page and the keyboard are not restored.
- **Switching tabs** ends the session. On iPhone the tab bar is hidden while searching, so this is only possible at iPad regular width. Jumping to "Library" from `/` moves the session instead (6.8).

**What navigation does to the session** *(builder's calls, settled after review)*:

| While searching, the user… | The session |
| --- | --- |
| opens a photo from the results | stays. The viewer pages through the results and returns to them. "View in timeline" in the viewer ends the search and jumps to the photo in the page's own timeline (Flutter rule) |
| picks an album or space (top hit, row, `/`, recently opened) | moves there (6.8) |
| taps something on the page that opens a page with a scope (an album card on a space's shelf, a person) | moves there, as with `/` |
| taps something that opens a page without a scope (settings, a member list) | ends, and the page opens as usual |
| goes back from a page search opened | moves back with it (6.8 says which filters) |
| goes back on the page where search started | ends, and stays on the page (4.8's order: selection, then search, then page). The next Back leaves the page |
| taps ✕ | ends where the user is. Pages search pushed stay in the stack, so Back still walks through them |

### 6.3 Results

- **Results show in the page's own grid.** While the session runs, the page's `TimelineModel` is fed from a search `TimelineSource` through `update(_:fresh:)`, the way `PhotosModel.followView` swaps sources today (`FeaturePhotos/PhotosModel.swift:99-145`). When search ends, the page's own source comes back.
- **Sources,** as `SearchPlan` decides:
  - Browsing reads `/timeline/buckets` + `/timeline/bucket` with the filters.
  - Text and similar-photo searches read `/search/smart`.
  - Untagged, and every browse on stock Immich, read `/search/metadata` pages, which have no month buckets. 21a's source groups those pages into months itself.
  - Totals and month counts follow the Flutter spec.
- **Rows (C3).** Each result maps to its local row by remote id (`TimelinePort.row(of:)`). A result with no local row (not yet synced, or a space photo the device has not received) shows from the server's answer: its thumbnail comes by remote id, and the viewer fetches the asset when opened (iOS row 21.8). Slice 21a proves this before any screen work.
  - **Space badges on server rows** (B15). No search answer says which spaces a photo is in, so the source asks `POST /assets/spaces` as the web's badges do: one call per page or month of results, naming only its server rows (at most 1,000 a call), kept per account for the session (`ResultSpaces`). The colour is the space's as this device knows it; a space not synced yet is counted without its colour. Nothing is asked while the user has space badges off. A server without the call (stock Immich, an older Gallery) or a failure leaves those rows without a badge, and the next page or search asks again: it fails closed.
- **Warm-up:** the unfiltered availability and options for the Library are requested when the Photos tab first shows, so the first search opens with counts ready (Flutter rule).
- **Busy:** until the answer for the current filters arrives, the grid keeps the previous answer, dimmed, and the count reads "Searching…". A failure shows as `Notice(.problem)` with a `.button(.secondary)` Retry. A failure before any answer came reads "Failed" in the count, never "0 photos", and the grid stays dimmed.
- **Nothing matches:** the app's `EmptyMessage` (`UIDesign/Shell.swift:356`) says so, with up to two `.button(.secondary)` actions that drop the filter bringing most back, for example "Without Berlin · 23 photos". Each widget gives its "count without me" from the options already loaded (6.15). If those aren't loaded, the action is "Clear filters".
- **The count capsule** shows the total: "412 photos", or "38 matches" on a page.
  - It uses `SelectionHeader`'s capsule (`.headline`, `.monospacedDigit()`, numeric-text transition, 44 pt glass; `Chrome.swift:319-324`), made a `Menu` like the pending-uploads capsule (`FeatureAlbums/AlbumScreens.swift:445-458`), with a chevron that shows it opens. The menu has two sections, each an inline `Picker` with a checkmark on the current choice:
    - **Show:** Years, Months, All. This is the page's own Years/Months/All choice (the same `TimelineModel` mode `GroupingRow` sets), so it works on the results as it does outside search and is still in effect when search ends. While it isn't All, the capsule names it: "412 photos · Months".
    - **Sort:** Newest first, Oldest first, plus Most relevant with a text query.
  - The grid's own gestures are unchanged; only the row is gone.
- **Relevance order** (owner, 2026-12-05). Under "Most relevant" the results are ranked, not dated, so nothing pretends they are in time order:
  - **The scrubber shows position, not dates.** Its bubble reads "120 of 412", and the track has no year marks. Dragging still moves through the results top to bottom, best matches first.
  - **No day or month headings.** The results are one continuous group, as slice 21b already draws them. Each photo keeps its own date, which the viewer shows.
  - **Years and Months are greyed out** in the count capsule's Show section. The section's footer reads "Sorted by relevance". If the user was in Years or Months when relevance starts, the grid switches to All.
  - **Switching back to Newest or Oldest** restores dates on the scrubber, the headings, and Years and Months; the user's earlier Show choice comes back.
  - The same applies to similar-photo search, which is also ranked.
  - It stands where the page's title draws, in place of `RollingTitle`, while search is open.
  - On pages with a navigation bar (album, space), the total is the principal subtitle instead (`AlbumPage.swift:155-163`).
  - While photos are selected, `SelectionHeader` stands in its place, as everywhere else.

### 6.4 The quick filter bar

A glass capsule above the field:

- **Filters button** (`line.3.horizontal.decrease`, the app's "narrowed" symbol, `Chrome.swift:94`), always first. When filters that aren't in the quick bar are active, it becomes `line.3.horizontal.decrease.circle.fill` in the accent, with an accent badge counting them. Red stays for destructive actions only. Tapping it opens the Filters page (6.6).
- A thin separator, then **up to five quick filters, icons only** (owner decision). The defaults are People, When and Places, the three the owner named. Tags is deliberately not a default; it is one edit away. The defaults are the catalogue's `defaultQuick` list (6.15).
- **Active state:** a quick filter with a value fills with the accent (`.tint`), its symbol in `Color.on(rgb:)`. A widget may draw its own active icon instead (`activeIcon`, 6.15): People shows the first chosen face (`FaceView`), ringed in the accent; with two or more chosen, a badge counts them all.
- **Kinds:** a toggle widget (Favorites, Archived, Untagged) toggles on tap. Any other kind opens its picker (6.5).
- **VoiceOver** reads each icon's name and value: "People, Anna and Ben".
- **Hidden or greyed:**
  - A quick filter the scope fixes or doesn't support is not drawn there; it keeps its slot for other pages.
  - One empty for the whole scope is hidden.
  - One empty because of other filters is greyed and not tappable (#910).

### 6.5 Pull-up pickers

A system sheet with medium and large detents, and background interaction enabled up to medium, so the results above stay visible and scrollable:

- **Built like every sheet in the app:**
  - a `NavigationStack` with `.navigationTitle(name)`, `.navigationSubtitle(total)` (as `FeatureSharing/ActivityScreen.swift:34`), `.inlineTitle()`, `.pageColor()` and `.presentationDetents([.medium, .large])`;
  - `ConfirmButton()` ✓ trailing (`UIDesign/Style.swift:72`);
  - **Clear** leading, when this filter is set, in place of `CancelButton`. Choices apply at once, so there is nothing to cancel.
- **Closing:** the ✓, a swipe down, or tapping another quick filter. Taps on the grid reach the grid.
- Selections apply at once, and the results behind update.
- **Every list that grows with the library is searchable** (owner, 2026-12-05). The widget's `searchable` property decides which (6.15).
  - Searchable today: people, places, tags, cameras (make and model), text suggestions; future lists like lens.
  - Not searchable: fixed short choices (Photo or video, the five stars, "in an album / not in one"), and toggles.
  - The search field is the system's `.searchable(…, placement: .navigationBarDrawer(displayMode: .always))`, as the tag sheet and the Library pins already use (`FeatureDetails/DetailsSheets.swift:151`, `FeatureLibrary/LibraryViews.swift:202`). The keyboard opens only when the field is tapped, and focusing it pulls the sheet to the large detent so the list stays above the keyboard.
  - Matching is the typing panel's fuzzy matching (6.7): any word order, prefixes, one typo. "x100" finds "Fujifilm X100V", "pro iphone" finds "Apple iPhone 15 Pro", "kyto" finds "#kyoto-trip".
  - Matches rank by score while text is typed, and keep the list's own order (by count) when the field is empty.
  - When nothing matches, the list shows `ContentUnavailableView.search(text:)` (as `LibraryViews.swift:200`). Chosen values stay chosen while they are filtered out of view.
  - Chosen rows show a trailing `checkmark` in the accent (as `DetailsSheets.swift:144`). Counts are secondary text, as in the Library's rows (`FeatureShell/LibraryScreen.swift:113-130`).
- **People:**
  - The search field.
  - All / People / Pets, shown only when the scope has pets.
  - The **Recent** row: the seven most recently updated people (iOS row 21.5).
  - A 4-column grid of faces with names and counts. Chosen people are ringed with a tick and sorted first, and "Showing photos with all of them" appears when two or more are chosen. People a choice leaves with nothing stay in the grid, greyed with a count of 0, and so do tags in their picker (#910).
  - The sheet's menu sorts by most photographed or A to Z, with unnamed people last.
  - Space scopes list space people (`SearchScope.usesSpacePeople`, made `public`).
- **When:**
  - **Today, This week, This month, This year**, as `SearchQuickRange`; the mockup's "Last year" is wrong.
  - Then the years, newest first with counts. Each has "▾ months", which opens a 12-month grid at once, months with nothing greyed. Decades typed in the field ("2020s") match too (6.7).
  - One period at a time.
  - A custom range sits at the bottom of the large detent.
- **Places:**
  - The search field, for a city or country.
  - Countries with counts, each with "▾ cities". A search that matches a city opens its country.
  - The sheet's menu sorts by count or A to Z.
  - One place at a time.
- **Tags:**
  - The search field, and tags with counts.
  - Choosing several means any of them while browsing, and all of them with a text query; the hint says which.
  - Choosing a tag turns Untagged off, and the reverse.
- **Every other widget** opens the generic picker: a searchable list with counts (6.15). This includes Camera (makes, then models at once), Rating ("at least N", all five stars always shown), Photo or video (All / Photos / Videos), Albums (in an album / not in one), and Text.
- **Text** has three inputs that can all be filled: in the photo, file name, description. File name and description are disabled during a text search (Flutter rule).
- The contents are the existing sheet models, and the counts come from `SearchOptions`. A sheet whose options are still loading shows the app's `Skeleton`, never a spinner.
- **Reused parts:** faces are `FaceView`, and the Recent row is `PeopleShelf`'s row. When's quick ranges are a segmented picker, since one is chosen at a time. Months are a grid of `Corner.small` cells, as in Cleanup's calendar.

### 6.6 The Filters page: widgets

A `fullScreenCover` that opens with the system zoom from the Filters button (`zoomSource`, `UITimeline/Cards.swift:60`), on the page colour (`.pageColor()`).
- **Title:** `.navigationTitle(Filters)` with `.inlineTitle()`.
- **Clear:** the leading item, when filters are set.
- **Edit:** the trailing item. It becomes `ConfirmButton()` ✓ in edit mode.
- **Show N photos:** a floating `.button(.main)` at the bottom that closes the page.
- **In edit mode,** Clear and Show N photos are hidden.

**Sizes.** Every filter is a widget on a 4-column grid. A cell is 57 pt high, with 9 pt gaps. Widgets are the app's cards: `.background(.background.secondary, in: .rect(cornerRadius: Corner.large))`, as Cleanup's `TodayCard` (`FeatureCleanup/OverviewScreen.swift:180`). Value chips inside them are the tag chip (`FeatureDetails/DetailsSections.swift:221-242`), and stars are the details sheet's star row in the accent (`DetailsSections.swift:146`). Sizes are written as columns × rows:

| Size | Grid | Generic content (6.15) |
| --- | --- | --- |
| Tile | 1 × 1 | icon, and the name or the value when set. A toggle toggles; anything else opens the picker |
| Strip | 2 × 1 | name and value; a toggle shows a switch and its count; a list shows its first values as chips |
| Small | 2 × 2 | 4 options with counts |
| Row | 4 × 1 | segments when there are 4 options or fewer, otherwise scrolling chips |
| Medium | 4 × 2 | 6 options in 2 columns |
| Large | 4 × 4 | 12 options and "All…" |

The set of sizes is closed: a new size would touch the resizer, the size labels and the reflow.

**The catalogue today.** Each widget offers its sizes in order of area; tapping the handle steps through them in that order. **Default** is the size a widget gets on first run, when it is added, when it is brought back, and on Reset. The table's order is the first-run layout.

| Widget | Kind | Sizes (by area) | Default | Content |
| --- | --- | --- | --- | --- |
| People (and pets) | multi | Tile, Small, Medium, Large | Small | custom: faces (Small 4 without names, Medium a row of 5 with names, Large 12) |
| When | range | Tile, Small, Medium, Large | Small | custom: years as bars; Large adds the months of the chosen year |
| Places | single | Tile, Small, Medium, Large | Medium | custom: Small 3 countries, Medium 6 places by count in 2 columns, Large countries with their cities |
| Favorites | toggle | Tile, Strip | Tile | generic |
| Photo or video | single | Tile, Strip, Row | Strip | generic (Row: All / Photos / Videos) |
| Archived | toggle | Tile, Strip | Tile | generic |
| Rating | single | Tile, Strip, Row | Row | custom Row: five stars, "at least N" |
| Tags | multi | Tile, Strip, Small, Medium | Strip | generic |
| Camera | single (make, model) | Tile, Strip, Small | Strip | generic |
| Text in photo (OCR, file name, description) | text | Tile, Strip, Row | Row | custom Row: one field with a menu to switch input |
| Albums (in one / not in one) | single | Tile, Strip | Tile | generic |
| Untagged | toggle | Tile, Strip | Tile | generic |

**Using widgets** (outside edit mode):

- Values shown in a widget can be tapped and apply at once: a face, a year bar, a place, a star, a segment.
- Tapping elsewhere on a picker widget opens its full picker (6.5) over the page.
- Active widgets fill with the accent, their contents in `Color.on(rgb:)`, like an active quick filter.
- **Hidden or greyed (#910 and scope):**
  - A widget empty for the whole scope is hidden.
  - One empty because of other filters is greyed.
  - One the scope fixes (Albums inside an album) or doesn't support is hidden on that page.
  - One layout serves every page (owner decision).
- **Long-press** on a widget opens the system `.contextMenu`: Edit Filters, Size ›, Add to or Remove from search bar (greyed when the bar is full), Hide. Dragging on without lifting the finger enters edit mode with the widget already lifted, as on the home screen.

**The layout model.**

- The layout is an ordered list of (widget, size). One deterministic **first-fit packer** places it: each widget, in list order, takes the first cell in reading order where it fits. There is no back-filling beyond that rule; the packer is the only source of positions.
- After every edit, the list is re-sorted into packed reading order. List order, screen order and VoiceOver order are therefore always the same.
- Entries that aren't drawn (an id unknown to this app, a widget gated off by the server or the scope) keep their place after the drawn entry before them; only drawn entries are re-sorted.
- VoiceOver's Move earlier and Move later go to the nearest index that changes the packed order, so a move never does nothing.

**Edit mode** (Edit, the context menu, or a long-press on a quick filter icon):

- **Badges.** Widgets jiggle (±1.1°, 0.26 s, alternating phase; the numbers live in a new `Approved.Search`); there is no jiggle under Reduce Motion. Each widget has a **−** (hide, `minus.circle.fill` in secondary grey, as `BarScreen`) at its top left and, when it offers more than one size, an accent **resize handle** at its bottom right.
  - Badges draw at 22 pt but take touches in a 44 pt area. Where two touch areas overlap, the resize handle wins.
  - A widget's contents move 8 pt further in from the leading edge in edit mode, so that the − never covers its name, at any text size (U13).
  - A tap is a touch that moves less than 10 pt.
- **Widgets are inert while editing.** Their contents do nothing, and tapping a widget does nothing.
- **Moving.** The preview is shown all the way through (owner, 2026-12-05):
  - **Lifting.** A widget lifts after a 0.15 s hold that moves less than 10 pt; moving more than 10 pt before that scrolls the page instead. The lifted copy is 1.06× larger, tilted −1.5° and deeply shadowed, and follows the finger with no lag. An active widget's copy keeps its accent fill.
  - **The gap.** Its place becomes a dashed gap of its size, drawn like the space page's dashed placeholder (`FeatureSpaces/SpacePage.swift:486`). While the widget is lifted, every insertion index is packed, and the gap goes to the index whose landed frame centre is nearest the lifted copy's centre (the copy's centre, not the finger). The gap moves only when the new candidate is at least 16 pt nearer than the current one and has stayed nearest for 100 ms. A widget too wide for the space left in a row therefore lands before or after that row, never in the middle of it.
  - **Reflow.** The other widgets glide to their packed frames on `snappy`.
  - **Autoscroll** runs every frame, even with the finger still, while the finger is within 60 pt of the scroll area's top or bottom: up to 600 pt/s, scaled by how deep the finger is in that zone. The gap is recomputed every frame.
  - **Dropping.** Letting go anywhere, including over the quick bar or the Hidden list, drops the widget into the gap; the copy flies there on `snappy`. A system cancel restores the order from before the drag.
  - **Haptics,** from `UIMotion` (`LintTests` refuses haptics anywhere else): `.dragStart` on lift, `.fastTick` on each gap move and each size snap, `.end` on drop, `.reject` when the quick bar is full.
  - The lifted copy and the gap don't jiggle; every other widget does.
- **Resizing by dragging the handle** (owner, 2026-12-05):
  - **The wanted size** is the start size plus the finger's movement divided by the cell pitch, measured from where the touch began, and corrected for autoscroll. A finger that has moved right by at least half a cell, or by half the room it had to the screen's edge if that is less, and is within 24 pt of the grid's right edge, or past it, counts as 4 columns; without that movement, a widget in the last column could only ever grow to full width. (The handle of a widget in the last column starts about 21 pt from the screen's edge, so half a cell, about 47 pt, is out of a finger's reach.)
  - **The chosen size** is the offered size nearest by distance: √(Δcols² + Δrows²).
    - The current size is favoured by 0.45 of a cell, so the choice changes only once the finger is clearly past a boundary.
    - On a tie, the size in the direction of travel wins.
  - **Reflow.** The widget snaps live and the others reflow on `snappy`. If the new width doesn't fit in the widget's row, the packer wraps it to the next one. The size is still measured from the touch start, so the wrap cannot feed back into it.
  - **Feedback.** A label at the bottom of the screen names the size ("Medium · 4×2"), in Cleanup's hint capsule (`FeatureCleanup/SessionScreen.swift:75`), and the widget being resized has an accent outline.
  - **Scrolling.** Autoscroll works as in moving.
  - **Letting go** keeps the size.
  - **Tap fallback.** A tap on the handle steps to the next size by area, wrapping to the smallest, for anyone who can't drag.
- **Quick filters in the search bar,** at the top:
  - The bar's icons in order, each with −, reordered with the same lift-and-gap rule along one axis. The Filters button itself is fixed.
  - Dragging an icon out of the bar doesn't remove it; − does.
  - **+** lists the widgets that aren't in the bar; every widget can be a quick filter. + and "Add to search bar" are available while fewer than five entries are drawn; otherwise + is hidden and a note reads "Up to five. Remove one to add another."
  - A widget can't be dragged into the bar; its context menu has "Add to search bar".
- **Hidden,** below the widgets: hidden widgets, each with + to bring it back at its default size, appended at the end of the layout. A hidden widget's filter still shows in the field's tokens and stays removable there. Hiding a widget doesn't remove it from the quick bar.
- **The quick filter + list and Hidden reuse the tab-bar settings screen's rows and footer** (`FeatureShell/BarScreen.swift:53-97`): a green `plus.circle.fill` adds, and the five-limit note is its footer, which turns red with `.reject` when an add is refused.
- **Reset Layout…** at the very end, confirmed with `.confirmationDialog`, restores the default widgets, sizes and quick filters.
- Edits register with the page's `UndoManager` (shake, or three-finger swipe).
- **Leaving edit mode:** Done, a tap on empty space, or Escape on a keyboard. Changes are saved at once.

**Kept:** the layout is one value in `AppSettings` (`searchLayout`, a JSON string; the four-edit pattern of `AppSettings.swift:22-104` applies once). There is one per device, for every account *(builder's call: it describes the user's habits, not an account's data)*. Its rules:

- **The value:** `{"v":1,"widgets":[{"id","size"}],"hidden":[id],"quick":[id]}`.
- **An unknown id** (written by a newer app) is kept in place, not drawn, and written back unchanged. A downgrade followed by an upgrade keeps its position.
- **A new id** (in the catalogue but in none of the lists) is placed by its `introduced` rule (6.15):
  - `.shown` appends it at its default size;
  - `.hidden` puts it in Hidden, marked "New".

  Defaults never enter the quick bar.
- **A size no longer offered** is drawn at the nearest offered size by the resize distance (tie: the default). The stored size stays until the user resizes.
- **A widget gated off** by the server or the scope is not drawn and not listed in Hidden. Its position and its quick slot are kept.
- **The quick bar** shows at most five drawn entries. Stored gated entries don't count, so a sixth entry stays stored but hidden.
- **An unknown `v` or unreadable JSON** falls back to the defaults, without overwriting the stored value until the user edits.

This replaces Flutter's "Manage sections" (iOS row 21.4): hiding stays, and collapsing becomes sizes. The people and places sorts stay in their pickers (`SearchSheetPrefs`).

### 6.7 Typing

**Opening it.**
- Tapping the field opens the keyboard. The quick filter bar gives way to a **list panel**: a glass surface above the field, with no dim behind it (4.8). Its sections are `List` sections, and its rows are the Library's rows (icon, title, secondary count; `FeatureShell/LibraryScreen.swift:113-130`), or `AlbumRow` with `PhotoCover` for albums and spaces.
- A **prefix row** in the field's `inputAccessoryView` reads **@ People · # Tags · / Albums · > Actions**; each inserts its prefix, since the iOS keyboard keeps symbols behind "123".
- The round button beside the field becomes "hide keyboard" (chevron down). Hiding the keyboard returns to the bar and keeps the tokens; text typed and not run is cleared.

**The field** holds the scope control (6.8), then one token per active filter, then the text.
- Tapping a filter token selects it; a second tap, Backspace or the VoiceOver action removes it. The system field draws no ✕ on a token. The field's clear button clears the text, never the filters.
- Backspace in empty text removes the last token, the "…" query included, never the scope or a fixed filter (iOS rows 21.1, 21.6).

**Before typing** (empty text), the panel shows:

1. **With photos selected:** "12 selected" and the first four actions (Add to album…, Create album, Add to space…, Share), plus "More actions", which types `>`.
2. **Recent**, with Clear: the last ten searches, each a whole combination ("Anna · Kyoto"), **without a count**.
   - **Tapping one replaces** the current filters and query with it, translated to the current scope by the 6.8 rules; filters that don't translate are dropped with the usual notice.
   - A recent stores its filters and query, not its scope. Two searches with the same filters and query are the same recent; the newer one moves to the top.
   - A recent whose people, places or tags are missing from the loaded options is greyed.
   - Clearing hides the section until there is a new recent.
3. **Recently opened:** the two albums or spaces opened last; tapping one moves the search there (6.8).

**While typing**, the panel shows one list in this order, each part only when it has something:

1. **Top hit:** the best album or space match, once at least 3 letters are typed. A card shows its cover, name, kind and count (`AlbumRow` with `PhotoCover`), with **Search in it** (`.button(.main, small: true)`, 6.8) and, with photos selected, **Add N** (`.button(.secondary, small: true)`). On the page it names, the card reads "You're searching here".
2. **Filters:** up to four matches from the widgets' `suggest` (6.15): people, places (countries and cities), tags, years, decades, months, cameras, media, favorites. Each shows its icon and the count it would leave. Tapping one adds the token and clears the text. A match that would leave nothing is greyed.
3. **Albums & spaces:** the next matches. Tapping a row moves the search there (6.8); with photos selected, it has a small **+ N** button.
4. **Actions:** up to three matches, once at least 2 letters are typed (6.7.1).
5. **Photos that look like "…"**: smart search with the text. The query shows as a "“…”" token. This row is **always** listed once text is typed, even when the text matches a filter exactly, because the user may want photos that look like "Kyoto" rather than photos taken there (owner, 2026-12-05). On a server without smart search the row is greyed with "Smart search is unavailable" and Return does not run it; a restored or recalled search the server cannot run is dropped.

**Return** *(owner, 2026-12-05)*: when exactly one Filters row's name equals the typed text (case and diacritics ignored), Return applies that suggestion, so "Kyoto" + Return filters by the place. Otherwise Return runs "Photos that look like". The row Return will run shows a "return" hint, so the user always sees which one it is, and the other stays one tap away. It is always in view: "Photos that look like" stands below the scrolling list, and an exact match inside the list is scrolled to.

**Prefixes.**
- `@` lists only people (faces, counts), `#` only tags, `/` the scope list (6.8), and `>` every action.
- With nothing selected, `>` also lists **Go to**.
- `SearchState.submit` grows to cover `/` and `>`, so that, as with `@` and `#`, Return never runs smart search on them.

**Fuzzy matching** covers everything in typing and in the album and space pickers.
- **The rule:** split the text into words. Each typed word must match some word of the name, **in any order**, in one of three ways:
  - by prefix;
  - as the end of a number ("24" matches 2024);
  - with **one typo** (a letter missing, extra, wrong or swapped), in words of three letters or more. A typo is never forgiven in a number (2022 doesn't find 2023), and a typo in the first letter needs four typed letters ("jun" doesn't find "Untagged").
- Diacritics and case are ignored. Matches rank by the number of words matched by prefix, then exactness, then count.
- **Examples:** "2024 summer", "sumer 24" and "kyto" find "Summer 2024" and Kyoto.
- This replaces `SuggestionMatcher`'s ranking. Its `@`/`#` scoping and its month and decade rules stay.

**Recents** are kept per account (`ServerCache`, as `KeptPeopleLists`): ten, in one list for every page (owner, 2026-12-05). A search is recorded when it ends or moves to another scope, if it has at least one filter or a text query. Opening a photo doesn't end it. Recents decode missing keys to defaults, so a new filter field never wipes them.

**Counts in the panel come only from what is already loaded** *(builder's call)*: there is no request per keystroke or per recent.
- A filter suggestion's count is the option count from `SearchOptions`.
  - People, and tags during a text query, are narrowed including their own filter, so the count means "together with the ones already chosen".
  - Tags while browsing, places, dates and cameras exclude their own filter, so the count is what switching to that value would leave.

#### 6.7.1 Actions in the field

- **With photos selected** (in the grid during search, or flowing in from outside, 6.10), the actions are those `offeredActions` gives for the page's surface: `.search` on the Library, the page's own surface elsewhere. They include Add to album…, Create album, Add to space…, Share, Favorite, Download, Change date & time, Change location, Archive, Delete, and the rest of More.
  - An action the user may not take isn't listed: role, read-only, or `ActionHooks.can`.
  - Offline, `isDisabled` greys an action out, and a line under it says why: "Offline. This needs your server." (U10).
  - An action nothing in the app runs is not listed at all (U10): greyed, it could give no reason, and nothing the user does would make it work.
- **With nothing selected,** the actions work on the results: "Select all N", "Add all N to an album…", "New album from these N", "Slideshow of these". "Add all" loads every result id; above 5,000, it asks first *(builder's call on the number)*. "Add all N to an album…" is the album picker below, and "New album from these N" the new album's name, on the results; Select all and Go to need no server.
- **Go to** appears with `>` and nothing selected: Settings, Trash, Backup, Map, People, Places, Favorites, Archive, and the Library's other pages. Going there ends the search.
- **Actions that ask for more:**
  - "Add to album…" turns the panel into an album picker: "‹ Add 12 photos to", "New album…", then the albums, narrowed by the typed text.
  - "Create album" turns the panel into a name field, the field of `NewAlbumSheet` (`FeatureAlbums/Pickers.swift:215`): it starts empty, since the typed text found the action; then "with N photos" and **Create**. A name that already exists still creates (the server allows it), and the existing album is listed below to add to instead. To create with the typed text, the album picker's "New album “text”" row does it, and Return runs it.
  - "Add to space…" works like albums, listing only the spaces the user may add to.
  - These pickers use the rows of the existing `AddToSheet` (`FeatureAlbums/Pickers.swift:112`).
- Delete and other destructive actions keep their confirmation. After an action, a toast says what happened, the selection clears, and the search stays.
- **Toasts** are the app's one toast system (`ShellContext.say` / `Toasts`, `UIDesign/Toasts.swift`): a glass capsule at the bottom. While searching, its bottom inset clears the field and the quick bar (a new `Approved.Shell` value).
- **What runs an action:** the existing actions run through `ActionHooks` and `SelectionModel.perform`. The new targets (add to a named album, to a named space, create an album with a name) are three new hooks wired in App (C8).

#### 6.7.2 Typing sources and actions (extensibility)

The panel draws `[TypingSection]` from registered **sources**: `{id, section, prefix?, match(text, context) -> [TypingItem]}`.

- **Sections** are registered with an order: top hit 0, filters 10, albums & spaces 20, actions 30, smart 90. A future Memories source can take 25.
- **The Filters section** is the union of the widgets' `suggest` (6.15), ranked by the fuzzy score.
- **Prefixes** are a registry of `{char, label, sources}`, and the prefix row draws from it.
- **A `TypingItem`** is `{id, title, subtitle, icon, count?, isGreyed, primary: Effect, secondary: [Effect]}`. `Effect` is one of `.addFilter`, `.moveScope(SearchScope)`, `.open(Route)`, `.action(id)` or `.subpanel(id)`.
- **An action** is `{id, title, icon, keywords, target: .selection | .results | .none, isOffered(context), run}`. Selection actions come from `offeredActions`; the results actions and Go to destinations are registered by App.
- Other features register sources and actions through `SearchHooks` in `App/Features.swift` (C7). **Adding a source, action or prefix never edits the panel.**

### 6.8 Albums and spaces: where you search

The server refuses an album together with the Library's spaces and partners (`Cannot use albumId with withSharedSpaces`, `server/src/gallery/services/gallery-search.service.ts:54-56`), and takes one album at a time when browsing (:354). "In an album / not in one" is a different filter and works on the Library. An album or space is therefore **the scope**, never a filter:

- **Picking one** (top hit, a row, `/`, recently opened, a card on the page) pushes its page onto the current tab's stack and moves the search there. The search stays open with the keyboard hidden, and the push has no zoom (C6).
- **The scope control:** on album, space and space-album pages, a `.button(.secondary, small: true)` at the field's leading edge names the scope, with the album or space symbol and a chevron ("Summer 2024 ⌄"). Once filters are set, or at accessibility text sizes, it shows only the symbol and chevron, leaving the field to the tokens; VoiceOver still reads the name. Its symbol and name are in the label colour, the chevron secondary. Tapping it opens typing with `/`. Other pages (Library, person, favorites, and so on) show no scope control; their placeholder says where you are.
- **The `/` list** shows these first, under **Search in, keeping your filters**:
  - "Library" (all your photos), when not already in it;
  - "Back to …", the previous scope, when there is one.

  Then every album and space, fuzzy matched, without the current one.
- **Back** (the page's back button or a swipe) returns to the previous page, and the search returns with it. Filters dropped on the way in come back. Every other filter, added or removed since, carries back as it is now, with people translated as below.
- **"Library":**
  - In the Photos tab, it pops to the tab's root.
  - If the search started in another tab, it switches to the Photos tab and the session moves with it. The tab left **keeps its stack** (a search-only exception to `ShellModel.go`), and "Back to …" switches back to it.
- **People across scopes** *(builder's call, from the server's rules)*. People have to be translated between scopes:
  - **The Library** takes person tokens (`person:<id>`, `space-person:<id>`). **Albums** take bare ids for your own people (the album's people lists name them that way) and `space-person:` tokens for a space's people. Owner pages (person, archive, recently added or taken) take bare personal ids.
  - **A space's people while the spaces list hasn't loaded** are dropped rather than sent.
  - **A space** takes bare ids of its own space people.
  - **Moving into a space** keeps a `space-person:` token of that space (as its bare id) and drops every other person. The app can't tell which space person a personal person is.
  - **Moving out of a space** turns its people into `space-person:` tokens only where they resolve:
    - in an album while browsing;
    - in the Library, or in an album's text search, only when that space is shown in the timeline.

    Otherwise the server returns nothing without an error (`face-identity.repository.ts:382-392`, `viewer-scope.ts:114-122, 261`), so those people are dropped.
  - **A viewer with no timeline spaces** sends plain person ids in the Library (`smart-facet.repository.ts:896-922`).
- **Other filters** carry over unless the scope fixes them (the album filter inside an album).
- **Dropped filters** come back on the way back. When moving, the field says so briefly: "Ben isn't in this space".

### 6.9 List pages

On the Albums, Spaces, People and Places lists, Search searches the list. **List search is not a session:**

- The keyboard opens at once, no ⌘K typing panel or quick filter bar shows, and the table in 6.2 doesn't apply. The `@` panel for owner and member tokens is typing's panel, offering only those.
- Opening an item leaves the list search under it; Back returns to the list still filtered, with the keyboard down.
- ✕, Back on the list page, another tab or read-only mode ends the search: the list comes back with the same sort and scroll position. The round button stays ✕ while typing, since there is no bar to return to.
- A page's own settings (Albums' filter row, People's All · People · Pets, the sort) keep their choice after ✕. Spaces' filter row exists only while searching, so it resets.
- A list search isn't kept for a relaunch.
- An empty list shows its usual empty message, not "nothing matches". A list still loading keeps its spinner and is filtered when it arrives. Nothing matching shows the list's empty state, whose button clears the search and leaves it open.

What each list offers:

- **All lists:** the same field at the bottom, and typing filters the list by fuzzy matching (6.7).
- **Albums:** the page's existing `FilterRow` (All · Mine · Shared, a segmented picker that becomes a menu at large text; `FeatureAlbums/AlbumsScreen.swift:165`), owner tokens from `@`, and the existing sort in its menu (`AlbumSortMode`).
- **Spaces:** a filter row built on `FilterRow`'s pattern (All · Mine · Shared with me), which Spaces doesn't have yet; member tokens from `@` ("with Anna"); and the existing sort (`SpaceSortMode`, `FeatureSpaces/SpacesScreen.swift:175`).
- **People:** All · People · Pets in the same segmented style, sorted by most photographed or by name. Like Albums' row it is always there, searching or not, above an empty list too (U11), wherever the server has pets.
- **Places:** a city is found by its own name or its country's, and shows its country under it while searching.

The existing list models already filter (`AlbumsModel.query`, `SpacesModel.query`, `PeopleModel.search`, `PlacesModel.search`). The field drives them in place of each screen's own `.searchable`.

### 6.10 Selection while searching

- **Every results page is selectable,** including the list pages that aren't today (`ListPhotos.swift:146`). Selecting works as in the Library grid.
- **The selection bar** is the shared `SelectionBar` with the page's actions (C4). Album and space pages use it during search instead of their small bars.
- **Layout.** Selecting replaces the quick filter bar with the selection bar. The field stays and reads "Search or act on 12".
- **A selection made outside search flows in** (the owner's case: select photos, tap search, "add to album"):
  - Selecting hides the tab bar (iOS row 12.1), so the selection bar gets a **search button** on every page that has one: a `BarLabel` item in `SelectionBar` with `magnifyingglass`, like its other items.
  - It opens the typing panel with the selection kept and its actions first (6.7).
  - Closing that search keeps the selection.

### 6.11 Entry points from elsewhere

These are iOS rows 21.7 and 22.2 (search inside a person):

- **Similar photos** (viewer): opens search on the Library with a "Similar to this photo" token (with its thumbnail), set to Photos only. `ViewerAction.similarPhotos` exists but isn't wired yet; 21i wires it.
- **A tag chip** in a photo's details (`DetailsHooks.openTag`): search on the Library with that tag.
- **Search from a person's menu** (`PeopleHooks.search`): search on the Library with that person.

### 6.12 Where the code goes

- **A new `FeatureSearch` module,** added to `modules.json` like `FeaturePhotos` (CoreModel, CoreAPI, CoreREST, GalleryImages, GalleryStrings, UIDesign, UIMotion, UITimeline). It holds the session, the field, the bar, the sheets, the Filters page, the typing panel, and the search `TimelineSource`.
- **Pure logic goes in `CoreModel/Search`,** next to what is already there, so it runs under `swift test`:
  - the widget catalogue (6.15);
  - the layout, packer and edit operations;
  - `searchLayout` reading and writing;
  - the fuzzy matcher;
  - the typing list builder and its registries;
  - recents;
  - the scope stack and people translation.
- **Hooks,** wired in `App/Features.swift`:
  - The shell asks the current page for its scope, its grid and its anchor.
  - `FeatureSearch` asks App to open an album or space page, to run an action through `ActionHooks`, to add to a named album or space, to create an album with a name (C8), and to go to a place.
  - `SearchHooks` lets other features register typing sources and actions (6.7.2).
  - No feature imports another (C7).
- **`SearchCalls`** is created in `App/Features.swift` beside the `ApiCaller`.
- **Shared components move, never copied.** Several parts search needs are internal to other features today: `FaceView` (`FeaturePeople/PeopleViews.swift:13`), `AlbumRow` (`FeatureAlbums/AlbumsScreen.swift:303`), `FilterRow` (`AlbumsScreen.swift:165`), `Skeleton` (`FeatureCleanup/Pieces.swift:162`), the details sheet's star row and tag chip, and `FlowLayout`, which already exists twice (`DetailsSections.swift:247`, `FeatureBackup/AlbumSelectionScreen.swift:200`). They move to `UIDesign` or `UITimeline` (or come in through hooks), and their old features use them from there. `FeatureSearch` never keeps a copy.

### 6.13 Motion

The app's motion language: `UIMotion`'s tokens and `Approved` values. `LintTests` refuses springs, durations and haptics anywhere else, so every number below lives in `UIMotion`. The editing numbers (jiggle, hold, gap delay, autoscroll) go in a new `Approved.Search`. Under Reduce Motion, movement becomes plain fades (`Motion.quick`), with no tilt on the lifted copy (shadow only).

| Moment | Motion |
| --- | --- |
| Search opens | The tab bar slides down as the field and the quick bar rise in its place; the bar's icons settle left to right, `Motion.stagger` apart |
| An icon turns active, a badge changes | The accent fills in; the badge pops on `bouncy` |
| Sheets | System sheet motion |
| Filters page | The system zoom from the Filters button, and back into it on close |
| Edit mode | Jiggle and lift as in 6.6. The gap and the other widgets move on `snappy`; the copy flies into the gap on drop; resizing reflows on `snappy`; the size label fades in and out on `Motion.quick` |
| Typing | The panel rises from the field; sections cross-fade on `Motion.quick` as the text changes; a picked suggestion flies into the field as a token |
| Results land | The dimmed grid fades back over `Motion.base`, as `GridSkeleton` does |

### 6.14 Accessibility

- **Names and values.** Every icon has a name, and quick filters read their values. Widgets expose their values, as adjustable controls where that fits (stars, segments).
- **Edit mode with VoiceOver:**
  - Each widget has the actions Move earlier, Move later, Move to start, Move to end and Hide. Each move is announced ("People, position 3 of 11").
  - The resize handle is an adjustable element: swiping up or down steps through the sizes and announces "Medium, 4 by 2".
  - The quick filter icons have the same actions, without size.
- **Other inputs.** The same custom actions serve Switch Control and Full Keyboard Access (Tab-Z).
- **Large text.** At accessibility text sizes the Filters page uses 2 columns on a phone: Tile 1×1, Strip and Row 2×1, Small and Medium 2×2, Large 2×4. The saved layout doesn't change. The sheets and the typing panel grow with Dynamic Type. Lists of values inside a widget (Places, and the generic Medium and Large) use one column, and a name too long for it shrinks rather than being cut short ("Port…"); counts stay whole (U13).
- **Wide screens** (U12). The Filters page uses its width: as many columns as fit at a phone's spacing (88 pt a column with its gap, 176 at accessibility sizes), four at a time (two at accessibility sizes), up to twelve (`SearchLayout.columns`). An 11-inch iPad has 8 columns upright and 12 on its side, so wide widgets stand side by side. Sizes stay columns × rows and the packer is unchanged; the stored list is re-sorted into the reading order of the screen it was edited on.

### 6.15 The widget catalogue (extensibility)

**Every filter is one `SearchWidget` descriptor** in `CoreModel/Search/SearchWidgets.swift`.

- **The ids.** `SearchWidgetID: String, CaseIterable` holds the stored names. Its only exhaustive switch is `var descriptor`.
- **Everything else iterates.** The quick bar, the Filters page, edit mode, the field tokens, the Filters button badge, the "nothing matches" card, the typing panel's Filters section and `searchLayout` all iterate `SearchWidgetID.allCases.map(\.descriptor)` and never name a widget.
- **The old lists collapse** into it: `SearchMainChip`, `SearchExtraFilter`, `SearchSheetSection`, and the switches in `activeFilterCount`, `extras` and `clear` (C10).
- **`defaultLayout` and `defaultQuick`** sit beside the catalogue.

A descriptor declares:

- **Identity:** `id`; `name`, `shortName` and `icon` (string keys and an SF Symbol from 6.16's list).
- **`kind`:** `.toggle`, `.single`, `.multi`, `.text` or `.range`.
- **Binding to the filters:**
  - `isActive(filters)`, `clear(&filters)` and `tokens(filters) -> [FieldToken]`;
  - for list kinds, `options(SearchOptions) -> [WidgetOption]` (id, label, count, image?), `selected(filters)` and `select(option, &filters)`;
  - `countWithout(options)`, for "nothing matches".
- **Sizes and content:**
  - `sizes: [WidgetSize]`, in order of area; `defaultSize`;
  - `content: .generic | .custom([WidgetSize: View])`. A size with no custom view uses the generic one (the size table in 6.6);
  - `picker: .generic | .custom(View)`.
  - `searchable: Bool`: true for any list whose options grow with the library. The picker then gets the search field and fuzzy matching (6.5), whether generic or custom. It is false for fixed short choices and toggles.
- **Quick bar:** every widget can be a quick filter. An optional `activeIcon(filters)` draws its active state (People's face); otherwise the icon fills with the accent.
- **Availability:**
  - `availability(wholeScope:current:) -> SearchSectionState`, for #910;
  - `fixedBy(scope)` (default: `scope.fixedSections`) and `supports(scope)`; either one hides the widget on that page;
  - `requires(SearchServer) -> Bool`.
- **`introduced`:** `.shown` or `.hidden` (6.6 "Kept").
- **Typing:** `suggest(text, options, words, filters) -> [TypingItem]`, for the typing panel's Filters section; `words` are the reader's localized words, `filters` the current ones.
- **Accessibility:** `accessibilityValue(filters)` and an `adjustable` hint.

**Adding a widget touches exactly five things:**

1. a `SearchFilters` field, decoded with a default when missing;
2. its `SearchParams` mapping;
3. its `SearchOptions`/`SearchAvailability` dimension, if it has counts;
4. the descriptor and any custom views;
5. strings in English and the nine locales.

It never touches the packer, persistence, edit mode, the quick bar, the typing panel, the token field or the badge.

**Server gates fail closed.**
- If `requires` is false, or the options answer lacks the widget's dimension, the widget is hidden. This differs from today's "unknown availability shows", which is right only for dimensions every supported server has.
- `SearchServer` gains `features: Set<String>`, parsed from capabilities, so a new gate adds no field.

**Catalogue test (`swift test`):**
- ids are unique and stable;
- `defaultSize` is in `sizes`, and `sizes` is sorted by area;
- every string key exists in `en.json`;
- every widget has an icon from 6.16's symbol list;
- `clear` makes `isActive` false;
- every `.multi` widget, and every `.single` widget whose options come from the server's lists (not a fixed enumeration), is `searchable`, so a new list can't ship without search.

A `Mirror` over `SearchFilters` fails for any stored property that no descriptor binds.

How future widgets fit:

| Widget | Fits as |
| --- | --- |
| aspect ratio, people count | `.single`, generic segments |
| lens | `.multi`, generic list |
| screenshots, duplicates | `.toggle` |
| map area | `.custom` at Medium and Large, generic Tile |
| a widget needing a new server dimension | `requires` |
| a widget only some scopes support | `supports` |

### 6.16 Design language

Search adds no styles of its own. It uses `UIDesign`, `UIMotion`, the system's components, and the components listed in 6.12. Where the mockup shows something else (7.3), this table wins.

| Aspect | Rule |
| --- | --- |
| Colour | The accent (`.tint`, the user's choice; `UIDesign/Theme.swift`) for every active, chosen or handle state. Contents on accent fills use `Color.on(rgb:)`, so they read on every accent and in dark mode. Red is only for destructive actions (`ButtonKind.destructive`). Secondary text is `.secondary`. Pages and lists use `.pageColor()` |
| Corners | `Corner.small` for chips and month cells, `Corner.medium` for covers and thumbnails, `Corner.large` for widgets and cards. Capsules for bars, buttons, the count and toasts |
| Surfaces | Glass only on the field, ✕, quick bar, count capsule and typing panel, added to section 5's measured list. Widgets use `.background.secondary`. Everything turns solid under Reduce Transparency. No dim or blur of our own over the grid |
| Buttons | `.button(.main / .secondary / .destructive, small:)`. A sheet's ✓ is `ConfirmButton()`. Clear is the leading item of sheets that apply at once, and of the Filters page |
| Type | The count: `.headline`, monospaced digits. Widget names: `.footnote.weight(.semibold)`. Values and counts: `.caption` / `.footnote` in `.secondary`. Rows: `.body` with a secondary count, as the Library's rows. Faces as the People page. Toasts: `.subheadline.weight(.medium)`. The prefix row: `.subheadline.weight(.medium)` |
| Symbols | People `person.crop.circle`, pets `pawprint`, When `calendar`, Places `mappin.and.ellipse`, Tags `tag`, Untagged `tag.slash`, Camera `camera`, Rating `star` / `star.fill`, Favorites `heart` / `heart.fill`, Archived `archivebox`, Photo or video `photo` / `video`, Albums `rectangle.stack`, Spaces `person.2`, Text `text.viewfinder`, the Filters button `line.3.horizontal.decrease` (`.circle.fill` when active), Recent `clock`, "Photos that look like" `magnifyingglass`. Not `sparkles`, which is Cleanup's, and not `clock.arrow.circlepath`, which is Memories'. Each widget's descriptor names its symbol (6.15), and the catalogue test checks it against this list |
| Placement | Bottom items use `SelectionBar`'s insets (20 pt, `Approved.Selection.barWidth`). Toasts sit at the bottom via `Toasts`. Titles are inline in sheets and covers. Empty states use `EmptyMessage` or `ContentUnavailableView`. Failures use `Notice(.problem)` |
| Editing lists | The quick filter + list, Hidden and the five-limit footer use `BarScreen`'s rows and footer. Reset uses `.confirmationDialog` |
| Motion and haptics | Springs `snappy` / `bouncy`, stagger `Motion.stagger`, fades `Motion.quick` / `Motion.base`, editing numbers in `Approved.Search`. Haptics are `.dragStart`, `.fastTick`, `.end`, `.reject` and `.confirm`, all from `UIMotion` |

## 7. Where it is in the mockup

All references are to [`mockups/2026-12-05-ios-search-design.html`](./mockups/2026-12-05-ios-search-design.html), by phone id, and by JS function or CSS class (search the file for the name). Each phone is built by `mount(id, mk({…}))` at the end of the script, and `mk` holds the starting state. The data and catalogue are `F` (widgets: kind, sizes by area, `def`), `SPAN`, `SZN`, `DEF_TILES` and `DEF_QUICK`.

### 7.1 Map

| Spec | Phone · how to get there | Code |
| --- | --- | --- |
| 6.1 field, ✕, quick bar, placeholder | `#live` (opens already searching) | `view`; `.field`, `.closeb` |
| 6.1 page stays (cover, title) | `#n2` | `backdrop` |
| 6.1 long-press an icon → edit | `#live` → hold an icon 0.55 s | `pointerdown` (`lp`) |
| 6.3 count capsule | `#live`; `#n2` ("matches") | `backdrop`; `.count`, `.count.pg` |
| 6.3 count menu: Show (Years / Months / All) and Sort | `#live` → tap the count → Months or Years; `#n2` → tap the count | `countMenu`, `capLabel`, `overview`; `.cmenu` |
| 6.3 nothing matches | `#live` → person → Ella; pin → South Africa ▾ → Cape Town | `view` (`.empty`) |
| 6.4 Filters button and badge | `#s2` → Show N photos (badge 2) | `bar`; `.qb .n` |
| 6.4 active icon, People face | `#s1` → ✓; `#live` → person → two faces → ✓ | `bar`; `.qb.on`, `.qb .face` |
| 6.4 toggle quick filter | `#live` → sliders → Edit → + → Favorites → Done → Show | `quick` action, `tog` |
| 6.5 sheet, header, detents | `#s1`; tap the grabber | `picker`; `.sheet`, `.sh` |
| 6.5 People | `#s1` | `picker` (people branch); `.pgrid`, `.pp` |
| 6.5 When | `#live` → calendar → ▾ months | `picker` (when branch); `.ranges`, `.mgrid` |
| 6.5 Places | `#live` → pin; type "lis" | `picker` (places branch) |
| 6.5 generic picker | `#live` → sliders → tap Camera or Tags | `picker` (generic list) |
| 6.5 searching a picker's list | `#live` → sliders → tap the Tags title → type "kyto"; Camera → "x100"; pin → "lisbn" | `picker` (`srch`, `searchable` in `F`, `fuzzy`); `focusin` grows the sheet |
| 6.6 page, Clear, Edit, Show N | `#s2` | `center`; `.center`, `.showb` |
| 6.6 sizes, defaults, first-run layout | `#s2` | `F`, `SPAN`, `SZN`, `DEF_TILES`; `.wg` |
| 6.6 content per size | `#s2`; resize in `#s3` to see the others | `widget` |
| 6.6 picking inside a widget, active fill | `#s2` → tap a face, a bar or a star | `widget`, `val` action; `.w.on` |
| 6.6 packer, reading order | `#s3` | `pack`, `packedOrder` |
| 6.6 edit mode: jiggle, −, handle, 44 pt areas | `#s3` | `widget` badges; `.jig`, `.bdg`, `.bdg::after` |
| 6.6 move: hold, lift, gap, reflow, autoscroll, fly in | `#s3` → hold a widget, then drag | `begin`, `lift`, `updateGap`, `loop`, `placeGhost`, `end`; FLIP in `render`; `.ghost`, `.w.ph` |
| 6.6 resize by handle, size label | `#s3` → drag the blue handle (or tap it) | `resizeStep`, `resize` action; `.rzpill`, `.w.rzon` |
| 6.6 hide, Hidden, restore at default | `#s3` (Untagged is hidden) | `hide`, `unhide` actions |
| 6.6 quick filter row editing, limit note | `#s3`, top row; the note: `#s3` → + → add one | `center` (`.qedit`), `qrm`/`qmenu`/`qadd` |
| 6.6 Reset Layout, leaving edit mode | `#s3` → bottom; tap empty space; Escape | `resetAsk`/`reset`; click handler; `keydown` |
| 6.7 dim, panel, prefix row, hide keyboard | `#type`, `#t1` | `typedView`, `keyboard`; `.tdim`, `.cmd`, `.qt` |
| 6.7 before typing | `#t1`; `#t3` | `cmdPanel` (empty branch); `RECENT` |
| 6.7 section order | `#t2` ("kyo": top hit, filters, looks like); `#type` → "summer" (albums & spaces), "add" (actions) | `cmdPanel` (default branch) |
| 6.7 top hit | `#n1`; `#n2` → field → "summer" | `topHit`; `.top` |
| 6.7 filter suggestions | `#type` → "anna", "jun" | `filterHits`, `sugRow` |
| 6.7 album rows with + N | `#type` → 12 photos selected → type "summer" | `albRow`; `.mini` |
| 6.7 prefixes | `#type` → prefix row | `cmdPanel` (prefix branches); `pfx` action |
| 6.7 fuzzy matching | `#n1` ("2024 sumer"); `#type` → "kyto" | `words`, `ed1`, `wordHit`, `fuzzy`, `albHits` |
| 6.7 Return → smart search | `#t2` → search key | `ret`, `smart` |
| 6.7 tokens, Backspace | `#t4`; `#type` → add Anna → Backspace on a hardware keyboard (the drawn ⌫ doesn't remove tokens) | `typedView`, `rm`, `keydown` |
| 6.7.1 actions | `#t3`; `#t4` | `ACT_SEL`, `actRes`, `NAV`, `allActs`, `actRow`, `runCmd` |
| 6.7.1 album picker, create | `#type` → 12 selected → Add to album… / Create album | `cmdPanel` (modes), `toAlbum`, `doCreate` |
| 6.7.1 toast | any action | `toast`; `.toast` |
| 6.8 scope control | `#n2` | `scopePill`; `.scope` |
| 6.8 `/` list | `#n3` | `cmdPanel` (`/` branch) |
| 6.8 moving, Back, Library | `#n1` → Search in it; `#n2` → ‹; `#n3` → Library | `goto`, `back`, `toLibrary`, `pageOf`; `.backb` |
| 6.10 selection flowing into typing | `#type` → "12 photos selected" | `#selctl` (stands in for selecting) |

### 7.2 In the spec, not shown in the mockup

These have no visual reference, so the builder follows the text:

- **6.1:** the Search tab acting as a button, the tab bar hiding, the system field, ✕ ending the search, the memory lane hiding.
- **6.2:** the session, its navigation table and restoration.
- **6.3:** the busy and failure states, the sort menu, the "Clear filters" fallback, warm-up, relevance order (the scrubber's position bubble; the mockup has no scrubber).
- **6.4:** greyed and hidden icons, VoiceOver values.
- **6.5:** the People recent row and sort menu, the Places sort, the custom date range, skeletons, space people, the Text picker's three inputs.
- **6.6:**
  - the widget context menu;
  - haptics and undo;
  - #910 states (only dimmed faces are shown);
  - a hidden widget's token in the field;
  - the 2-column layout for large text;
  - the wider grid on iPad (U12).
- **6.7:** greyed recents, per-account recents, diacritic folding (`words` doesn't fold), ranking by exactness then count, the token fly-in.
- **6.7.1:** "Add to space…" as a picker (the mockup only toasts), the Delete confirmation, the "Add all" prompt above 5,000, the full Go to list.
- **6.8:** people translation and its notice, the Library jump across tabs, swipe back.
- **6.9:** all of list search.
- **6.10:** real selection in the grid, the selection bar and its search button.
- **6.11:** all entry points.
- **6.13:** most motion; only the jiggle, lift, reflow, fly-in and sheet are shown.
- **6.14:** VoiceOver and keyboard actions.

### 7.3 Where the mockup differs from the spec (the spec wins)

- **When's quick ranges** read This month / This year / Last year in the mockup. The spec has Today, This week, This month, This year.
- **✕** in the mockup clears the filters and stays in search. In the product, ✕ ends the search.
- **"Create album"** in the mockup clears the typed text, and the name is typed afterwards. The spec names the album with the text already typed.
- **Long-press on a widget** in the mockup enters edit mode with the widget lifted, with no context menu.
- **Tokens:** tapping one removes it at once. In the product, a tap selects it, then a second tap removes it.
- **#910 greying:** the Places list and When's years never grey zero options in the mockup. The 7.1 "nothing matches" path depends on that.
- **Quick icons** reorder by swapping as the finger passes over one, not by the lift-and-gap rule.
- **Generic Small and Medium** (Tags) show chips without counts, and Medium shows 5 rather than 6 in 2 columns.
- **The Text picker** is a list of words with counts, not three inputs.
- **Tapping a recent** replaces all filters but doesn't translate people across scopes.
- **Actions** other than adding to an album or creating one leave the selection in place.
- **Look (6.16 wins):** the mockup uses system blue (the product uses the user's accent), a sliders icon and a red badge on the Filters button (product: `line.3.horizontal.decrease`, accent badge), sparkles for "looks like" (product: `magnifyingglass`), a dark scope pill (product: `.button(.secondary, small: true)`), a toast at the top (product: `Toasts`, at the bottom), the count capsule where the title draws (product: 6.3), a dim behind the typing panel (product: none), its own sheet header and search box (product: 6.5), and 20 pt widget corners (product: `Corner.large`).
- **Widget contents and the scope control** are hand-drawn HTML in the mockup. The product uses system materials, the system field, SF Symbols and haptics.
- **Mockup-only:**
  - the counts and the formula behind them;
  - all data lists, including only 10 people where Large shows 12;
  - month suggestions fixed to 2025;
  - the fixed "Recently opened";
  - coloured squares in place of photos;
  - the phone chrome;
  - the drawn keyboard.
- **Layout numbers** in the mockup are a reference, not a requirement: the field 46 pt high, 30 pt from the bottom; the quick bar 50 pt with 44 pt icons; the sheet at 56% and 88%; the panel above the field; the toast under the count capsule; the size label 34 pt from the bottom. The builder takes the system's metrics where they exist.

## 8. Compatibility

| Server | What search shows |
| --- | --- |
| Gallery with `searchOptions` | Everything above |
| Older Gallery (no `/search/options`) | Option lists without counts or cities (`SearchCalls.suggestions`); widgets show values without counts; "nothing matches" offers only "Clear filters"; cities load per country |
| Stock Immich | `SearchParams.upstreamOnly()`: no space scopes, no space people, no fork filters. Widgets that `require` them are hidden (6.15, fail closed) |

`SearchServer` is read each time a search starts (`SearchCalls.capabilities`). A missing capability hides the control and never errors (CLAUDE.md rule 6).

## 9. Tests

- **`swift test` (CoreModel):**
  - **The catalogue test** (6.15).
  - **The packer.** Positions for each first-run layout. Packed reading order after each edit. A wide widget never lands mid-row.
  - **Gap selection.** The nearest landed centre wins, with the 16 pt and 100 ms hysteresis. A drop with no gap move between events gives the same layout as the gap showed.
  - **Resize.** A Strip in column 3 reaches Row. Large shrinks to Small. The right-edge rule, the tie in the direction of travel, and the current-size bias.
  - **`searchLayout`.** Unknown ids are kept, new ids are placed by `introduced`, a size no longer offered maps to the nearest, gated entries keep their slot, a bad JSON doesn't overwrite.
  - **Fuzzy matching.** Word order, year endings, one typo, diacritics, ranking.
  - **The typing list** for each state: empty with and without a selection, each prefix, the top hit, "you're searching here", greyed recents.
  - **Recents.** Ten, de-duplicated, per account, decoding with missing keys.
  - **The scope stack.** Push, back, Library, dropped and restored filters, people translation per the 6.8 rules.
  - **`SearchParams`** for every page scope (the existing tests extend).
- **XCUITests in `Bench/Drive`:**
  - **Every scope page** (Library, album, space, person, favorites): open search, set a quick filter, check the total changes, and **scroll up and down** (results, with a sheet at half height, after closing). Close, and check the page and its scroll position came back.
  - **The Filters page:**
    - pick in a widget;
    - hold and drag a widget, checking the gap and the landed position;
    - drag a handle to a bigger size and back;
    - hide and restore;
    - Reset Layout;
    - relaunch, and check the layout was kept;
    - the VoiceOver move and size actions.
  - **Typing:** recents; `@`; `/` then an album and back, with the filters kept; an action on a selection.
  - **A selection made outside search,** taken into the field.
- **Screens** are checked with `tools/drive.sh` screenshots against the mockup before a slice is called done (owner rule): mid-drag and mid-resize included.
- **The recorded search contracts** keep running.

## 10. Slices

### 10.1 What changes in the iOS spec's slice 21

The rows still apply as behaviour, except:

- 21.1's "Search tab" is a button (6.1), and its Backspace rule covers every token, not only the query (6.7);
- 21.4's "collapse" becomes widget sizes (6.6);
- 21.2's quick ranges are as 6.5.

### 10.2 This document's slices

| # | Slice | Done when |
| --- | --- | --- |
| 21a | **Results in a page's grid** (spike, then real): a search `TimelineSource` fed by buckets, smart pages and metadata pages (grouped into months), local rows by remote id, remote rows for unsynced results that the viewer fetches; warm-up | The Library grid shows a fixed set of filters' results, with an unsynced space photo opening in the viewer; Years/Months/All and the scrubber work on it |
| 21b | **Search where you are:** the C2 check; the session on the current page without switching tabs; the system field, ✕ and placeholder; scope per page and the person page's fixed person; count and sort; busy and failure; ✕ restoring the page; the memory lane hiding; saving and restoring with the scene; the back order; read-only | XCUITests: open and close on each scope page, with the stack and scroll position kept and scrolling working throughout; a search survives the app being killed |
| 21c | **The widget catalogue** (6.15) replacing four of the five lists, with the catalogue test; the shared components move to `UIDesign`/`UITimeline` (6.12) | All existing CoreModel search tests pass on the catalogue; the `Mirror` test is green |
| 21d | **Quick filter bar and pickers:** People (with its recent row and sorts), When, Places, Tags, and the generic picker; toggles; active states and badges; #910. Also **relevance order** (6.3), added after 21b: the scrubber's position bubble, no year marks, Years and Months greyed out and restored | Each picker filters live with counts; ScrollTests pass with a sheet open; under Most relevant the scrubber reads "N of M" and Years/Months are disabled (XCUITest) |
| 21e | **The Filters page:** the packer and reading `searchLayout`; every widget at every size (generic and custom content), picking inside widgets, opening pickers, searching their lists, Show N photos, Clear, "nothing matches" | Every filter in the parity tables is reachable; screenshots match the mockup |
| 21f | **Edit mode and the saved layout:** the context menu; hold-to-lift with the gap rule, autoscroll, fly-in and cancel; resizing by the handle with the snapping rules; haptics; hiding, restoring and Reset; quick filter arrangement; undo; VoiceOver, Switch Control and keyboard actions; large-text columns; writing `searchLayout` with its versioning rules | The 6.6 rules are covered by the unit tests in section 9; edit XCUITests pass; drive.sh screenshots mid-drag and mid-resize match the mockup |
| 21g | **Typing:** the panel, the prefix row and registries (6.7.2), tokens, the fuzzy matcher, recents, the sections, the top hit, Return | Matcher and list unit tests; typing XCUITests |
| 21h | **Albums and spaces as scopes:** the scope control, the `/` list, pushing without zoom, Back and Library keeping the filters, people translation, dropped-filter notices, the Library jump keeping the other tab's stack | Library → album → space → back → back keeps the filters (XCUITest); people translation unit tests |
| 21i | **Actions and entry points:** selection actions, results actions, Go to, the album and space pickers, creating with the typed name, the three new hooks (C8), toasts; selection on every results page (C4); the selection bar's search button; similar photos (wiring `ViewerAction.similarPhotos`), tag chip, person menu | Each action runs through the hooks; gated actions are absent for a viewer; select in the Library, tap search, add to an album; the three entry points open the right search |
| 21j | **List search:** Albums, Spaces, People and Places with the bottom field, scope bars, tokens and their existing sorts | Each list filters with fuzzy matching; existing list behaviour is unchanged |

Each slice adds its strings to `i18n/gallery/en.json` and the nine locales, reusing existing search keys where they fit, and updates `HANDOVER.md`.

## 11. Risks

- **Remote rows (21a)** are the deepest change: grids, thumbnails and the viewer all assume local rows. If remote rows prove too costly, the fallback is local rows only, plus a "N more not on this phone yet" line, decided with the owner after the spike.
- **The Search button (C2)** may fight the TabView. The fallback is a button outside its selection (6.1).
- **The system field (C9).** If `UISearchTextField` can't host our token controls well, the builder raises it with the owner before building a custom field, since 4.8 asks for the system's.
- **Fuzzy matching noise.** One typo on short words matches too much. The three-letter floor and the ranking are tuned on the real library during 21g.
- **Filters page density on small phones** (iPhone SE size). The 4-column grid stays, widgets keep their sizes, and the page scrolls.

## 12. Decisions

| # | Question | Decision |
| --- | --- | --- |
| S1 | Where does search live? | **Owner, 2026-12-05:** on the current page, with the field at the bottom |
| S2 | Quick filters as icons or with names? | **Owner, 2026-12-05:** icons only |
| S3 | One layout everywhere, or one per page? | **Owner, 2026-12-05:** one layout everywhere |
| S4 | Is an album or space a filter or a scope? | **Owner, 2026-12-05, after hearing the server's limit:** a scope; picking one moves the search there with the filters |
| S5 | Typing | **Owner, 2026-12-05:** ⌘K style, with recents, fuzzy matching in any order, the web's prefixes, actions on the selection, and a top hit with Search in it and Add N |
| S6 | Can a selection made before searching be acted on from the field? | **Owner, 2026-12-05** ("you've selected a bunch of photos, you click on the search thing and then there's … add to album"): yes, through a search button in the selection bar |
| S7 | How editing feels | **Owner, 2026-12-05:** dragging previews the move as it happens; resizing is by dragging the handle to the size wanted, not by tapping. Adding widgets later must be easy |
| S8 | Searching inside a filter | **Owner, 2026-12-05:** "everything that can have a list of things should be searchable": tags, cameras and every other growing list get a search field |
| S9 | Recent searches: one list, or one per page? | **Owner, 2026-12-05:** one list for every page |
| S10 | Return on an exact match ("Kyoto") | **Owner, 2026-12-05:** Return applies the exact match, but "Photos that look like" stays listed so a CLIP search is always one tap away |
| S11 | Look and feel | **Owner, 2026-12-05:** follow the app's design language: reuse existing components, the same placements, type and tokens (6.16) |
| S12 | Years/Months/All while searching | **Owner, 2026-12-05:** no row, since it takes screen space; the choice moves into the count capsule's menu, next to the sort |
| S13 | The scrubber under relevance order | **Owner, 2026-12-05:** dates make no sense there; the scrubber shows position ("120 of 412"), and Years and Months are greyed out until sorting by date again (6.3) |

Calls made while writing, for the owner to check:
- what navigation does to the session (6.2 table);
- people translation and the Library jump keeping the other tab's stack (6.8);
- counts only from loaded options, and none on recents (6.7);
- one widget layout per device, for every account (6.6);
- "Add all" asking above 5,000 (6.7.1);
- a page without a scope sending Search to the Library (6.2);
- Tags not among the default quick filters (6.4);
- the editing rules' numbers (0.15 s hold, 10 pt, 16 pt and 100 ms for the gap, the 0.45 cell resize bias, a 60 pt autoscroll zone).

## 13. Open questions

None. O1 and O2 were decided as S9 and S10.

## 14. Left to the builder

- the view structure inside `FeatureSearch`, and how the session is injected;
- exact spacing, and sheet heights in points;
- the jiggle implementation;
- the "Add all" threshold;
- ranking weights;
- how remote rows are represented in `IndexSnapshot`, within 21a's constraint that the viewer fetches them;
- the generic content's exact drawing at each size, within the size table.
