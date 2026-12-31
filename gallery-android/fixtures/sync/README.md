# Sync fixtures

Recorded NDJSON sync streams, fed by Dart through the **real** `SyncStreamService`, `SyncApiRepository` (request building, NDJSON
parsing, batching), `SyncStreamRepository` and `GallerySyncStreamRepository` on an in-memory Drift database. The exporter is
`mobile/test/gallery/native_fixtures/sync/` (`sync_fixture_test.dart`). Only the network, the ack endpoint, the server-info
endpoint and the device-side repositories (local assets, trash mirror, permissions) are replaced; none of those touch remote tables.

## Layout

```
sync/canonical-schema.json        table names, columns and primary keys of the canonical export
sync/<scenario>/scenario.json     the manifest and every expected value
sync/<scenario>/sync-N-stream-M.ndjson   stream M of sync call N, byte for byte as the server sends it
```

## What a runner does

For each scenario: start a fresh account with `currentUserId` signed in against a server described by `server` (`version`;
`syncRequestTypes`, where `null` means the field is absent and `[]` means declared empty; `peopleStatistics`,
added by hand and unknown to the Dart exporter, on an undeclared Gallery, whose mark it is). The `requests` of
`stock_server_subset` and `request_types_stock_3_4_2` are kept by hand too: the native apps ask a stock Immich from 3.3 on for its newest
types, where the exporter writes the older ones. For each entry of `syncs`, call the
app's sync once, serving `streams[0]` to the first stream request and `streams[1]` to the second (a call makes two requests only when
the first stream contains `SyncResetV1`). Then compare with `expected`:

| field | meaning |
| --- | --- |
| `returned` | whether the call reported success (see tags) |
| `thrown` | present when the call failed with an error; only that it failed is checked, not the message |
| `requests[i].types` | the `types` array of the i-th `POST /sync/stream` body, in order |
| `requests[i].acks` | the ack strings sent during stream i, in order. One ack per run of consecutive same-type lines, after that run was written (write, then ack) |
| `ackDeletes` | entity types whose stored ack the migration tasks deleted before the first stream |
| `tables` | canonical export after the call: only non-empty tables; an absent table is empty |

Streams are acked from the first run to the last, `SyncAckV1` and `SyncCompleteV1` included. Acks are `<Type>|<line number>` so that
every ack is deterministic.

## Canonical table export

Two apps with different storage compare equal when these hold:

- **Table names** are Drift's SQL names without the `_entity` suffix (`remote_asset_entity` becomes `remote_asset`). Columns are the SQL
  column names, snake_case. `canonical-schema.json` lists them with the primary keys.
- **Values**: null stays null; booleans are `true`/`false`; every date-time is epoch milliseconds in UTC; enums are their name
  (`image`, `timeline`, `onThisDay`), not the integer stored; numbers are numbers; JSON-valued columns are decoded JSON (`memory.data`,
  `user_metadata.value`, `asset_edit.parameters`).
- **Order**: rows sorted by the primary key columns (every column when there is none); null first, numbers, then strings in UTF-16 code
  unit order. Storage order never matters.
- **Left out**: device tables (`local_album`, `local_asset`, `local_album_asset`, `trashed_local_asset`), `store`, `settings`, and
  `memory.updated_at`, which Flutter fills from the database clock instead of the stream.

Dart behaviours the native app has to reproduce for equal tables. Each was read in the code (paths relative to `mobile/lib/`):

