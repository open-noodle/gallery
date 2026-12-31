# Shared fixtures

Language-neutral JSON that Dart **exports**, Dart **checks**, and both native apps **replay**. Every `expected` value is what the Dart code returned when its
exporter ran, except in the search files, which were written from the iOS app's tests, and the editor's and the collage's, which the web exports (all below).

```
gallery-android/fixtures/
  scroll_drain/scroll_drain.json         pure functions, one case per Dart test
  collection_sort/collection_sort.json
  album_sort/album_sort.json             RemoteAlbumService.sortAlbums: the albums list's order, pinned first
  sync/<scenario>/scenario.json          recorded sync streams + expected acks and canonical tables
  sync/<scenario>/stream-N.ndjson        the stream bodies, exactly as the server sends them
  sync/canonical-schema.json             table names, columns, primary keys of the canonical export
  backup/flutter_queries.json            the SQL of BackupRepository as it reaches SQLite, with its tables
  actions/appendix-b.json                the action matrix
  details_page/details_page.json         where the viewer's page of a picture and its details stops, from the Flutter app's numbers (below)
  search_layout/search_layout.json       search's widget layout and catalogue, from the iOS build's tests (below)
  search_fuzzy/search_fuzzy.json         fuzzy matching and list search, from the iOS build's tests (below)
  search_typing/search_typing.json       the typing panel's list, Return and the widgets' suggestions, from the iOS build's tests
  search_scope/search_scope.json         the people translation and the scope stack (move, back, Library), from the iOS build's tests
  editor/editor.json                     the editor's colours, looks, Auto, straightening, guide lines and histogram, exported by the web (below)
  portrait/portrait.json                 the editor's blur and lights by depth, exported by the web (below)
  markup/markup.json                     where a drawing lies on a photo, neat shapes and the magnifier, exported by the web (below)
  stickers/stickers.json                 what is one emoji, and its skin tone, exported by the web (below)
  edit_place/edit_place.json             whether a photo is edited on the server or on the phone, written by hand (below)
  edit_steps/edit_steps.json             what the History list of the editor calls a step, written by hand (below)
  collage/collage.json                   the geometry of a collage, exported by the web (below)
mobile/test/gallery/native_fixtures/     the Dart exporters (they are tests)
```

## Re-recording

```bash
cd mobile
flutter test test/gallery/native_fixtures/                        # checks every committed file; fails with a hint on drift
NATIVE_FIXTURES_RECORD=1 flutter test test/gallery/native_fixtures/   # rewrites them; review the git diff
```

Exporters never edit upstream tests; they import or mirror them. The exporter test also fails when a test of the source file has no
fixture case (and the reverse), and, for sync, when an entity type has no line. The files are deterministic (no random ids, no
clock): record twice and the diff is empty.

## Case format (`scroll_drain`, `collection_sort`, `album_sort`, `actions`)

```json
{
  "format": 1,
  "suite": "scroll_drain",
  "source": "mobile/test/presentation/widgets/timeline/scroll_drain_test.dart",
  "notes": "...",
  "datasets": { "sample": [ ... ] },
  "cases": [
    {
      "id": "<source file> > <group path> > <test name>",
      "tags": [],
      "note": "optional",
      "steps": [ { "fn": "decideScrollDrain", "input": { ... }, "expected": { ... }, "note": "optional" } ]
    }
  ]
}
```

- `id` is the parity ledger key (`gallery-android/parity/cases.csv`): a Dart test is closed as `fixture` in the ledger when
  its case passes in both apps.
- A case is one Dart test; each `expect` call (or loop iteration) that exercises the code is a **step**. A runner calls `fn`
  with `input` and compares the result with `expected`.
- **Tags**: `fork` marks behaviour that exists only in Gallery (the list of what another core would need).
  `flutter-only` marks an expectation that holds for the Flutter app only. `native-differs` marks a deliberate difference.
  `native-undefined` marks Dart behaviour the native apps do not define.
