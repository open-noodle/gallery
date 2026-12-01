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
`syncRequestTypes`, where `null` means the field is absent and `[]` means declared empty). For each entry of `syncs`, call the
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

Dart behaviours the native app has to reproduce for equal tables (they are not bugs of the fixtures): a null `quotaSizeInBytes` is stored
as 0; `remote_asset.updated_at` takes the payload's `createdAt`; deleting a stack leaves the assets' `stack_id` pointing at it until the
server sends the asset again; `SyncAssetFavoriteV1` for an asset not synced yet changes nothing and does not heal later.

## Tags

- `flutter-only` on a sync: its table snapshot holds for the Flutter app only. The native app keeps stale rows visible during
  `SyncResetV1` and removes unseen ones at `SyncCompleteV1` (spec 4.4 rule 6), where Flutter empties the tables first, so a snapshot
  taken between the reset and `SyncCompleteV1` differs. Snapshots taken after a complete resync must be equal.
- `native-differs`: a deliberate difference, with the reason in `note`: an incomplete stream is not success (rule 5); memory links are
  stored as they arrive instead of parked (rule 2); device-album links survive a reset (rule 6; not visible in remote tables, so no
  scenario can show it).
- `native-undefined`: Dart behaviour the spec does not define (an unknown entity type aborts the whole sync).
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
| `request_types_stock_3_4_2` | 1 | request-types | A stock Immich 3.4.2 server declaring nothing: only stock request types, V1 variants. |
| `request_types_stock_declared_empty` | 1 | request-types | A server that declares an empty syncRequestTypes: nothing fork-only is requested (absent is not empty). |
| `reset_stream_incomplete` | 3 | native-differs | A reset whose resync stops before SyncCompleteV1. Flutter has emptied the tables; the native app keeps stale rows visible. |
| `reset_then_resync` | 2 | - | The server asks for a reset; the resync returns less. After SyncCompleteV1 the tables hold only the resync. |
| `resume_replay_idempotent` | 2 | - | The same lines delivered twice (an unacked batch replays after a crash) leave the same tables. |
| `stacks` | 2 | - | Own, partner and space stacks, a backfilled stack, and a stack delete. |
| `stock_server_subset` | 1 | - | A stock Immich 3.4.2 server: no fork request types, no declared types; stock entity types only. |
| `unknown_entity_type` | 1 | native-undefined | A line whose type this client does not know. Flutter aborts the whole sync with an error; there is no skip. |

Every `SyncEntityType` has a line in the committed streams (`every_entity_type` alone has one of each); the exporter test fails
otherwise. Re-record with `NATIVE_FIXTURES_RECORD=1 flutter test test/gallery/native_fixtures/` from `mobile/`.
