# Customizable Collections page (native iOS and Android)

Discussion #1425, part 2. Brainstormed with the owner on 2026-12-15. Branch `feat/1425-custom-collections`, worktree
`../gallery-1425`. Mockups are in `.superpowers/brainstorm/17142-1797293819/content/` (gitignored, local only).

## Why

On the native apps, the Collections page (the Library tab) is a fixed stack of shelves. The reporter uses Pinned more than
anything else, yet its tiles are the smallest on the page. They asked to resize, reorder and hide sections the way the
Filters page already lets you arrange its widgets. The owner went further: every pinned thing should be a widget of its own
that can be resized and moved.

The owner also asked for two things about how this is built:

- The widget grid becomes **one abstraction that both the Filters page and the Collections page use, with no new bugs on
  Filters**.
- **Adding a section later should be easy.**

## Goals

- The Collections page becomes a grid of widgets. It uses the Filters page's grid (4 columns on a phone, more on a wide
  screen, 2 at accessibility text sizes), the same sizes and the same editor: drag to move, a resize handle, hide, Hidden,
  Reset layout, undo, and VoiceOver/TalkBack actions.
- Each section is a widget: Pinned row, Albums, Spaces, Favorites, Videos, Recently added, People, Places, Memories.
- A pin can leave the Pinned row and become a widget of its own, at any of five sizes. At medium and large it shows a
  mosaic of its latest photos.
- **A page the user has never touched looks exactly as it does today.** Every change after that is the user's.
- Both iOS and Android get it, with the same behaviour and the same stored layout structure.
- One grid engine per platform, used by both pages. Adding a section is a short, fixed checklist (see "Adding a section").

## Non-goals

- The People icon on a Space page (part 1 of the discussion).
- The Flutter app and the web app.
- Syncing the layout across devices or through the server. There is no server change at all.
- Arranging the plain list of pages (Recently taken, Archive, Trash, Shared links, Partners, Folders, On this device,
  Cleanup, Backup). It stays a fixed list below the grid.
- Making iOS and Android agree on whether Albums and Spaces are shown. Each platform keeps its current rule (see Defaults).
- More than 12 pins (see "Pins and the Pinned row").
- Replaying `search_layout.json` in the iOS app. It stays `Pending` in `FixtureCoverageTests`.

## Anti-goals

- After the update, the first launch looks different from today. That counts as a failure even if everything else works.
- A second editor appears and drifts away from the Filters page's editor.
- Anything changes on the Filters page that a user can see, or `searchLayout` reads or writes differently. Its stored text
  must stay byte-identical.
- A pin disappears without warning. Pinning must always land somewhere the user can see.
- A pin is lost because of something this feature did.

## Approaches considered