- `{"dataset": "name"}` inside an input stands for `datasets[name]`.
- Dates: ISO-8601 UTC (`2026-01-05T00:00:00.000Z`), except the naive local calendar dates of `scroll_drain` (`yyyy-MM-ddTHH:mm:ss`,
  no zone, only year, month and day are compared). Enums are their Dart `name`. A missing key is an absent optional value; an
  explicit `null` is a present null (`collection_sort` spaces).
- Strings sort case-insensitively with no diacritic folding (`collection_sort`).

### Functions

| suite | `fn` | input | expected |
| --- | --- | --- | --- |
| scroll_drain | `decideScrollDrain` | the nine arguments of the Dart function | `{action}` |
| | `findMatchingSegmentIndex` | `segmentDates` (naive dates or null), `target` | `{index}` or null |
| | `segmentsAreOverview` | `segments`: `fixed`/`overview` kinds, or null | `{isOverview}` |
| | `drainableSegments` | `state` (`data`, `loading`, `loading_with_previous`, `error`), `segments` | `{segments}` or null when nothing is drained |
| | `decideScrollResolve` | three booleans | `{outcome}` |
| collection_sort | `filterAndSortSpaceAlbums`, `filterAndSortSpaces` | `items`, `query`, `mode`, `reverse` | `{ids, names}` in result order |
| | `spaceAlbumSortMode`, `spaceSortMode`, `spaceAlbumSortModes` | `mode`, `reverse` | `storeIndex`, `label`, `defaultOrder`, `effectiveOrder`; the whole option list in order |
| album_sort | `sortAlbums` | `items` (`id`, `name`, `isPinned`, `createdAt`, `updatedAt`, `assetCount`, `firstAt`, `lastAt`), `mode` (Dart `AlbumSortMode` name), `reverse` | `{ids, names, ties}` in result order; `ties` are the runs of albums equal in the mode |

### Album sort (`album_sort`)

Exported by `album_sort_fixture_test.dart` from upstream's real `RemoteAlbumService.sortAlbums` (the two photo-date modes over a real
in-memory database): the sort, its reversal, then the pinned albums first, each part in that order
(`specs/2026-12-15-native-album-pinning-design.md`). Cases: the two `sortAlbums` tests of `remote_album_service_test.dart`; every mode in
both directions on six albums, three pinned, that every mode ranks differently (exact); and the same on six albums in three equal pairs
(one pinned pair, one unpinned, one mixed), tagged `native-differs`. Dart keeps equal albums in the order it was given them, turned round
with the direction; the native apps order them by name, then id. A runner compares those cases without the order inside each run of
`ties`, and everything else exactly. Albums without photos are left out: Dart puts them first in a descending photo-date order, the
native apps last (in the notes). The exporter fails when a step does not list every pinned album first, when two modes or directions
give the same order on the exact dataset, or when a `sortAlbums` test of the source file has no case.

## Sync fixtures

A scenario is a server profile plus an ordered list of `sync` calls. See `sync/README.md` for the manifest, the expected values and the
canonical export mapping.

## Action matrix

`actions/appendix-b.json` is exported from the real bottom sheets (`mobile/lib/presentation/widgets/bottom_sheet/`, plus
`space_album_bottom_sheet.widget.dart`). The exporter pumps each sheet with a selection and reads back the action buttons that render,
so the fixture is what the Dart app offers.

