# Parity ledger (iOS)

Which Dart test is done in Swift. One row per Dart test **file** in `files.csv` and, for the areas in `config.json` `caseAreas`,
one per **case** in `cases.csv`. A copy of the Android app's ledger (`gallery-android/parity`, whose README explains the columns,
the keys and the static scan), with its own CSVs: the two apps finish slices at different times.

```bash
node gallery-ios/parity/ledger.mjs write                 # rescan, keep hand edits, write both CSVs
node gallery-ios/parity/ledger.mjs check                 # warns when out of sync; never fails a Dart change
node gallery-ios/parity/ledger.mjs check --require-sync  # for changes that edit the ledger
node gallery-ios/parity/ledger.mjs check --slice 6       # slice gate: no todo, reasons on changed and na, tests named
node gallery-ios/parity/ledger.mjs check --milestone 3   # no todo anywhere
node --test gallery-ios/parity/ledger.test.mjs           # the tool's own tests
```

What differs from Android's:

- A `fixture` **and** a `ported` row name their Swift tests in the note, `swift_test: TypeName` (several, comma separated). A
  gate fails when no such type is declared under `gallery-ios/Tests`.
- `slice` is the iOS slice. The directory rules are Android's, except for what iOS does not have (spec 7).
- A pure part that is ported before its screen leaves the row `todo`, with a note that names the Swift test.

The shared fixtures have a check of their own, `FixtureCoverageTests`.