1. **Share the Filters grid between both pages (the owner's pick).** The packer, the layout editing rules, the editor and
   the edit gestures and accessibility become generic over the widget id, and move to modules both features may import.
   Filters and Collections each describe their widgets to the engine. One editor means one set of edge cases. The cost is
   that the Filters page is refactored underneath, and its tests must stay green throughout.
2. Copy the editor into the library feature. Faster to start, but each platform ends up with two editors that drift apart,
   and every fix has to be made twice.
3. System reorder lists plus a size menu. Sections can only stack on top of each other, so nothing sits side by side.
   Rejected, because it cannot put a 2×2 Favorites next to People.

Order of work: iOS first, then Android. One PR covers both at the end, with screenshots and screen recordings of both apps.

## How it works today

### iOS (`gallery-ios/`)

**Collections page**
- `Sources/FeatureShell/LibraryScreen.swift` draws the `LibraryShelf`s first, then the grouped `LibraryRow` list. The
  content is capped at `maxWidth: 1100`.
- `App/Registry.swift:117` (`shelves`) creates the shelves in this order:
  1. `PinnedRow`
  2. `AlbumsShelf` (`place: .albums`)
  3. `SpacesShelf` (`place: .spaces`, only with the `sharedSpaces` capability)
  4. `QuickTiles`
  5. `PeopleShelf`
  6. `PlacesOnShelf`
  7. `MemoriesShelf`

  A shelf that has a `place` is shown only while the tab bar doesn't show that place (`LibraryShelf.shown`). The check runs
  on every draw.

**Pins**
- `Sources/FeatureLibrary/Pins.swift` stores each pin as the JSON text of its `Route` in `AppSettings.libraryPins`. The
  list belongs to one account (`libraryPinsOf`, `AppSettings.pins(of:)`).
- At most 12 pins (`Pins.most`). The default is `[.photoList(.favorites)]`. `read` keeps only the first 12.
- They are saved through `App/LibraryWiring.swift:23` (`setPins`).
- `PinnedRow` (`Sources/FeatureLibrary/LibraryViews.swift:96`) draws 86 pt squares in a sideways scroller. Each pin has
  a context menu (Move earlier, Move later, Unpin), and a "+" card at the end opens `PinSheet`.

**Quick lists**
- `QuickTiles` draws `LibraryModel.quick = [.favorites, .videos, .recentlyAdded]`.

**Long-press menus inside shelves**
- People faces have their own menu (`FeaturePeople/PeopleViews.swift:500`). Find any other item with a menu of its own
  while building; the same rule applies to it.

**The Filters engine**

| What | Where |
|---|---|
| Widget ids: `SearchWidgetID` is a closed `CaseIterable` enum. The descriptor `SearchWidget` mixes layout facts (`sizes`, `defaultSize`, `introduced`, `name`, `icon`) with search behaviour. `WidgetEntry` is `(SearchWidgetID, WidgetSize)`. | `CoreModel/Search/SearchWidgets.swift` |
| `WidgetSize` (`tile 1×1`, `strip 2×1`, `small 2×2`, `row 4×1`, `medium 4×2`, `large 4×4`) | same file |
| `PackedWidget`; `span(columns:)` (the 2-column mapping); `drawnSize`; `SearchLayout` (stored as `{v:1, widgets, hidden, quick}`, with `isNew`, `isReadable`, `isEdited`, `original`); `drawn`, `hiddenIds`, `columns(width:gap:isLargeText:)` (up to 12); `pack` (first-fit); `inPackedOrder` | `CoreModel/Search/SearchLayout.swift` |
| `arrange`, `move`, `resize`, `nextSize`, `hide`, `restore`, `reset`, the four VoiceOver moves, the quick-bar operations, `GridGeometry` (uniform `pitchY = cell + gap`), `GapChooser`, `resized`, `Autoscroll` | `CoreModel/Search/SearchLayoutEditing.swift` |
| `LayoutEditor` (`@Observable`; saves on every change; one `UndoManager` step per change) | `FeatureSearch/LayoutEditor.swift` |
| `HoldTracker`, `FrameTicker`, `EditGestures`, `Jiggle`, `EditBadge`, the `announce` helper | `FeatureSearch/FiltersEditing.swift` |
| `WidgetGrid` (`Layout`, uniform rows: `cell` high), `WidgetCard`, `EditingWords`, `QuickEditRow`, Hidden and the Reset row | `FeatureSearch/FiltersPage.swift` |
| `AddRow`, `LimitNote`, `DashedOutline` | `UIDesign/Arranging.swift` (shared already) |

**Module rules** (`gallery-ios/modules.json`, enforced by `swift test`)
- `UIDesign` may import only `GalleryStrings` and `UIMotion`, not `CoreModel`.
- `FeatureLibrary` and `FeatureSearch` may not import each other.

**Tests**
- `Tests/CoreModelTests/SearchLayoutTests.swift`, `SearchLayoutEditingTests.swift` and `SearchWidgetsTests.swift`.
- `Bench/Drive/FiltersEditTests.swift` and `FiltersPageTests.swift`, run on the simulator through `tools/grid-tests.sh`.
- Screenshots: `tools/drive.sh`.

### Android (`gallery-android/`)

**Collections page**
- `feature/library/.../LibraryPage.kt:107` draws, in order: the pinned row; one lead shelf; quick tiles, people, places and
  memories; then the rows.
- The lead shelf comes from `leadShelf` in `LibraryOrder.kt`: Albums if the dock lacks it, otherwise Spaces if the dock
  lacks it, otherwise nothing. It is recomputed on every draw.

**Pins**
- `Pins.kt`, `PinnedRow.kt` and `PinGroup.kt` mirror iOS.
- `AppSettings.libraryPins` / `libraryPinsOf` live in `core/api/.../AppSettings.kt`.
- `Pins.read` keeps only the first `MOST = 12`.
- Routes are encoded with kotlinx serialization, so pin texts differ from iOS's.

**The Filters engine**
- `core/rest/.../search/SearchLayout.kt` holds the same model as iOS. It is immutable and returns a copy on each change.
- `feature/search/.../LayoutEditor.kt` saves on each change. **Undo works only for Hide and Reset, through a toast** (there
  is no general undo).
- `FiltersEditing.kt` holds `EditGestures`, `liftingWidgets`, `HideBadge`, `ResizeHandle`, `SizePill`, `LiftedCopy`,
  `QuickEditRow`, `AddRow`, `LimitNote`, `ResetRow`, `WidgetMenu`, `editFrame`, `EditWords` and `holdForMenu`.
- `FiltersPage.kt` is the page.

**Module graph** (`build-logic/.../ModuleGraph.kt`, tested)
- `feature:library` depends on `core:api`, `core:image`, `ui:design`, `ui:motion` and `ui:timeline`, but **not** on
  `core:rest`. So the engine cannot stay in `core:rest`.
- `core:model` is pure JVM, and `ui:design` depends on it.

**Tests**
- `core/rest/src/test/.../search/SearchLayoutTest.kt` and `SearchWidgetsTest.kt`.
- `SearchLayoutFixtureTest.kt` replays `gallery-android/fixtures/search_layout/search_layout.json`. Its cases are named
  after the iOS tests.
- `feature/search/src/test/.../FiltersEditTest.kt`, `LayoutEditorTest.kt` and `FiltersPageTest.kt`.
- `feature/library/src/test/`.

**Gate** (from `gallery-android/AGENTS.md`)
- `./gradlew --no-daemon check assembleDebug assembleRelease compileDebugAndroidTestKotlin`
- `node --test gallery-android/parity/ledger.test.mjs`

## Design

### The widget grid abstraction

One engine per platform. Each page describes its widgets to the engine and draws their contents. The engine never names a
widget, and neither page knows how the other one works.

**Layer 1: the model (iOS `CoreModel/WidgetGrid/`, Android `core:model` package `...core.model.grid`).** This layer is pure
and fully covered by unit tests and shared fixtures.

- **Generic over the page's id type, not stringly typed.** The engine is `GridLayout<ID: GridID>` (Kotlin:
  `GridLayout<ID : GridId>`). `GridID` is a protocol: `Hashable`, `Sendable`, `init?(rawValue: String)`, `rawValue`, and
  `grid: GridWidget` (the id's layout descriptor).
  - `SearchWidgetID` conforms as it is: its `grid` comes from its existing `descriptor`.
  - Collections has `CollectionsWidgetID`, an enum of `section(Section)` and `pin(String)`. Its raw value is the section's
    name or `pin:` followed by the pin text, and every `pin:` id shares one descriptor. An unknown raw value gives nil, so
    the entry stays stored where it is and is not drawn, the same as `SearchWidgetID(rawValue:) == nil` today.
  - **Why generics:** the Filters code keeps its exact types. Today's names become typealiases:
    `WidgetEntry = GridEntry<SearchWidgetID>`, `PackedWidget = PackedGridItem<SearchWidgetID>`. `FiltersPage`,
    `FiltersEditing`, `LayoutEditor` and their tests therefore compile with almost no edits, and every change on the Filters
    side shows up in review as a typealias or a moved file, not as rewritten logic. The blast radius is small: on iOS these
    types are used only in `CoreModel/Search/SearchLayout*.swift`, `SearchWidgets.swift`, `FeatureSearch/FiltersPage.swift`,
    `FiltersEditing.swift`, `LayoutEditor.swift`, `SearchSessionModel.swift`, `CoreAPI/AppSettings.swift` (the stored
    string only), `Bench/App/BenchSearch.swift` and the tests.
- **`GridWidget`** (the layout descriptor) holds only what the layout needs:
  - `sizes` (in order of area)
  - `defaultSize`
  - `introduced` (`.shown` or `.hidden`)
  - `removal`: `.hide` (goes to Hidden) or `.remove` (its entry is deleted; unpinning a pin widget)
  - `name` and `icon` (a string key and a symbol, for Hidden, the menus and accessibility)
  - `height(size)`: either `.cells`, meaning `size.rows` grid cells, or `.band`, meaning the full grid width at the height
    the widget measures itself

  Search's `SearchWidget` keeps all its search behaviour and also builds its `GridWidget`, with every Filters widget
  `.cells` at every size. `drawnSize` moves to `GridWidget` unchanged.
- **`GridLayout<ID>`** holds the generic state and rules that `SearchLayout` and `SearchLayoutEditing` carry today, **moved,
  not rewritten**:
  - state: `widgets: [Entry(id: String, size: String)]`, `hidden`, `isNew`, `isReadable`, `isEdited`, `original`
  - drawing: `drawn(isShown)`, `hiddenIds`
  - packing: `pack`, `inPackedOrder`
  - editing: `arrange`, `move`, `resize`, `nextSize`, `hide`, `restore`, `reset(defaults)`, `position`, `moveEarlier`,
    `moveLater`, `moveToStart`, `moveToEnd`
  - two new operations, which Filters never calls: `insert(id, size, at:)` places a widget among the drawn ones (a pin
    leaving the row), and `remove(id)` deletes an entry (`removal == .remove`)

  Every rule is copied without change, including "undrawn entries keep their place after the drawn entry before them",
  "a size no longer offered is kept until the user resizes", and "reset keeps the ids this app does not know".
- **Each page's own state wraps `GridLayout`. It does not extend it.**
  - `SearchLayout` becomes `{ grid: GridLayout<SearchWidgetID>, quick: [String] }`. It keeps its quick-bar operations and
    its own `read`, `text` and `toStore`, and forwards everything else, so callers keep calling `layout.hide(...)` as
    before. The stored JSON keeps exactly today's keys and encoder settings (`hidden`, `quick`, `v`, `widgets`, sorted keys,
    `withoutEscapingSlashes`), so `searchLayout` is byte-identical.
  - `CollectionsLayout` is `{ grid: GridLayout<CollectionsWidgetID>, touched: [String] }`, described below. Its Reset is
    the generic reset, followed by dropping every `pin:` entry and clearing `touched`.