- `surfaces`: our surface id to the matrix row it implements (`album_owner`, `space_editor`, `trash`, ...).
- `archetypes`: the nine kinds of asset a selection is made of: `own`, `own_merged` (server photo with a device copy), `own_archived`,
  `own_locked`, `own_trashed`, `own_favorite`, `own_stacked`, `other` (someone else's server photo), `local` (device only).
- `rows`: see below. `offers` are the action names in the
  order the sheet lists them, `letters` the matrix letters they map to (S share, L link, D download, X delete or trash, F favorite,
  A archive, T tag, E date or location, K lock or unlock, G stack, C remove device copy, U upload), `picker` whether the sheet mounts
  the add-to picker (P).
- A runner builds the same selection, asks the native sheet for its actions and compares the names (they are Dart action classes
  mapped to stable names: `share`, `shareLink`, `download`, `delete`, `favorite`, `archive`, `tag`, `editDateTime`, `editLocation`, `lock`,
  `stack`, `removeDeviceCopy`, `upload`, `troubleshoot`, `removeFromSpaces`, `removeFromSpace`, `removeFromAlbum`, `setAlbumCover`, `restore`).

Rows: every surface times the empty selection, every single archetype and every pair (14 surfaces, 46 selections), then the same surfaces with
the Troubleshoot setting on (every single archetype and three pairs), then Photos with timeline origin `main`, `person`, `place`, `map` and
`search` and a fake space query answering with 0, 1 or 2 spaces (`env` says which). `troubleshoot` shows for exactly one selected asset when the
setting is on; `removeFromSpaces` shows on the main timeline when the selection is in a space, and on no other origin. Environment the base rows
assume: tags enabled in the user's preferences, trash enabled, troubleshooting off, no space known.

Can it fail? The exporter checks that every action is offered in some rows and withheld in others on each surface that ever offers it (the
empty selection is what withholds Share); the one exception, Remove from album in a space album, is listed with its reason in the test.

`actions/viewer-eligibility.json` is the full truth table of `ActionButtonType.shouldShow` (`lib/utils/action_button.utils.dart`), the pure function
behind the asset viewer menu: every combination of the inputs it reads (4 asset storage kinds, owner, archived, locked view, stacked, 5 album
states, troubleshooting, casting, 7 timeline origins, 1 or 2 selected), 17,920 rows. `masks[i]` has bit `k` set when `buttons[k]` is shown for the
combination whose mixed-radix digits over `inputs` (first input most significant) are `i`.

## Can the fixtures fail?

- **Sync payloads**: `sync_mutation_test.dart` swaps every pair of same-kind payload fields and changes each field on its own, and requires the
  canonical tables to change (see `sync/README.md`).
- **scroll_drain**: a fixture-only case lists every input combination of `decideScrollDrain` (5 flags, 4 attempt counts, 5 space pairs) and of
  `decideScrollResolve`; the exporter checks that every outcome occurs and that every input decides some outcome.
- **collection_sort**: a fixture-only case runs every sort mode in both directions on one dataset whose fields rank differently, and the
  exporter checks that no two orders are equal, so a comparator reading the wrong field is caught.
- **Actions**: see above. Fixture-only cases have ids starting `[fixture-only]`; they have no Dart test behind them.

## Collage (`collage`, exported by the web)

What `web/src/lib/gallery/create/collage.ts` computes, so that a collage looks the same wherever it is made. The web replays the file
too (`collage-fixture.spec.ts`); after a change there, write it again and review the diff:

```bash
cd web && node src/lib/gallery/create/export-collage-fixture.ts
```

Lengths in `expected` are in thousandths of a page unit (a page is 1000 units wide) and views in millionths, rounded to whole numbers with
halves up. `false`, no turn and no paper are left out of a frame. An unknown layout is drawn as `grid-1`.
## The viewer's details page (`details_page`, shared with iOS)

No exporter: the expected values were worked out from the formulas in `asset_page.widget.dart` and `scroll_extensions.dart`, apart from the
native code. A picture and its details are one page (`specs/2026-12-24-native-details-page-design.md`). Lengths are dp or pt, speeds a second,
above 0 further into the details. Every answer is a whole number.

| `fn` | input | expected |
| --- | --- | --- |
| `page` | `window`, `picture`: heights | `{begin, stop, least}`: where the details begin, how far the page scrolls to its stop, the least height of the details |
| `rest` | `window`, `picture`, `at`, `speed`, `end` (where a list's own fling would end) | `{rest}`: 0 the picture, or the stop; null: on like any list |
| `rise` | `window`, `picture`, `at` | `{lag, shown}`: so far below the picture's edge the details still are, and how much they have faded in, in percent. Not in the Flutter app |

## Search layout (`search_layout`, shared with iOS)

Unlike the Dart suites, this file has no exporter:
its cases were written from the assertions of the iOS build's tests (`gallery-ios/Tests/CoreModelTests/SearchLayoutTests.swift`,
`SearchLayoutEditingTests.swift`, `SearchWidgetsTests.swift`, `SearchQuickBarTests.swift`), one case per Swift test, and both apps replay
it. A case either app changes fails the other until both agree. What a Swift test checks of random layouts (200 packed layouts, 300
drops) is a property, not an answer, so it stays a test in each app.

- Ids and sizes are `searchLayout`'s stored names. An entry is `[id, size]`; a placed widget is `"id row,column CxR"`.
- `gated` lists the ids a page or server does not show (the `isShown` predicate is false for them); `catalogue` narrows the widgets
  `read` places by their `introduced` rule, and `introducedHidden` marks those introduced as hidden.

| `fn` | input | expected |
| --- | --- | --- |
| `pack` | `entries`, `columns` | `{placed}` in the order given |
| `spans` | `columns` | `{spans}`, one `CxR` per size in `tile strip small row medium large` order |
| `layout` | `text` (the stored `searchLayout`, or null), `catalogue`, `introducedHidden`, `gated`, `ops` | `{results}`, one per op |
| `landedCentres` | `grid` (`width columns cell gap`), `entries`, `lifted`, optional `only: "x"` | `{centres: [[x, y]]}` or `{x}` |
| `inserting` | `entries`, `lifted`, `at` | `{ids}` |
| `gap` | `at`, `lead`, `delay`, `updates: [{distances, now}]` | `{moved, index}` after each update |
| `gapDrop` | `grid`, `entries`, `lifted`, `copy: [x, y]`, `lead`, `delay`, `times` | `{liftedColumn}`: where the lifted widget packs after the gap settles |
| `resized` | `id`, `from`, `current`, `dx`, `dy`, `nearRightEdge`, `columns`, `pitch: [x, y]`, `bias`, optional `room` | `{size}` |
| `autoscroll` | `zone`, `most`, `finger`, `top`, `bottom` | `{speed}` |
| `catalogue` | `ask`: `ids`, `sizes`, `sizeSpans`, `sizeNameKeys`, `defaultLayout`, `defaultQuick`, `introducedHidden`, `adjustable`, `waitingForLists` | one key per fact asked |
| `countWithout` | `months: [[year, month, count]]`, `mediaTypes: [[TYPE, count]]` (lists not given are not loaded) | `{counts}`, per widget in catalogue order |
| `shown` | `server: "stock"`, `scope: "photos"`, optional `ids` | `{ids}` the page shows, with no options |
| `requires` | `id` | `{stock, gallery}`: whether its server gate passes |

`layout` ops run in order on one layout read from `text`. Queries answer a value: `readable`, `edited`, `drawn` and `drawnIds` (with an
optional `limit`), `drawnHas`, `drawnFirst`, `drawnLast`, `hiddenIds`, `quickIds`, `quickDrawn`, `storedQuick`, `isQuickFull`, `isNew`
(catalogue order), `toStore`, `text`, `stored` (`{widgets, hidden, quick}` as stored), `packed` (the drawn widgets placed, optional
`limit`), `inPackedOrder` (the stored widgets in packed order, without changing the layout), `position` (`[index, count]`), and
`roundTrips` (reading `toStore` back gives the same lists). Edits answer null: `move` (`id`, `to`), `resize` (`id`, `size`), `hide`,
`restore`, `reset`, `removeQuick`, `moveQuick` (`id`, `to`), `markEdited`; or a boolean, true when the layout changed: `addQuick`,
`moveEarlier`, `moveLater`, `moveToStart`, `moveToEnd`. `stepSize` resizes to the handle's next size and answers it.

## Search fuzzy matching and typing (`search_fuzzy`, `search_typing`, shared with iOS)

Written, like `search_layout`, from the assertions of the iOS build's
tests, one case per Swift test, with no exporter: `search_fuzzy` from `FuzzyMatchTests.swift` and `ListSearchTests.swift`,
`search_typing` from `TypingTests.swift`, `TypingActionsTests.swift` and `SearchWidgetsTests.suggestionsComeFromTheWidgets`. Where an iOS
test checks less than the whole list (`contains`, at most three), the case lists the whole answer. iOS tests that need a screen,
strings or App (`aNewSourceFindsItsPlace`, the entry points, `TypingModelTests`, `TypingActsTests`) stay tests in each app.

| suite | `fn` | input | expected |
| --- | --- | --- | --- |
| search_fuzzy | `matches` | `name`, `typed` | `{matches}`: some score |
| | `ranked` | `items: [[name, count or null]]`, `typed` | `{names}` best first |
| | `isSame` | `name`, `typed` | `{same}`: Return's exact match |
| | `words` | `text` | `{words}` folded |
| | `kept` | `items` (each its list of names), `typed` | `{kept}`: the indexes kept, in order |
| | `listQuery` | `text`, `tokens: [[id, name]]`, optional `ops` (`add` a person, `type` a text, `remove` an id) | `{people, words, isEmpty}`; with `ops`, `{text, tokens, isEmpty}` after them |
| | `listPeople` | `people: [{id, name, count}]`, `text`, `tokens` | `{names}` the `@` panel offers |
| | `peopleOf` | `items`: each item's tokens | `{people}` counted, by name |
| | `listSections` | `people`, `text`, `tokens`, `counted` | `{sections}` as rows (below) |
| search_typing | `sectionIds` | `context`, `text` | `{ids}` of the sections, in order |
| | `section` | `context`, `text`, `only` (a section id, or `last`), `show`, `rows` | `{section}` or null |
| | `sections` | `context`, `text`, `show`, `rows` | `{sections}` |
| | `returnEffect` | `context`, `text` | `{effect}` Return runs, or null |
| | `prefixes` | | `{chars, labels}` |
| | `apply` | `effects` (an effect, or `recall` of a search), optional `fixed` (a filter id) | `{applied, states}` after each |
| | `submit` | `text` | `{query}` the field submits, or null |
| | `asks` | `target: [selection or results, n]` | `{asks}` before adding all |
| | `suggest` | `widget` (or `all`), `text`, `options`, `words`, `rows` | `{rows}` |

**Context.** `scope` and `back` are scopes written `photos`, `album:<id>`, `space:<id>`, `person:<id>`, `favorites`; `backName`;
`words` maps string keys to names (a key not in it is itself, `N stars`, dates as below); `options` the loaded lists (`none`: nothing
loaded), with `merge` replacing some of them; `server`: `none` before the server answers, else a Gallery with options; `scopes`: the
albums and spaces (`scope`, `name`, `count`, `canAdd`); `recents.ops`: `record` a search, `opened` a scope, `clear`, in order; `state`:
the search; `selected`, `total`, `adds` (`none`, `albumsOnly`, `albumsAndSpaces`, `albumsAndOtherSpaces`), `isOffline`, `isReadOnly`,
`panel: {id, target}`; `actions`: `{id, title: "key k" or "counted k", target, destructive, offered: "notReadOnly", effect: "open <page>"}`,
and `selectionOffer`, the selection bar's entries, which put the selection's own actions (`TypingAction.selection`) in front of the
others that are not the selection's; `runnable`, with `*actions` for every action's id and `*panels` for the three pickers.

**Rows.** `show` names the section's fields (`id`, `title`, `style`, `canClear`, `canClose`), `rows` the row's: `title` (in the
context's words: a count after its name, `looks like x`, `Back to x`, `name “x”`), `subtitle` and section titles as the model holds them
(`key k`, `verbatim v`, `counted k n`, `named k v`), `primary`, `secondary`, `count`, `icon` (`symbol`, `widget`, `face`, `pet`,
`cover album`, `cover space`: which symbol is each app's own), `name`, `greyed`, `chosen`, `here`, `return`, `destructive`. One field is
written bare; several as an object without the empty ones (null, false, `[]`). **Effects:** `addFilter <widget> <option id>`,
`lookLike <text>`, `recall`, `moveScope <scope>`, `back`, `open <page>`, `action <id>`, `subpanel <id>`, `type <text>`,
`addTo <scope>`, `create <name>`, `closePanel`. **Dates:** `year 2024`, `month 2024-6`, `decade 2020`. **Searches:** `people:
[[filterId, name, profile]]`, `tags: [[id, value]]`, `place: [country, city]`, `favoritesOnly`, `query`; written back without their
defaults, with `date` and `order`.

## Search scopes (`search_scope`, shared with iOS)

Written, like the other search files, from the assertions of
the iOS build's `SearchMovesTests.swift`, one case per Swift test, with no exporter. What iOS tests through its shell
(`ShellSearchMoveTests`: pages pushed and popped, the Library jump across tabs) needs each app's own navigation, so it stays a test in
each app (`SearchMovesTest` here).

| `fn` | input | expected |
| --- | --- | --- |
| `moved` | `person`, `from` (a scope, or null), `to`, optional `isQuery`, `spaces` | `{filterId}` the scope sends for that person, or null: dropped |
| `filtersMoved` | `filters`, `from`, `to`, optional `isQuery`, `spaces` | `{kept, dropped}` |
| `session` | `start: {place, depth, scope, anchor, filters}`, `spaces`, `ops` | `{results}`, one per op |

**People** are `[filterId, name, profile id, person or spacePerson, space]`, the last three only when the server named them. **Spaces**
are `{timeline: [space ids]}`, the spaces the viewer's timeline shows; `{}` is a list not read yet. **Scopes** are written as in
`search_typing`, plus `spaceAlbum:<id>`, `spacePerson:<space>:<person>`, `place:<city>`, `recentlyAdded` and `recentlyTaken`; the owner
of `archive` and the recent lists is the viewer. **Places** are tabs: `photos`, `spaces`, `albums`. **Anchors** are labels: `a` is where
the start page's grid stood. **Filters** are written without their defaults: `people` (filter ids), `place: [country, city]`,
`album` (`inAlbum`, `notInAlbum`), `minRating`, `date` (`year 2024`), `favorites` (`mine`, `shared`), `archivedOnly`, `media`.

**Ops.** `move` (a scope, with `place` and `depth`: a page with that scope pushed there) and `back` answer `{dropped}`; `library` (the
Library's scope, with `anchor`, where its grid stands) answers `{dropped}` too, and from another tab keeps that tab's pages for the
way back. `set` edits the filters (`addPerson`, `minRating`, `date`, `favorites`, `archivedOnly`) and answers null. `check` answers the session: `place`, `depth`,
`scope`, `anchor`, `backStop` (the scope Back returns to, or null), `trail` (the scopes of the way back, oldest first), `filters`.
`stop` answers the last stop of the way back (`place`, `depth`, `scope`, `anchor`, `dropped`). `roundTrip` saves the session and reads
it back: `{same, trail}`.

## Kotlin runner

`gallery-android/testing/fixtures` (`:testing:fixtures`, test support, plain JVM, seen by other modules only through `testImplementation`):

- `Fixtures.load` reads every `*.json` under this folder, resolves `{"dataset": name}` and rejects a format other than 1, an unknown
  dataset and a repeated case id.
- A `SuiteRunner` per suite (`CollectionSortRunner`, `DetailsPageRunner`, `ScrollDrainRunner`) maps a step's `fn` and `input` onto the Kotlin code and returns JSON;
  `check` compares it with `expected` (object key order ignored) and names the case, step, function and both values on a difference.
  `CollectionSortFixtureTest`, `DetailsPageFixtureTest` and `ScrollDrainFixtureTest` run one JUnit test per case, named by the case id.
- `FixtureCoverageTest` fails when a file has a suite no runner consumes and `Suites.pending` does not list, a step whose `fn` the runner lacks,
  a tag the runner does not handle (a tag is never skipped silently), or a `pending` entry that has a runner or no file by now.
  Adding a runner removes its `pending` line; a suite that a module runs itself is listed in `elsewhere`.
- Re-recording a fixture in Dart therefore fails the Kotlin build in the same PR until the Kotlin side agrees.
- `ContractServer` (also in that module) serves `mobile/test/fixtures/{search,cleanup}_contract` over MockWebServer with the strict rule of
  those READMEs; see `Contract.kt`.

- The sync scenarios run in `core:sync` (`SyncFixtureTest`): the engine against a server that answers as recorded, compared
  after every sync call. What it does instead where a scenario is tagged `native-differs` or `native-undefined` is written there.

- `search_layout`, `search_fuzzy`, `search_typing` and `search_scope` run in `core:rest` (`SearchLayoutFixtureTest`,
  `SearchFuzzyFixtureTest`, `SearchTypingFixtureTest`, `SearchScopeFixtureTest`, one JUnit test per case), beside the search code they
  exercise.

- `album_sort` runs in `core:api` (`AlbumSortFixtureTest`, one JUnit test per case), beside `sortAlbums`.

- The action matrix and the viewer's table run in `core:api` (`ActionFixtureTest`, `ViewerFixtureTest`), row by row, with device deletion
  allowed, as the Flutter app has it. What differs while it is off is `EligibilityTest`'s.

Marking a ledger row `fixture` (`gallery-android/parity/files.csv`, `cases.csv`) happens when its case passes in both apps, with
`kotlin_test: ClassName` in the note; then run `node gallery-android/parity/ledger.mjs check --slice N`. The Dart exporters
(`mobile/test/gallery/native_fixtures/`) run as part of `mise //mobile:test`; the Gradle `check` runs the Kotlin side in `gallery-android.yml`, which also triggers on `mobile/test/**`.

## Editor (`editor`, exported by the web)

What `web/src/lib/gallery/edit/` computes, so that a photo is edited the same wherever it is done. The web replays the file too
(`editor-fixture.spec.ts`); after a change there, write it again and review the diff:

```bash
cd web && node src/lib/gallery/edit/export-editor-fixture.ts
```

| `fn` | input | expected |
| --- | --- | --- |
| `adjustPixels` | `adjust` (only what is not neutral), `width`, `pixels` (red, green, blue), optional `region` (`x y width height` of the crop, 0 to 1) | the pixels. Its colours are those of `native/crates/native_core/tests/fixtures/image_adjust.csv`, which the server's renderer runs |
| `look` | `look`, `strength`, `invert` | the values that are not neutral |
| `autoAdjust` | `runs` (`red green blue count`), `invert` | the same |
| `straightenZoom` | `width`, `height`, `degrees` | millionths |
| `findStraighten` | `picture`: `kind`, `width`, `height`, `lean`; drawn by the formula in `editor-fixture.ts` | degrees, or null |
| `guide` | `guide`, `width`, `height` | `[M\|L\|A\|Z, x, y]` in thousandths; an arc names its end |
| `tones` | `runs` (`red green blue count`) | per colour and in brightness: `tone count height` for each tone there is, the height in thousandths |

## Portrait (`portrait`, exported by the web)

The editor's blur and lights by depth. The web replays the file too (`portrait-fixture.spec.ts`); its pictures are those of
`native/crates/native_core/tests/fixtures/portrait.csv`, which the server's renderer is held to. Write it again with:

```bash
cd web && node src/lib/gallery/edit/export-portrait-fixture.ts
```

| `fn` | input | expected |
| --- | --- | --- |
| `drawPortrait` | `photo` (`width`, `height`, `runs` of `red green blue count`), `depth` (`width`, `height`, `values`, 255 nearest), `portrait`, `degrees` the photo is straightened by | every 23rd pixel; a value may be one off |
| `findAim` | `depth`, `faces` (`left top right bottom` in hundredths) | `[focus, lightX, lightY, lightSize]`, the places in millionths |
| `depthAt` | `depth`, `x`, `y` | 0 to 100 |
| `unstraightened` | `x`, `y`, `width`, `height`, `degrees` | `[x, y]` in millionths, on the photo as it was taken |
| `aperture` | `blur` | its name, as on a lens |

## Markup (`markup`, exported by the web)

Where a drawing lies on a photo that is straightened, mirrored and turned, the shape a line looks like, and the magnifier.
The web replays the file too (`markup-fixture.spec.ts`); its magnified pictures are those of
`native/crates/native_core/tests/fixtures/magnify.csv`, which the server's renderer is held to. Write it again with:

```bash
cd web && node src/lib/gallery/edit/export-markup-fixture.ts
```

A `view` is `[width, height, degrees straightened, mirrored left to right, mirrored top to bottom, rotation]`. The frame is the
photo as it is shown before its quarter turns. A mark's `width` is 10 when it has none.

| `fn` | input | expected |
| --- | --- | --- |
| `toFrame` | `view`, `places` of the photo | places in the frame, in thousandths |
| `toPhoto` | `view`, `places` in the frame | places of the photo, in hundred thousandths |
| `photoMatrix` | `view`, `across`: how wide the picture of the photo is | `a b c d x y`, in millionths |
| `unitOf` | `view` | a thousandth of the photo's long edge, in millionths |
| `cornersFor` | `view`, `box` (`x y width height`) | two corners on the photo, in hundred thousandths |
| `boxOf` | `view`, `mark` | `x y width height`, in thousandths |
| `markAt` | `view`, `marks`, `places`, `slack` | which mark is there, the highest first; -1 for none |
| `neaten` | `points` | `kind`, `from`, `to`, or null |
| `loupeOf` | `mark`, `size` of the photo | `x y radius`, in millionths |
| `magnify` | `photo` (`width`, `height`, `colors`), `loupes`, `degrees` | all pixels; a value may be one off |

## Stickers (`stickers`, exported by the web)

One emoji on a photo or a collage. The web replays the file too (`stickers-fixture.spec.ts`), and the same command writes the
emoji to choose from into both apps, from the web's list (`EmojiList.swift`, `EmojiList.kt`):

```bash
cd web && node src/lib/gallery/edit/export-stickers.ts
```

| `fn` | input | expected |
| --- | --- | --- |
| `isSticker` | `text` | whether it is one emoji and nothing else |
| `withTone` | `emoji`, `hasTone`, `tone` from 0 (yellow) to 5 (dark) | the emoji with that skin tone |

## Where a photo is edited (`edit_place`, written by hand)

The table of `specs/2026-12-24-edit-on-the-phone-design.md`, for the two apps: the web edits on the server alone.

| `fn` | input | expected |
| --- | --- | --- |
| `editPlace` | `kind` (`image`, `video`, `motion`, `animated`, `unsupported`), `onServer`, `onDevice`, `offline`, `edited` (on the server), `trashed`, `locked`, `readOnly` | `server`, `device`, or null for nowhere |

## Steps of the editor (`edit_steps`, written by hand)

What was done between two drafts, as the History list of both apps names it. The web's list is made while editing and covers looks
and colours alone, so it does not replay this.

| `fn` | input | expected |
| --- | --- | --- |
| `editStep` | `before` and `after`, each with what is not as it was taken: `adjust` (amounts, `invert`, `straighten`), `look` (name, strength), `lookColours` (the colours of a look that is none any more), `portrait`, `turn` (`left`, `right`, `flipH`, `flipV`, one after the other), `crop` (`x y width height`, 0 to 1), `ratio`, `trim` (seconds of ten), `marks` (a kind, `sticker`, or `text:words`), `reset` | `step`, with `of` (which one) and `value` (how much) where it has them |