- A null `quotaSizeInBytes` is stored as 0: `infrastructure/repositories/sync_stream.repository.dart:111` (V1) and `:140` (V2), column default `data/db/main/table/user/auth_user.dart:20`.
- A synced asset writes `created_at` from `fileCreatedAt` (`sync_stream.repository.dart:249`, `:300`), `updated_at` from `fileModifiedAt` (`:250`, `:301`) and `uploaded_at` from the stream's `createdAt` (`:251`, `:302`). `local_date_time` is `localDateTime` (`:256`) and `group_date` is its day, falling back to `fileCreatedAt` (`:245`).
- A V1 asset with no duration stores 0 (`:252`); a V2 asset stores null (`:303`).
- Deleting a stack deletes only the `stack` row: `sync_stream.repository.dart:748-753`. `remote_asset.stack_id` is a plain nullable column with no foreign key (`data/db/main/table/remote/asset.dart:58`), so assets keep pointing at the deleted stack until the server sends them again.
- `SyncAssetFavoriteV1` and its delete are `UPDATE remote_asset SET is_favorite WHERE id = ?`: `infrastructure/repositories/gallery_sync_stream.repository.dart:708-735`. For an asset not synced yet the update matches no row and nothing is remembered (the comment at `:700-707` calls this self-healing: the asset's own payload carries `isFavorite`).
- `memory.updated_at` is never written from the stream (`sync_stream.repository.dart:659-670` leaves it out), so it holds the database clock from the insert (`data/db/main/table/memory/memory.dart:14`). It is not exported.
- Only the asset metadata key `mobile-app` is stored (`sync_stream.repository.dart:423`), as the `remote_asset_cloud_id` row; its map keys are `iCloudId`, `createdAt`, `adjustmentTime`, `latitude`, `longitude`, the last two strings (`:425-433`).
- `SyncAssetOcrDeleteV1` deletes every OCR row of the asset, by `assetId` only (`:951`).
- Fields the handlers drop: `deletedAt`, `oauthId` and `storageLabel` of the auth user (`:99-118`, `:128-148`), `deletedAt` of a user (`:170-183`), `modifyDate`, `fps` and `profileDescription` of exif (`:346-368`), `updatedAt` of a space-library join (`gallery_sync_stream.repository.dart:448-453`). They are listed, with these references, in `unmappedFields` of `sync_mutation_test.dart`.

## Why a field mix-up cannot pass

Every field of every payload (`sync_payloads.dart`) has its own value: its own date (another day, hour, minute, second and millisecond), distinct sizes and counts, both boolean values, non-ASCII and very long strings, and a `localDateTime` that is two hours after `fileCreatedAt` and across midnight. Optional fields are set in the defaults; the scenarios that need them off switch them off. `updates_change_every_field` delivers every entity type and then delivers it again with every non-identity field changed.

`sync_mutation_test.dart` proves it. For every entity type it swaps each pair of same-kind fields of the payload (two dates, two ints, two strings, two flags) and, separately, changes each field, applies the line to a populated database through the real handlers, and requires the canonical tables to differ from the unchanged line. A field the app does not store has to be listed in `unmappedFields` with its reason; a listed field that turns out to be stored fails the test. With the previous payloads (one timestamp for every date) it reported 222 pairs that cannot be told apart.

## Tags

- `flutter-only` on a sync: its table snapshot holds for the Flutter app only. The native app keeps stale rows visible during
  `SyncResetV1` and removes unseen ones at `SyncCompleteV1`, where Flutter empties the tables first, so a snapshot
  taken between the reset and `SyncCompleteV1` differs. Snapshots taken after a complete resync must be equal.
- `native-differs`: a deliberate difference, with the reason in `note`: an incomplete stream is not success (rule 5); memory links are
  stored as they arrive instead of parked (rule 2); device-album links survive a reset (rule 6; not visible in remote tables, so no
  scenario can show it).
- `native-undefined`: Dart behaviour the native apps do not define (an unknown entity type aborts the whole sync).
- `fork`: needs Gallery's fork request or entity types.
- `request-types`: only the `types` of the request are of interest.

## Scenarios

| scenario | syncs | tags | what it shows |
| --- | --- | --- | --- |
| `backfill_and_sync_ack` | 1 | - | Backfill entity types and SyncAckV1 checkpoints: each run of one type is written, then acked with its last ack. |
| `deletes` | 2 | - | Rows created by one sync and deleted by the next, plus deletes of rows that never existed. |
| `every_entity_type` | 2 | fork | One line of every SyncEntityType the generated client knows; the exporter fails when a type has no line. Deletes name missing rows. |
| `favorites_viewer_a` | 2 | fork | Per-viewer favorites as user-1 sees them: favorites arrive as their own stream and set the viewer flag. |
| `favorites_viewer_b` | 1 | fork | The same assets as user-2 sees them (a partner share from user-1): the payloads carry user-2's own favorite flags. |
| `fresh_sync_basics` | 1 | - | A fresh account: every synced entity family once, parents before children, ending complete. |
| `incomplete_stream` | 1 | native-differs | The stream ends without SyncCompleteV1: nothing is pruned and parked memory links are not replayed. |
| `memory_links_before_memories` | 1 | - | Memory links arriving before their memory and assets are stored once both exist; a link to a memory that never arrives is dropped by Flutter. |
| `prune_reachability` | 6 | fork | SyncCompleteV1 deletes assets no path reaches. Six paths: owner, partner, album, space, space album, space library. Each later sync removes one path. |
| `request_types_gallery_declared` | 1 | request-types | A Gallery server declaring every type: declarations beat version checks, V2 and fork types included. |
| `request_types_gallery_rc_lying_version` | 1 | request-types | An RC image reporting the bare upstream version but declaring its types: the declaration wins. |
| `request_types_gallery_undeclared` | 1 | request-types | A Gallery 5.12 server with no syncRequestTypes field: the version rules apply, legacy fork types only. |
| `request_types_stock_3_4_2` | 1 | request-types | A stock Immich 3.4.2 server declaring nothing: only stock request types, in the versions Immich has had since 3.3.0. |
| `request_types_stock_declared_empty` | 1 | request-types | A server that declares an empty syncRequestTypes: nothing fork-only is requested (absent is not empty). |
| `reset_stream_incomplete` | 3 | native-differs | A reset whose resync stops before SyncCompleteV1. Flutter has emptied the tables; the native app keeps stale rows visible. |
| `reset_then_resync` | 2 | - | The server asks for a reset; the resync returns less. After SyncCompleteV1 the tables hold only the resync. |
| `resume_replay_idempotent` | 2 | - | The same lines delivered twice (an unacked batch replays after a crash) leave the same tables. |
| `stacks` | 2 | - | Own, partner and space stacks, a backfilled stack, and a stack delete. |
| `stock_server_subset` | 1 | - | A stock Immich 3.4.2 server: no fork request types, no declared types; stock entity types only. |
| `unknown_entity_type` | 1 | native-undefined | A line whose type this client does not know. Flutter aborts the whole sync with an error; there is no skip. |

Every `SyncEntityType` has a line in the committed streams (`every_entity_type` alone has one of each); the exporter test fails
otherwise. Re-record with `NATIVE_FIXTURES_RECORD=1 flutter test test/gallery/native_fixtures/` from `mobile/`.