- **Packing with bands, in segments.** A `.band` widget takes the full width and its own row. **A band is also a barrier:**
  the packer packs the cell widgets between two bands as one segment, first-fit as today, and never lets a widget that
  comes after a band fill a hole before it.
  - **Why the barrier:** plain first-fit would let a 1×1 pin listed after Albums jump into a hole above Albums. The user
    could then never put a single tile under a shelf.
  - **Filters is unaffected:** it has no bands, so its whole page is one segment, and that segment is packed by the
    unchanged first-fit code.
  - **Row heights:** `PackedGridItem` gains `isBand`. The renderer, not the packer, decides row heights: a band row is as
    tall as the band measures itself, and every other row is `cell`.
  - **Geometry:** `GridGeometry`'s uniform `pitchY` becomes `rowTops: [Double]`, built from those heights. `origin`,
    `centre`, `landedCentres` and autoscroll all go through `rowTops`. With no bands, `rowTops[r] == r * (cell + gap)`
    exactly, and a fixture case asserts that.

**Layer 2: the editor and its views (iOS new module `UIWidgetGrid`, Android `ui:design` package `...ui.design.grid`).**

- **iOS: a new module.** `UIWidgetGrid` depends on `CoreModel`, `GalleryStrings`, `UIDesign` and `UIMotion`. Add it to
  `modules.json`, `Package.swift` and `project.yml`. `FeatureSearch` and `FeatureLibrary` both depend on it.
  `UIDesign` can't be used, because it does not import `CoreModel`.
