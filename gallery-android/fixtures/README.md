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
