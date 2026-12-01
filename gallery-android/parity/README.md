# Parity ledger

One row per Dart test **file** in `files.csv` (all of `mobile/test`, `mobile/integration_test`, `mobile/packages/ui/test`)
and one row per **case** in `cases.csv` for the critical areas listed in `config.json` `caseAreas` (sync, backup, device
index, timeline repositories, permissions and actions). Spec: `specs/2026-12-01-native-android-app-design.md`, sections 8
and 10.

```bash
node gallery-android/parity/ledger.mjs write                 # rescan, keep hand edits, write both CSVs
node gallery-android/parity/ledger.mjs check                 # warns when out of sync; never fails a Dart PR
node gallery-android/parity/ledger.mjs check --require-sync  # for PRs that edit the ledger
node gallery-android/parity/ledger.mjs check --slice 6       # slice gate: no todo, reasons on changed and na
node gallery-android/parity/ledger.mjs check --milestone 3   # no todo anywhere
node --test gallery-android/parity/ledger.test.mjs           # the generator's own tests
```

Columns you edit by hand: `slice`, `status`, `reason`, `note`. Generated: `hash`, `class`, `count`.

- **status**: `todo`, `fixture` (a shared fixture runs in both apps), `ported` (rewritten in Kotlin), `changed` (a deliberate
  difference, needs a reason), `na` (needs a reason), `removed` (the Dart file or case is gone).
- A changed hash on a `fixture`, `ported` or `changed` row flips it to `todo` with the note `changed upstream`. For a case the
  hash covers that `test(...)` call only, so editing one test does not reopen its neighbours.
- **class** is a guess from the file: `pure`, `service` (mocks), `database` (Drift), `widget`, `integration`, `contract`.
- **slice** comes from the directory rules in `config.json` (first match wins). New rows take it from there; fix it by hand.
- Case keys are `file > group path > name`. A name with `$` is a template (a loop or interpolation) and is one row; a group with
  more than `collapseOverPerGroup` distinct cases collapses to one `<N cases>` row.

## Why a static scanner in Node

`flutter test --reporter json` has no list-only mode: it would run every test and needs the generated Dart code. A source scan
reads groups and names in milliseconds in a plain checkout, tracks nested group paths, and its count matches a plain grep of the
`test(`, `testWidgets(` and `testGoldens(` calls (3,169 on this branch). Node `.mjs` with `node --test` is how `i18n/gallery/merge.mjs`
already ships.

## CI step (not wired yet)

The Android workflow lives on another branch. When it exists, add this to a job that has Node (`.nvmrc`) and runs on pull requests
that touch `gallery-android/**` or any `*_test.dart` under `mobile/`:

```yaml
      - name: Parity ledger
        run: |
          node --test gallery-android/parity/ledger.test.mjs
          node gallery-android/parity/ledger.mjs check
```

`check` only warns when the CSVs are out of sync, so a Dart-only pull request never fails on it. In the pull request that closes slice N
use `node gallery-android/parity/ledger.mjs check --require-sync --slice N`, and `--milestone 3` for the parity milestone.