- **What moves into Layer 2**, made generic over `GridWidgetID`:
  - iOS: `LayoutEditor` (`GridEditor`), `HoldTracker`, `FrameTicker`, `EditGestures`, `Jiggle`, `EditBadge`, `WidgetGrid`
    (now with band rows), the editing accessibility (`EditingWords`), `announce`, the Hidden section, the Reset row and its
    confirmation, the size menu, the size label and the lifted copy.
  - Android: `LayoutEditor`, `EditGestures`, `liftingWidgets`, `HideBadge`, `ResizeHandle`, `SizePill`, `LiftedCopy`,
    `ResetRow`, `WidgetMenu`, `editFrame`, `EditWords` and `holdForMenu`.
- **`GridEditor` works on any page layout that holds a grid.** Each page's layout conforms to `GridHolder`
  (`var grid: GridLayout<ID> { get set }`), and the page passes in a `save` closure. `SearchLayout` and
  `CollectionsLayout` conform. The editor keeps today's commit rule ("nothing that changes nothing") and today's undo
  (`UndoManager` on iOS; on Android it returns the layout from before a Hide or Reset, for the toast). A page-specific
  operation, such as the quick bar or pins, goes through the editor's `change { }`, so it is saved and undone the same
  way.
- **The grid view is generic.** Its parameters are:
  - the packed entries
  - a content closure `(entry, isEditing) -> View`
  - a menu-items closure `(entry) -> [menu items]`, which the page adds to the engine's own items (Edit, Size ▸, Hide or
    Remove)
  - extra accessibility actions per entry
  - the `isEditing` binding

  Everything else (jiggle, badges, handles, the lift and gap, the size label, autoscroll, Hidden, Reset) is the engine's.
- **Strings:** today the engine's strings are search keys (`search_edit_hide`, `search_edit_reset_layout`, and so on).
  Each page passes its own words through a small `GridWords` value. Filters passes exactly today's keys, so its text does
  not change.
- **What stays page-specific:**
  - Filters: `QuickEditRow` and the quick-bar section, the picker sheets, `WidgetCard` and the "Show N photos" button.
  - Collections: the Pinned row's own lift of a pin, "+ Add" and the dimmed list of pages.

**Layer 3: the pages.** Each page:
- builds its `GridCatalogue`
- decides `isShown` (availability)
- wraps its stored text
- draws each widget's contents

Nothing else.

#### Not breaking Filters (how the refactor is proven)

Slices 1 and 7 do nothing but the extraction, and they have to show all of the following:

- **Every existing Filters test passes unchanged**, on iOS and on Android:
  - unit tests
  - `SearchLayoutFixtureTest`
  - the Drive and Compose edit tests

  An assertion may be edited only where a type was renamed.
- **New golden tests for `searchLayout`.** A set of stored texts (the default layout, an edited one, one with unknown ids,
  damaged text, `v: 2`) goes through read, then a no-op edit, then a real edit, then `text`. The test compares the output
  with the same texts produced by the code before the refactor, recorded before the move. Bytes must be equal.
- **Geometry equality.** For layouts without bands, the new `GridGeometry` gives the same origins, centres and
  `landedCentres` as the old one, for 2, 4, 8 and 12 columns. Record the old values first.
- **Before and after screenshots of the Filters page** (normal and edit mode, on a phone and an iPad), compared pixel for
  pixel on the simulator and the emulator.
- **Mutation check, once:** break `inPackedOrder`, the band barrier and `rowTops` one line at a time, and see a test fail.
- **Filters-side diff review:** in the slice's diff, every Filters file change is a typealias, an import, a forward or a
  move. Any changed logic in `FeatureSearch` is called out in the commit message with its reason.

### Widgets of the Collections page

