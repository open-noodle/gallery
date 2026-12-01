# Shared fixtures

Language-neutral JSON that Dart **exports**, Dart **checks**, and the native (Kotlin) app **replays**
(`specs/2026-12-01-native-android-app-design.md`, sections 8 and 10). No fixture is written by hand: every `expected` value is
what the Dart code returned when its exporter ran.

```
gallery-android/fixtures/
  scroll_drain/scroll_drain.json         pure functions, one case per Dart test
  collection_sort/collection_sort.json
  sync/<scenario>/scenario.json          recorded sync streams + expected acks and canonical tables
  sync/<scenario>/stream-N.ndjson        the stream bodies, exactly as the server sends them
  sync/canonical-schema.json             table names, columns, primary keys of the canonical export
  backup/flutter_queries.json            the SQL of BackupRepository as it reaches SQLite, with its tables
  actions/appendix-b.json                the action matrix (spec appendix B)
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

## Case format (`scroll_drain`, `collection_sort`, `actions`)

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
- **Tags**: `fork` marks behaviour that exists only in Gallery (the list of what another core would need, spec 4.10 rule 6).
  `flutter-only` marks an expectation that holds for the Flutter app only. `native-differs` marks a deliberate difference
  (spec section 7). `native-undefined` marks Dart behaviour the native spec does not define.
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

## Sync fixtures

A scenario is a server profile plus an ordered list of `sync` calls. See `sync/README.md` for the manifest, the expected values and the
canonical export mapping.

## Action matrix (spec appendix B)

`actions/appendix-b.json` is exported from the real bottom sheets (`mobile/lib/presentation/widgets/bottom_sheet/`, plus
`space_album_bottom_sheet.widget.dart`). The exporter pumps each sheet with a selection and reads back the action buttons that render,
so the fixture is what the Dart app offers.

- `surfaces`: our surface id to the appendix B row it implements (`album_owner`, `space_editor`, `trash`, ...).
- `archetypes`: the nine kinds of asset a selection is made of: `own`, `own_merged` (server photo with a device copy), `own_archived`,
  `own_locked`, `own_trashed`, `own_favorite`, `own_stacked`, `other` (someone else's server photo), `local` (device only).
- `rows`: see below. `offers` are the action names in the
  order the sheet lists them, `letters` the appendix B letters they map to (S share, L link, D download, X delete or trash, F favorite,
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

## Kotlin runner

`gallery-android/testing/fixtures` (`:testing:fixtures`, test support, plain JVM, seen by other modules only through `testImplementation`):

- `Fixtures.load` reads every `*.json` under this folder, resolves `{"dataset": name}` and rejects a format other than 1, an unknown
  dataset and a repeated case id.
- A `SuiteRunner` per suite (`CollectionSortRunner`, `ScrollDrainRunner`) maps a step's `fn` and `input` onto the Kotlin code and returns JSON;
  `check` compares it with `expected` (object key order ignored) and names the case, step, function and both values on a difference.
  `CollectionSortFixtureTest` and `ScrollDrainFixtureTest` run one JUnit test per case, named by the case id.
- `FixtureCoverageTest` fails when a file has a suite no runner consumes and `Suites.pending` does not list, a step whose `fn` the runner lacks,
  a tag the runner does not handle (a tag is never skipped silently), or a `pending` entry that has a runner or no file by now.
  A slice that adds a runner removes its `pending` line; a suite that a module runs itself is listed in `elsewhere`.
- Re-recording a fixture in Dart therefore fails the Kotlin build in the same PR until the Kotlin side agrees.
- `ContractServer` (also in that module) serves `mobile/test/fixtures/{search,cleanup}_contract` over MockWebServer with the strict rule of
  those READMEs; see `Contract.kt`.

- The sync scenarios run in `core:sync` (`SyncFixtureTest`): the engine against a server that answers as recorded, compared
  after every sync call. What it does instead where a scenario is tagged `native-differs` or `native-undefined` is written there.

- The action matrix and the viewer's table run in `core:api` (`ActionFixtureTest`, `ViewerFixtureTest`), row by row, with device deletion
  allowed, as the Flutter app has it. What differs while it is off is `EligibilityTest`'s.

Marking a ledger row `fixture` (`gallery-android/parity/files.csv`, `cases.csv`) happens when its case passes in both apps, with
`kotlin_test: ClassName` in the note; then run `node gallery-android/parity/ledger.mjs check --slice N`. The Dart exporters
(`mobile/test/gallery/native_fixtures/`) run as part of `mise //mobile:test`; the Gradle `check` runs the Kotlin side in `gallery-android.yml`, which also triggers on `mobile/test/**`.