| Widget id | Sizes (★ = default, which is today's look) | Height | Contents |
|---|---|---|---|
| `pinned` | `row` ★, `medium` | band, both | Row: today's heading, the pins in a sideways scroller and the "+" card. Medium: the same with pin cards about twice the size. It holds every pin that has no widget of its own. |
| `albums` | `medium` ★, `small`, `large`, `xlarge` | medium is a band; the others are cells | Medium: today's shelf. Small (2×2): the latest albums. Large (4×4): more of them. Extra large (4×10): up to 12 taller album cards with name and count. |
| `spaces` | `medium` ★, `small`, `large`, `xlarge` | as albums | Small: one Space card. Large: more. Extra large: up to three tall cards. Present only with the `sharedSpaces` capability. |
| `favorites` | `tile` ★, `strip`, `small`, `medium` | cells | Tile: today's quick tile (cover, name and count), drawn even while the list is empty. Strip, small and medium: the list's pin widget, a mosaic at medium. |
| `videos` | as favorites | cells | As favorites. |
| `recentlyAdded` | as favorites | cells | As favorites. |
| `people` | `medium` ★, `small`, `large`, `xlarge` | as albums | Small: a few faces. Large: more faces. Extra large: up to 12 big faces with names. |
| `places` | `medium` ★, `small`, `large`, `xlarge` | as albums | Small: the map, under the shelf's heading, with the Map page's photo clusters (by its options), framed around all the photos; still, and a tap opens the Map page. VoiceOver reads how many photos it shows. Large and extra large: no map (the owner rejected a map strip over a list). The heading with Map beside it (where the server has a map), then the places as square cards: the cover, the name and photo count over it, darkened toward the bottom as the captioned covers are. The newest places first, by when each one's newest photo was taken (the places query reads it beside the cover); the Places page itself stays alphabetical. Rows fill the widget: two at large; at extra large the most rows whose cards are no smaller than a large card (about 100 points, so five on a phone and an iPad). The rows scroll sideways freely, as the Albums and Spaces shelves do, eight columns of places and then a See all card that opens the Places page; a vertical swipe still scrolls the page. A card opens the place's photos. VoiceOver reads each card as a button with its name and count, and See all as a button, and moves through them by swiping as through a shelf. |
| `memories` | `medium` ★, `small`, `large`, `xlarge` | as albums | Small: one memory card. Large: three. Extra large: a 2×2 of larger cards. |
| `pin:<text>` | `tile`, `strip`, `small`, `medium`, `large` | cells | Tile: the cover with the name over it. Strip and small: the cover, name and count. Medium and large: a mosaic of the latest photos (medium is one large photo plus 4 small ones; large is 3×3), with the name and count over it. |

- **Every size keeps the default size's heading and background; sizes change how much is shown** (owner, 2026-12-15).
  Each section's other sizes have today's shelf heading (`ShelfTitle`: big bold title and chevron, no icon), stand on the
  page's own background with no card behind them, and use the shelf's type and corner radii. A bigger size shows more
  items, or bigger ones; no size leaves a blank place where an item would fit (`TileFit`).
- **Extra large (`xlarge`) is 4 columns by 10 rows** (2 by 10 on two columns). Ten rows of 57-point cells with 9-point
  gaps are 651 points, the most that fits the 675 points an iPhone 17 Pro shows between the header and the tab bar; the
  "around 4×7" first asked for is 453 points, about two thirds of that screen. Filters offers no widget at that size.
- **Favorites, Videos and Recently added are three sections** (owner, 2026-12-15: "they should be separate widgets").
  The untouched page draws them as three 1×1 tiles side by side where the quick row stood, the fourth place left free.
  A tile is one cell, smaller than a quick tile was, so everything below the row sits 47 points higher; above it the
  page is pixel for pixel what it was. This is the one change to the untouched page. A list that is pinned may also show
  as its section: a pin is the user's shortcut and the section a part of the page, and the two were already both on
  today's page (Favorites pinned by default, and its quick tile), so neither hides the other.
- **Default sizes are bands (the three lists' `tile` aside), which is how the untouched page stays as it is today.** Each default-size view wraps
  the current shelf view unchanged, and measures its own height.
- **Other sizes are cell-sized**, so on a wide screen they can sit side by side.
- **Wide screens (iPad, tablets):** the column count comes from `columns(width:)`, as on Filters, within the page's existing
  1100 pt / `MOST_WIDE` cap. A band always spans the full width. A cell widget spans its size's columns.

**Mosaic taps (owner, 2026-12-15).**
- A tap anywhere on a tile, strip or small pin, or on the name strip of a medium or large pin, opens the pinned page.
- A tap on a photo of a medium or large mosaic opens the viewer over Collections, on that photo. Swiping moves through the
  pinned album or list, and closing returns to Collections. The pinned page is not pushed underneath.
- Slice 5 first checks that the viewer can open with an album, person, Space or list scope from outside that page on both
  apps.

**Mosaic data.**
- The photos come from the same source the pinned page reads: the local database where that page reads it, otherwise the
  server.
- While offline or still loading, the widget shows the cover alone, then the mosaic once the photos arrive. The widget's
  size doesn't change in between.
- Caching and how many photos to fetch are up to the builder.

### Stored layout

Stored per device, per account, in `AppSettings`:
- `libraryLayout` (string) and `libraryLayoutOf` (account id), next to `searchLayout`.
- They follow the rules of `libraryPinsOf` / `pins(of:)`: another account that signs in sees the default.
- Format (JSON, sorted keys, written by the same encoder settings as `searchLayout`):

```json
{ "v": 1,
  "widgets": [ { "id": "pinned", "size": "row" }, { "id": "pin:<pin text>", "size": "small" } ],
  "hidden": [ "places" ],
  "touched": [ "albums" ] }
```

- **`libraryPins` remains the source of truth for what is pinned** and for the order of pins in the row.
  - The layout records only which pins have a widget of their own, where, and at what size.
  - A pin in `libraryPins` without a `pin:` widget sits in the row.
  - A `pin:` widget whose text is no longer in `libraryPins` is ignored when the layout is read and dropped at the next
    write.
  - **Why:** an older app version on the same device (a TestFlight downgrade) still reads `libraryPins` and shows every pin
    in its row. Nothing is lost.
- **The pin text is each platform's own.** Pin ids are not compared across platforms (iOS encodes routes with `Codable`,
  Android with kotlinx serialization, and their person routes differ). Shared fixtures use placeholder pin texts, and
  each platform's tests add real ones.
- **Unreadable text** (damaged, or another `v`): the default layout stands in, and the stored text is kept until the user
  edits the layout. This is the same as `SearchLayout.read`.
- **Unknown ids** are kept where they are and not drawn.
- **`quick`**, the quick row's id until the three lists became sections, is read as `favorites`, `videos` and
  `recentlyAdded` at `tile`, where it stood (hidden if it was); a list the text already has keeps its own entry. The text
  is kept until an edit, which writes the three in its place. An older app reading a newer text keeps the three ids
  undrawn and appends its `quick` row at the end, by its `introduced` rule.
- **A section that exists in this version but is missing from the stored text** (for example, added in a later release)
  follows its `introduced` rule. With `.shown` it is appended at its default size. With `.hidden` it goes to Hidden marked
  "New". For a new user (no stored text) and after Reset, a `.hidden` section starts in Hidden, not marked:
  the default page stays today's page.

### Defaults: the untouched page

The default layout is today's page.
- **iOS:** `pinned`, `albums`, `spaces`, `favorites`, `videos`, `recentlyAdded`, `people`, `places`, `memories`, each at ★.
- **Android:** the same, each at ★, in that order (today's
  `LibraryPage.kt` order with the lead shelf in its place).

**Albums and Spaces against the bar (the `touched` rule).** While `albums` or `spaces` is not in `touched`, whether it
shows is recomputed on every draw, using that platform's rule from today:
- iOS: each is shown while the bar does not show its place.
- Android: only the one `leadShelf` returns is shown.

An untouched one that the rule keeps off the page is not drawn, exactly as today, but edit mode lists it in Hidden, so
that "+" can add it (the owner's decision). Adding it shows it where its entry stands (at the end, if it was in Hidden) and
puts it in `touched`.

When the user hides, shows or resizes one, it goes into `touched`, and from then on only the layout decides: hidden again,
it stays touched and listed in Hidden. Reset clears `touched`, and the bar rule decides again. One that is unavailable
(`spaces` without the capability) is neither drawn nor listed, touched or not.

**Unavailable widgets.** A widget that is unavailable (`spaces` without the capability) is not drawn and leaves no gap. Its
stored entry keeps its place.

### Pins and the Pinned row

- **The pin limit stays at 12** (`Pins.most`). Raising it would lose pins on a downgrade, because an older build keeps
  only the first 12 and writes that shorter list back on its next pin change. More pins is a separate change with a key
  that older builds do not touch.
- **Pinning from anywhere** appends to `libraryPins`, as today. That covers an album, person or Space page, the "+" card,
  and "+ Add" in edit mode. The new pin lands at the end of the row.
- **If `pinned` is hidden**, a new pin is inserted as a `tile` widget at the start of the grid instead, so it is never
  invisible. This holds for every way of pinning ("+ Add" in edit mode too, as one undo step), and a pin widget is not
  put back into a hidden row ("Put back in Pinned row" is not offered then).
- **Pins another app version wrote** stay in `libraryPins` as they were stored: a pin keeps its text, and an entry this
  version cannot read stays after the pin it followed.
- **Leaving the row.** In edit mode, each pin in the row can be lifted on its own.
  - Dropping it on the grid outside the row inserts a `pin:` widget at `tile` size at the gap's position (`insert`).
  - Dropping a pin widget onto the row removes its widget, so the pin sits in the row again. It is moved within
    `libraryPins` to the drop position.
  - The same moves exist as menu items and accessibility actions: "Place on page" on a pin in the row, and "Put back in
    Pinned row" on a pin widget.
- **An empty row** (every pin has a widget, or there are no pins) is not drawn outside edit mode. In edit mode it stays as
  an empty drop zone titled "Pinned", so pins can go back.
- **Unpinning** (the menu, or **–** on a pin widget) removes the pin from `libraryPins` and its widget from the layout.
  Unpinning goes through the existing `LibraryModel.unpin`.
- **The row's "Move earlier" / "Move later" menu items are removed.** Dragging inside the row reorders `libraryPins`.
  Accessibility keeps the move actions.
- **Read-only mode** keeps today's rule (`isReadOnly` hides the "+" and the pin editing).

### Editing

The engine's editor, as on the Filters page:

- **Entering edit mode:**
  - an Edit button in the toolbar, next to the avatar
  - "Edit page" in any widget menu
- **Long press outside edit mode:**
  - On a widget's background or header, it opens the widget menu: Edit page, Size ▸, then Hide (sections) or Unpin (pin
    widgets).
  - On an item that already has its own menu (a face in People, a pin in the row), it opens that item's menu, which
    gains "Edit page" as its last entry. The inner menu wins because it existed first and holds actions people use (rename a
    person).
  - A pin widget has no inner items, so the whole widget opens the widget menu.
- **In edit mode:**
  - Widgets jiggle, and the contents inside them do nothing.
  - Drag to move. The corner handle steps through the allowed sizes; dragged, it takes the size nearest the finger, up to
    extra large, and held at the top or bottom edge it scrolls the page.
  - The handle is drawn 22 points wide and takes touches in a 44-point square, and up to 16 points further in towards the
    widget's middle (60 points on a widget large enough): never further out, and never where a − can be (its own −, or a
    neighbour's, which reaches 8 points in past the gap). The engine does this, so both pages have it.
  - **–** hides a section or unpins a pin.
  - "+ Add" in the toolbar opens `PinSheet`.
  - Below the grid: Hidden (tap an item to show it) and Reset layout (with a confirmation).
  - The list of pages stays visible, dimmed and inert.
  - Done, Escape, or a tap on empty space leaves edit mode.
- **Saving and undo:** every change is saved at once. Undo is each platform's Filters undo: on iOS, a shake or a
  three-finger swipe undoes each step; on Android, Undo is offered in a toast after Hide and Reset.
- **Reset layout** restores the default layout and clears `touched`. It unpins nothing: every pin goes back into the row.
  A section introduced `.hidden` goes back to Hidden: the default layout keeps such a section off the page.
- **Accessibility in edit mode:** each widget is one element with its name and size. Its actions are move earlier, later,
  to start and to end, the size adjustment, and Hide or Unpin. Pins also get "Place on page" or "Put back in Pinned row".
  The announcements are the engine's ("Albums, position 3 of 8").

### Adding a section later

A new section is these steps, each checked against the code (iOS paths; Android's are named where they exist):

1. **The section.** A case of `CollectionsSection` (`FeatureLibrary/CollectionsLayout.swift`; Android's enum of the same
   name). Its raw value (`wire` on Android) is what `libraryLayout` stores, and the case order is the untouched page's
   order: `allCases` is the only list of sections.
2. **Its facts.** A case in `CollectionsCatalogue.widget` (sizes, default size, bands, `introduced`, name key, icon) and in
   `CollectionsCatalogue.isAvailable` (true, or the server capability it needs). Both switches are exhaustive, so the
   compiler asks for each. `introduced: .hidden` keeps it off the default page: Hidden, marked "New", for existing users;
   Hidden, unmarked, for a new user and after Reset.
3. **Its views.** One `v.register(.section, .size) { … }` per size it offers in `App/CollectionsWiring.swift`, written
   literally so: `CollectionsViewsTests` reads that file with a regular expression and fails for a size left out, a size
   the catalogue does not offer, or another size drawn by the default size's closure. The app also asserts
   `CollectionsViews.missing()` is empty at launch.
4. **Its strings.** The name key in `i18n/gallery/en.json` and the nine locales, then `node gallery-ios/tools/strings.mjs`
   to regenerate `S.swift` (generated, not in git; `tools/build.sh` runs it too). `CollectionsLayoutTests` checks
   `S.named(name)` resolves. On Android, the key also goes into `COLLECTIONS_KEYS` (`CollectionsLayout.kt`), which its
   `CollectionsLayoutTest` checks.
5. **The tests that list the sections.** `theCatalogueIsTodaysSectionsWithTheirSizes` and the drawn lists of
   `CollectionsLayoutTests`, and the Drive tests that count or name sections (`Bench/Drive/CollectionsEditTests.swift`,
   `CollectionsSizesTests.swift`), as on Android.
6. **The shared fixture.** `gallery-android/fixtures/collections_layout/collections_layout.json`: the catalogue case's
   `sections` and widget facts, the datasets `defaults` and `defaultsWithoutSpaces` (the untouched page's drawn list, which
   the expected values name instead of spelling it out), and a case saying where it appears for a new user and for an
   existing one.

Nothing else changes: the engine, the editor, the stored format, Hidden, Reset and accessibility all come from the
catalogue.

A new widget for the Filters page is likewise unchanged from today: `SearchWidget` plus its views.

### Shared fixtures

Both platforms replay two new suites, in the format of `gallery-android/fixtures/README.md`:
- `gallery-android/fixtures/widget_grid/widget_grid.json`, the engine:
  - packing, including bands, the band barrier and holes
  - `inPackedOrder`
  - every editing operation, including `insert` and `remove`
  - the 2-column mapping
  - `drawnSize`
  - `rowTops` geometry
  - the old-equals-new geometry cases for layouts without bands
- `gallery-android/fixtures/collections_layout/collections_layout.json`, the page's rules:
  - defaults, `touched` and the bar rule for each platform (tagged `native-differs`)
  - `introduced`, unreadable text and unknown ids
  - pins in the row versus on the grid
  - a pin inserted while the row is hidden
  - Reset
  - account scoping

Cases are written from the iOS tests first (as the search suites were). Android replays them in slices 7 and 8. Register
both in iOS `FixtureCoverageTests` and in Android's `Suites.kt`.

### Strings

- New strings go in `i18n/gallery/en.json` and the nine maintained locales (`de fr it nl pl es ru zh_Hans zh_Hant`).
- Where the meaning is the same, Collections reuses today's keys: `edit`, `done`, `size`, `search_edit_hide`,
  `search_edit_hidden`, `search_edit_reset_layout*`, `search_edit_move_to_start` and `_end`, `library_move_earlier` and
  `_later`, `search_edit_position`, `search_edit_new`, the size names, and `library_unpin`.
- Likely new keys: "Edit page", "Place on page", "Put back in Pinned row", and "Reset this page's layout?" if the Filters
  wording names filters.

### Compatibility

- **Server:** there is no server change. Stock Immich, older servers and newer servers see nothing new.
- **App downgrade:** the older build ignores and keeps `libraryLayout`, and shows every pin in its row.
- **Pin texts:** they are unchanged, so no migration is needed.

## Decided by the owner

- Approach 1: a shared grid engine. One PR for both apps, with screenshots and recordings.
- Pins and sections are widgets on one grid (approach B). The list of pages stays a fixed list below the grid.
- An untouched page looks like today's, with today's Pinned row as a widget that holds every pin not placed on its own.
- Medium and large pins show a mosaic. A tap on a photo opens the viewer over Collections, scoped to the pinned list.

## Slices

Each slice commits to `feat/1425-custom-collections`. There is **no PR per slice**: one PR for both apps opens after
slice 11. Each slice still ends with its platform's full gate green and its end-to-end test.

**Gates**
- iOS: `swift test --manifest-cache none --no-parallel` (which includes the module-graph and source rules), plus the
  simulator screen tests the slice touched (`tools/grid-tests.sh`), as `gallery-ios/README.md` describes.
- Android: the gate listed in "How it works today", from `gallery-android/AGENTS.md`.
- i18n: `node i18n/gallery/merge.mjs --check`, plus prettier on `i18n/`.

### iOS

**1. Extract the grid engine (iOS).** Layers 1 and 2 as above, with the Filters page moved onto them, band packing,
`rowTops`, `insert` and `remove`, and the new module `UIWidgetGrid`. Collections does not use it yet.
- Behaviours: everything under "Not breaking Filters".
- Order of work: record the golden `searchLayout` texts, the geometry values and the screenshots **before** moving
  anything. Then move the code. Then compare.
- E2E: `Bench/Drive/FiltersEditTests` and `FiltersPageTests` on the simulator, unchanged.

**2. Collections layout model (iOS).** `CollectionsLayout` and `CollectionsCatalogue` in `FeatureLibrary`. This is a pure
model with no UI. It covers:
- reading and writing the layout
- the defaults
- `touched` and the bar rule
- availability
- pins in the row versus on the grid
- the rule for a pin added while the row is hidden
- unknown ids and unreadable text
- `introduced`
- account scoping (`libraryLayoutOf`)

Also write the `collections_layout` fixture cases.
- Behaviours: each rule in "Stored layout", "Defaults" and "Pins and the Pinned row", as Given/When/Then.
- E2E: save through `AppSettings`, reload, and get the same layout. Old settings with 12 pins and no layout read as
  today's page.

**3. The page draws from the layout (iOS).** `LibraryScreen` draws the generic grid from `CollectionsLayout`. Sections at ★
wrap today's shelf views. No editing yet. The shelves registered in `Registry.swift` become catalogue views.
- Behaviours: the untouched page equals today's.
- Test: screenshots of Collections on the simulator before (from `main`) and after, with the same fixtures and on an
  iPhone and an iPad, are equal. Any difference fails the slice.
- E2E: a Drive test opens Collections with pins, albums and spaces from the test server.

**4. Section sizes (iOS).** Small and large for albums, spaces, people and memories; small for places; medium for the
Pinned row.
- E2E: a Drive test sets a stored layout with every size, takes screenshots, and opens one item from each section.

**5. Pin widgets and mosaics (iOS).** `pin:` widgets at all five sizes, the mosaic data rule, taps as decided, and the
cover as the offline fallback.
- E2E: a Drive test with a pinned album at medium: tap the third photo, the viewer shows it, swipe to the next photo of the album, close, and Collections is showing.

**6. Edit mode (iOS).**
- Covers: Edit, the menus (including "Edit page" in inner menus), drag, resize, –, Hidden, Reset, "+ Add", undo, a pin
  dragged out of the row and back, "Place on page" and "Put back in Pinned row", accessibility, read-only mode, and the
  dimmed list.
- E2E: a Drive test:
  1. Enter edit mode.
  2. Drag Favorites out of the row and resize it to small.
  3. Hide Places.
  4. Relaunch the app: the layout is kept.
  5. Reset: today's page is back and Favorites is in the row again.

### Android

**7. Extract the grid engine (Android).**
- As slice 1, into `core:model` (`...core.model.grid`) and `ui:design` (`...ui.design.grid`). `SearchLayout` in `core:rest`
  becomes the wrapper.
- `SearchLayoutFixtureTest` must stay green throughout.
- Replay `widget_grid.json`.

**8. Collections layout model (Android).** As slice 2. Replay `collections_layout.json`, including the Android `leadShelf`
cases.

**9. The page draws from the layout (Android).** As slice 3, with before and after screenshots on a phone and a tablet
emulator.

**10. Sizes, pin widgets, mosaics and edit mode (Android).** Slices 4 to 6 for Android. TalkBack actions mirror VoiceOver's.

### Finish

**11. Screenshots, recordings, PR.**
- **Screenshots of each app**, on the simulator and the emulator:
  - the untouched page
  - an arranged page (like the mockup)
  - edit mode
  - a pin at each size
  - Hidden
  - the Filters page before and after (to show it is unchanged)
- **One screen recording per app:**
  1. Enter edit mode.
  2. Drag a pin out of the row and resize it.
  3. Move People.
  4. Hide Places.
  5. Done.
- **One PR for both apps**, linking discussion #1425. The body carries:
  - the media
  - the compatibility notes
  - the Filters non-regression evidence (goldens, geometry, screenshots)
  - the "Adding a section" checklist
  - whether upstream files were touched (none expected: everything is under `gallery-ios/`, `gallery-android/` and
    `i18n/gallery/`)
- Media are recorded against `tools/testserver.sh` servers, never against a real account.

## Builder's calls (made in this spec, the owner may revise)

- **Pin limit stays 12.** Raising it would lose pins on a downgrade.
- **Inner item menus win over the widget menu**, and gain "Edit page".
- **Non-default sizes of sections are cell-sized**, so they sit side by side on wide screens. Default sizes are
  full-width bands.
- **Android keeps `leadShelf`** for untouched Albums and Spaces, recomputed each draw, the same as iOS keeps its own rule.
- **Pin texts are platform-specific.** Fixtures use placeholders.
- **The iOS engine goes in a new `UIWidgetGrid` module**, because `UIDesign` cannot import `CoreModel`.

## Left to the builder

- The exact card size of the Pinned row at medium ("about twice"), and the mosaic thumbnail sizes.
- Mosaic caching and how many photos to fetch.
- The type names inside the engine, as long as the layers and boundaries above hold.
- Whether Hidden and Reset sit inside the scroll view, as on Filters (the default), or elsewhere.
