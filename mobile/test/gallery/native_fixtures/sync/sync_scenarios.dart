// The recorded sync scenarios. A scenario is a server profile plus a list of `sync()` calls; each call consumes one
// stream, or two when the first contains SyncResetV1 (the service asks again). Acks are deterministic: `<Type>|<n>`.
import 'dart:convert';

import 'package:openapi/api.dart';

import 'sync_harness.dart';
import 'sync_payloads.dart';

class Line {
  Line(this.type, [Map<String, Object?> overrides = const {}]) : data = payloadFor(type, overrides);

  /// A line with exactly this payload (no defaults merged in).
  Line.raw(this.type, this.data);
  final SyncEntityType type;
  final Map<String, Object?> data;
}

Line complete() => Line(SyncEntityType.syncCompleteV1);
Line reset() => Line(SyncEntityType.syncResetV1);
Line checkpoint() => Line(SyncEntityType.syncAckV1);

/// The NDJSON text of a stream: `{"type","data","ack"}` per line, acks numbered from 1.
String ndjson(List<Line> lines) {
  final out = StringBuffer();
  for (var i = 0; i < lines.length; i++) {
    final line = lines[i];
    out.writeln(jsonEncode({'type': line.type.toJson(), 'data': line.data, 'ack': '${line.type.toJson()}|${i + 1}'}));
  }
  return out.toString();
}

class SyncPlan {
  SyncPlan(this.streams, {this.tags = const [], this.note, this.allowThrow = false, this.rawTail = const []});

  /// One list of lines per HTTP request the call is expected to make.
  final List<List<Line>> streams;

  /// `flutter-only`: the table snapshot after this call holds for the Flutter app only (a mid-reset state).
  /// `native-differs`: a deliberate difference from the native app; the note says which.
  final List<String> tags;
  final String? note;

  /// The call is expected to fail (an undecodable line); the fixture records that it threw, not the message.
  final bool allowThrow;

  /// Raw NDJSON lines appended to the first stream as they are (used for lines no Dart type can describe).
  final List<String> rawTail;
}

class Scenario {
  Scenario(
    this.id,
    this.description,
    this.syncs, {
    this.server = const ServerProfile(),
    this.currentUserId = 'user-1',
    this.tags = const [],
  });
  final String id;
  final String description;
  final List<SyncPlan> syncs;
  final ServerProfile server;
  final String currentUserId;
  final List<String> tags;
}

// --- reusable pieces -----------------------------------------------------------------------------------------------

SyncEntityType get _auth => SyncEntityType.authUserV2;

/// The signed-in user (auth stream) and the user rows the server also streams, own row included.
List<Line> _users() => [
  Line(_auth),
  Line(SyncEntityType.userV1, {'id': 'user-1', 'email': 'user1@example.com', 'name': 'User One'}),
  Line(SyncEntityType.userV1),
  Line(SyncEntityType.userV1, {'id': 'user-3', 'email': 'user3@example.com', 'name': 'User Three'}),
];

/// A plain, visible, untrashed photo: the payload defaults are the "everything set" asset, so scenarios that are about
/// something else switch the optional parts off. Dates and sizes stay distinct per asset.
Line _asset(String id, {String owner = 'user-1', Map<String, Object?> more = const {}, SyncEntityType? type}) {
  final salt = id.codeUnits.fold<int>(0, (a, c) => (a * 31 + c) % 997);
  return Line(type ?? SyncEntityType.assetV2, {
    'id': id,
    'checksum': 'checksum-$id',
    'originalFileName': '$id.jpg',
    'ownerId': owner,
    'type': 'IMAGE',
    'visibility': 'timeline',
    'isFavorite': false,
    'isEdited': true,
    'deletedAt': null,
    'duration': null,
    'libraryId': null,
    'livePhotoVideoId': null,
    'stackId': null,
    'thumbhash': null,
    'width': 1000 + salt,
    'height': 700 + salt,
    'fileCreatedAt': d(200 + salt % 50),
    'fileModifiedAt': d(260 + salt % 50),
    'localDateTime': d(320 + salt % 50),
    'createdAt': d(380 + salt % 50),
    ...more,
  });
}

Line _exif(String id, {SyncEntityType? type}) => Line(type ?? SyncEntityType.assetExifV1, {'assetId': id});

/// Every synced entity family once, in the order the server streams them, ending with SyncCompleteV1.
List<Line> realisticStream() => [
  ..._users(),
  Line(SyncEntityType.partnerV1),
  _asset('asset-1'),
  _asset('asset-2', more: {'type': 'VIDEO', 'duration': 12000, 'stackId': 'stack-1'}),
  _asset('asset-3', more: {'stackId': 'stack-1'}),
  _exif('asset-1'),
  _exif('asset-2'),
  Line(SyncEntityType.assetEditV1),
  Line(SyncEntityType.assetMetadataV1),
  _asset('asset-p1', owner: 'user-2', type: SyncEntityType.partnerAssetV2),
  _exif('asset-p1', type: SyncEntityType.partnerAssetExifV1),
  Line(SyncEntityType.albumV2),
  Line(SyncEntityType.albumUserV1, {'userId': 'user-1', 'role': 'owner'}),
  _asset('asset-a1', owner: 'user-3', type: SyncEntityType.albumAssetCreateV2),
  _exif('asset-a1', type: SyncEntityType.albumAssetExifCreateV1),
  Line(SyncEntityType.albumToAssetV1),
  Line(SyncEntityType.albumToAssetV1, {'assetId': 'asset-a1'}),
  Line(SyncEntityType.memoryV2),
  Line(SyncEntityType.memoryToAssetV2),
  Line(SyncEntityType.stackV1, {'primaryAssetId': 'asset-2'}),
  Line(SyncEntityType.userMetadataV1),
  Line(SyncEntityType.personV1),
  Line(SyncEntityType.assetFaceV3, {'personId': 'person-1'}),
  Line(SyncEntityType.assetOcrV1),
  Line(SyncEntityType.assetFavoriteV1, {'assetId': 'asset-3'}),
  complete(),
];

/// A stream with one line per entity type, parents first. Deletes name entities that do not exist, which every handler
/// must tolerate, so the final tables show what the creating lines produced.
List<Line> everyTypeStream({bool updated = false}) {
  int phase(SyncEntityType t) {
    final n = t.name;
    if (n.startsWith('sync')) {
      return n == 'syncCompleteV1' ? 99 : 98;
    }
    if (n.contains('Delete')) {
      return 90;
    }
    if (n.startsWith('userMetadata')) {
      return 70;
    }
    if (n.startsWith('albumUser')) {
      return 41;
    }
    if (RegExp(r'^sharedSpaceAlbum(Backfill)?V1$').hasMatch(n)) {
      return 49;
    }
    if (n.startsWith('authUser') || n.startsWith('user')) {
      return 0;
    }
    if (n == 'partnerV1') {
      return 1;
    }
    if (n.startsWith('library')) {
      return 5;
    }
    if (n.startsWith('sharedSpaceLibrary')) {
      return 47;
    }
    if (n.contains('Exif')) {
      return 20;
    }
    if (n.contains('Asset') &&
        !n.startsWith('assetEdit') &&
        !n.startsWith('assetMeta') &&
        !n.startsWith('assetOcr') &&
        !n.startsWith('assetFace') &&
        !n.startsWith('assetFavorite') &&
        !n.contains('ToAsset') &&
        !n.contains('Hidden') &&
        !n.startsWith('sharedSpaceStack') &&
        !n.startsWith('partnerStack')) {
      return 10;
    }
    if (n.startsWith('assetEdit') || n.startsWith('assetMeta') || n.startsWith('assetOcr')) {
      return 30;
    }
    if (n.startsWith('album') && !n.contains('ToAsset') && !n.contains('Asset')) {
      return 40;
    }
    if (n.startsWith('sharedSpaceV')) {
      return 45;
    }
    if (n.startsWith('sharedSpaceMember')) {
      return 46;
    }
    if (n.startsWith('sharedSpaceAlbum') && !n.contains('Asset')) {
      return 50;
    }
    if (n.startsWith('stack') || n.startsWith('partnerStack') || n.startsWith('sharedSpaceStack')) {
      return 60;
    }
    if (n.startsWith('memoryToAsset')) {
      return 63; // the links need their memory
    }
    if (n.startsWith('memory')) {
      return 62;
    }
    if (n.startsWith('person')) {
      return 64;
    }
    if (n.startsWith('assetFace')) {
      return 66;
    }
    if (n.startsWith('assetFavorite')) {
      return 68;
    }
    return 70;
  }

  final types = recordedEntityTypes.toList()
    ..sort((a, b) => phase(a) != phase(b) ? phase(a).compareTo(phase(b)) : a.name.compareTo(b.name));
  return [
    // The partner row needs both users; the own user's row is the one extra line.
    Line(SyncEntityType.userV1, {'id': 'user-1', 'email': 'user1@example.com', 'name': 'User One'}),
    for (final t in types)
      // Both resets are control lines that clear what came before them; each has its own plan in every_entity_type.
      if (t != SyncEntityType.syncResetV1 && t != SyncEntityType.syncPendingResetV1)
        if (updated && !_isDelete(t) && kindOf(t) != 'empty')
          Line.raw(t, updatedPayload(t))
        else
          Line(t, _isDelete(t) ? _gone(payloadFor(t)) : const {}),
  ];
}

/// [everyTypeStream] without the deletes and the checkpoint, reset and complete lines: a world to update.
List<Line> _worldWithoutSyncTypes({bool updated = false}) => [
  for (final l in everyTypeStream(updated: updated))
    if (!l.type.name.contains('Delete') && !l.type.name.startsWith('sync')) l,
];

bool _isDelete(SyncEntityType t) => t.name.contains('Delete');

/// The same payload pointing at ids that are not in the database (`asset-1` becomes `asset-gone`).
Map<String, Object?> _gone(Map<String, Object?> data) => {
  for (final e in data.entries)
    e.key: e.value is String && RegExp(r'-\d+$').hasMatch(e.value! as String)
        ? (e.value! as String).replaceFirst(RegExp(r'-\d+$'), '-gone')
        : e.value,
};

// --- the scenarios -------------------------------------------------------------------------------------------------

List<Scenario> buildScenarios() {
  final fullDeclared = recordedRequestTypes.map((t) => t.toJson()).toList();
  return [
    Scenario(
      'fresh_sync_basics',
      'A fresh account: every synced entity family once, parents before children, ending complete.',
      [
        SyncPlan([realisticStream()]),
      ],
    ),
    Scenario(
      'updates_change_every_field',
      'Every entity type delivered, then delivered again with every field that is not an identity changed: each field must land in its own column, so a mapping that swaps two fields shows up.',
      [
        SyncPlan([_worldWithoutSyncTypes()]),
        SyncPlan([_worldWithoutSyncTypes(updated: true)], note: 'The same ids with a new value in every other field.'),
      ],
      server: ServerProfile(syncRequestTypes: fullDeclared),
      tags: const ['fork'],
    ),
    Scenario(
      'every_entity_type',
      'One line of every SyncEntityType the generated client knows; the exporter fails when a type has no line. Deletes name missing rows.',
      [
        SyncPlan([everyTypeStream()]),
        SyncPlan([
          [Line(SyncEntityType.syncPendingResetV1)],
        ], note: 'SyncPendingResetV1 for AssetOcrV1 follows: only the OCR rows are cleared.'),
        SyncPlan([
          [reset()],
          [complete()],
        ], note: 'SyncResetV1 follows, then an empty complete stream: every synced table ends empty.'),
      ],
      server: ServerProfile(syncRequestTypes: fullDeclared),
      tags: const ['fork'],
    ),
    Scenario(
      'resume_replay_idempotent',
      'The same lines delivered twice (an unacked batch replays after a crash) leave the same tables.',
      [
        SyncPlan([realisticStream()]),
        SyncPlan([realisticStream()], note: 'Same stream again: handlers are idempotent.'),
      ],
    ),
    Scenario('deletes', 'Rows created by one sync and deleted by the next, plus deletes of rows that never existed.', [
      SyncPlan([realisticStream()]),
      SyncPlan([
        [
          Line(SyncEntityType.assetDeleteV1, {'assetId': 'asset-3'}),
          Line(SyncEntityType.assetDeleteV1, {'assetId': 'asset-never-existed'}),
          Line(SyncEntityType.assetEditDeleteV1),
          Line(SyncEntityType.assetMetadataDeleteV1),
          Line(SyncEntityType.albumToAssetDeleteV1, {'assetId': 'asset-a1'}),
          Line(SyncEntityType.memoryToAssetDeleteV1),
          Line(SyncEntityType.memoryDeleteV1),
          Line(SyncEntityType.stackDeleteV1),
          Line(SyncEntityType.assetFaceDeleteV1),
          Line(SyncEntityType.personDeleteV1),
          Line(SyncEntityType.assetOcrDeleteV1),
          Line(SyncEntityType.assetFavoriteDeleteV1, {'assetId': 'asset-3'}),
          Line(SyncEntityType.userMetadataDeleteV1),
          Line(SyncEntityType.albumUserDeleteV1, {'userId': 'user-1'}),
          Line(SyncEntityType.albumDeleteV1),
          Line(SyncEntityType.partnerDeleteV1),
          Line(SyncEntityType.userDeleteV1, {'userId': 'user-3'}),
          complete(),
        ],
      ]),
    ]),
    Scenario(
      'reset_then_resync',
      'The server asks for a reset; the resync returns less. After SyncCompleteV1 the tables hold only the resync.',
      [
        SyncPlan([realisticStream()]),
        SyncPlan([
          [reset()],
          [..._users().take(2), _asset('asset-1'), _exif('asset-1'), complete()],
        ]),
      ],
    ),
    Scenario(
      'reset_stream_incomplete',
      'A reset whose resync stops before SyncCompleteV1. Flutter has emptied the tables; the native app keeps stale rows visible.',
      [
        SyncPlan([realisticStream()]),
        SyncPlan(
          [
            [reset()],
            [..._users().take(2), _asset('asset-1')],
          ],
          tags: const ['flutter-only', 'native-differs'],
          note:
              'Flutter empties remote tables at SyncResetV1 and the stream stops incomplete, so only the new rows '
              'remain. The native app marks rows stale and removes unseen ones at SyncCompleteV1, so it still shows the old rows. '
              'Compare the snapshot after the next complete sync, not this one.',
        ),
        SyncPlan([
          [..._users(), _asset('asset-1'), complete()],
        ]),
      ],
      tags: const ['native-differs'],
    ),
    Scenario(
      'backfill_and_sync_ack',
      'Backfill entity types and SyncAckV1 checkpoints: each run of one type is written, then acked with its last ack.',
      [
        SyncPlan([
          [
            ..._users(),
            Line(SyncEntityType.partnerV1),
            _asset('asset-p1', owner: 'user-2', type: SyncEntityType.partnerAssetV2),
            _asset('asset-p2', owner: 'user-2', type: SyncEntityType.partnerAssetV2),
            checkpoint(),
            _asset('asset-p0', owner: 'user-2', type: SyncEntityType.partnerAssetBackfillV2),
            _exif('asset-p0', type: SyncEntityType.partnerAssetExifBackfillV1),
            Line(SyncEntityType.partnerStackBackfillV1, {
              'id': 'stack-p1',
              'ownerId': 'user-2',
              'primaryAssetId': 'asset-p0',
            }),
            Line(SyncEntityType.albumV2, {'thumbnailAssetId': null}),
            Line(SyncEntityType.albumUserV1, {'userId': 'user-1', 'role': 'owner'}),
            Line(SyncEntityType.albumUserBackfillV1, {'userId': 'user-3'}),
            _asset('asset-a1', owner: 'user-3', type: SyncEntityType.albumAssetBackfillV2),
            Line(SyncEntityType.albumToAssetBackfillV1, {'assetId': 'asset-a1'}),
            checkpoint(),
            complete(),
          ],
        ]),
      ],
    ),
    Scenario(
      'incomplete_stream',
      'The stream ends without SyncCompleteV1: nothing is pruned and parked memory links are not replayed.',
      [
        SyncPlan(
          [
            [
              ..._users(),
              _asset('asset-1'),
              _asset('asset-orphan', owner: 'user-3'),
              Line(SyncEntityType.memoryToAssetV2),
              Line(SyncEntityType.memoryV2),
            ],
          ],
          tags: const ['native-differs'],
          note:
              'Flutter reports success (returned: true) for a stream with no SyncCompleteV1. The native app treats it as incomplete, prunes nothing and does not report success. The tables are equal; the result is not.',
        ),
      ],
      tags: const ['native-differs'],
    ),
    Scenario(
      'prune_reachability',
      'SyncCompleteV1 deletes assets no path reaches. Six paths: owner, partner, album, space, space album, space library. Each later sync removes one path.',
      [
        SyncPlan([_pruneWorld()]),
        SyncPlan([
          _pruneStep([
            Line(SyncEntityType.albumToAssetDeleteV1, {'assetId': 'asset-album'}),
          ]),
        ]),
        SyncPlan([
          _pruneStep([
            Line(SyncEntityType.sharedSpaceToAssetDeleteV1, {'assetId': 'asset-space'}),
          ]),
        ]),
        SyncPlan([
          _pruneStep([
            Line(SyncEntityType.sharedSpaceAlbumToAssetDeleteV1, {
              'albumId': 'album-space',
              'assetId': 'asset-space-album',
            }),
          ]),
        ]),
        SyncPlan([
          _pruneStep([Line(SyncEntityType.sharedSpaceLibraryDeleteV1)]),
        ]),
        SyncPlan([
          _pruneStep([Line(SyncEntityType.partnerDeleteV1)]),
        ]),
      ],
      server: ServerProfile(syncRequestTypes: fullDeclaredTypes()),
      tags: const ['fork'],
    ),
    ..._favoriteScenarios(fullDeclaredTypes()),
    Scenario('stacks', 'Own, partner and space stacks, a backfilled stack, and a stack delete.', [
      SyncPlan([
        [
          ..._users(),
          Line(SyncEntityType.partnerV1),
          _asset('asset-1', more: {'stackId': 'stack-1'}),
          _asset('asset-2', more: {'stackId': 'stack-1'}),
          _asset('asset-p1', owner: 'user-2', type: SyncEntityType.partnerAssetV2, more: {'stackId': 'stack-p1'}),
          _asset('asset-p2', owner: 'user-2', type: SyncEntityType.partnerAssetV2, more: {'stackId': 'stack-p1'}),
          Line(SyncEntityType.stackV1, {'primaryAssetId': 'asset-1'}),
          Line(SyncEntityType.partnerStackV1, {'id': 'stack-p1', 'ownerId': 'user-2', 'primaryAssetId': 'asset-p1'}),
          Line(SyncEntityType.partnerStackBackfillV1, {
            'id': 'stack-p0',
            'ownerId': 'user-2',
            'primaryAssetId': 'asset-p2',
          }),
          complete(),
        ],
      ]),
      SyncPlan([
        [
          Line(SyncEntityType.stackDeleteV1),
          Line(SyncEntityType.partnerStackDeleteV1, {'stackId': 'stack-p1'}),
          complete(),
        ],
      ]),
    ]),
    Scenario(
      'memory_links_before_memories',
      'Memory links arriving before their memory and assets are stored once both exist; a link to a memory that never arrives is dropped by Flutter.',
      [
        SyncPlan(
          [
            [
              ..._users(),
              Line(SyncEntityType.memoryToAssetV2),
              Line(SyncEntityType.memoryToAssetV2, {'assetId': 'asset-2'}),
              _asset('asset-1'),
              _asset('asset-2'),
              Line(SyncEntityType.memoryV2),
              Line(SyncEntityType.memoryToAssetV2, {'memoryId': 'memory-never', 'assetId': 'asset-1'}),
              complete(),
            ],
          ],
          tags: const ['native-differs'],
          note:
              'The link to memory-never has no memory in the stream. Flutter parks it and drops it at SyncCompleteV1. The native app stores links as they arrive, with no foreign keys, so memory_asset keeps that row. Compare every other row.',
        ),
      ],
    ),
    Scenario(
      'stock_server_subset',
      'A stock Immich 3.4.2 server: no fork request types, no declared types; stock entity types only.',
      [
        SyncPlan([
          [
            ..._users(),
            Line(SyncEntityType.partnerV1),
            _asset('asset-1', type: SyncEntityType.assetV1),
            _exif('asset-1'),
            _asset('asset-p1', owner: 'user-2', type: SyncEntityType.partnerAssetV1),
            Line(SyncEntityType.albumV1),
            Line(SyncEntityType.albumUserV1, {'userId': 'user-1', 'role': 'owner'}),
            Line(SyncEntityType.albumToAssetV1),
            Line(SyncEntityType.memoryV1),
            Line(SyncEntityType.memoryToAssetV1),
            Line(SyncEntityType.assetFaceV1, {'personId': 'person-1'}),
            Line(SyncEntityType.personV1),
            complete(),
          ],
        ]),
      ],
      server: const ServerProfile(major: 3, minor: 4, patch: 2),
    ),
    ..._requestTypeScenarios(),
    Scenario(
      'unknown_entity_type',
      'A line whose type this client does not know. Flutter aborts the whole sync with an error; there is no skip.',
      [
        SyncPlan(
          [
            [..._users().take(1), Line(SyncEntityType.userV1)],
          ],
          allowThrow: true,
          rawTail: ['{"type":"FutureThingV9","data":{},"ack":"FutureThingV9|99"}'],
          tags: const ['native-undefined'],
          note:
              'FutureThingV9 is not a SyncEntityType this client knows. The parser null-checks the decoded type, so the call throws '
              'and the lines before it are lost for this run (the batch was never acked). The native app holds an unknown '
              'type back: it is not acknowledged, so the server sends it again.',
        ),
      ],
      tags: const ['native-undefined'],
    ),
  ];
}

List<String> fullDeclaredTypes() => recordedRequestTypes.map((t) => t.toJson()).toList();

List<Line> _pruneWorld() => [
  ..._users(),
  Line(SyncEntityType.partnerV1),
  _asset('asset-own'),
  _asset('asset-partner', owner: 'user-2', type: SyncEntityType.partnerAssetV2),
  Line(SyncEntityType.albumV2, {'thumbnailAssetId': null}),
  Line(SyncEntityType.albumUserV1, {'userId': 'user-1', 'role': 'owner'}),
  _asset('asset-album', owner: 'user-3', type: SyncEntityType.albumAssetCreateV2),
  Line(SyncEntityType.albumToAssetV1, {'assetId': 'asset-album'}),
  Line(SyncEntityType.sharedSpaceV1),
  Line(SyncEntityType.sharedSpaceMemberV1),
  _asset('asset-space', owner: 'user-3', type: SyncEntityType.sharedSpaceAssetCreateV1),
  Line(SyncEntityType.sharedSpaceToAssetV1, {'assetId': 'asset-space'}),
  Line(SyncEntityType.sharedSpaceAlbumV1, {'id': 'album-space'}),
  _asset('asset-space-album', owner: 'user-3', type: SyncEntityType.sharedSpaceAlbumAssetCreateV1),
  Line(SyncEntityType.sharedSpaceAlbumToAssetV1, {'albumId': 'album-space', 'assetId': 'asset-space-album'}),
  Line(SyncEntityType.libraryV1),
  _asset('asset-library', owner: 'user-3', type: SyncEntityType.libraryAssetCreateV1, more: {'libraryId': 'library-1'}),
  Line(SyncEntityType.sharedSpaceLibraryV1),
  _asset('asset-orphan', owner: 'user-3', type: SyncEntityType.albumAssetCreateV2),
  complete(),
];

List<Line> _pruneStep(List<Line> deletes) => [...deletes, complete()];

List<Scenario> _favoriteScenarios(List<String> declared) {
  List<Line> stream({required bool favoriteViaPayload}) => [
    Line(_auth),
    ..._users().skip(1),
    Line(SyncEntityType.partnerV1),
    _asset('asset-1'),
    _asset('asset-2', more: {'isFavorite': favoriteViaPayload}),
    _asset('asset-p1', owner: 'user-2', type: SyncEntityType.partnerAssetV2),
    Line(SyncEntityType.assetFavoriteV1, {'assetId': 'asset-1'}),
    Line(SyncEntityType.assetFavoriteV1, {'assetId': 'asset-p1'}),
    Line(SyncEntityType.assetFavoriteV1, {'assetId': 'asset-not-synced-yet'}),
    complete(),
  ];
  return [
    Scenario(
      'favorites_viewer_a',
      'Per-viewer favorites as user-1 sees them: favorites arrive as their own stream and set the viewer flag.',
      [
        SyncPlan([stream(favoriteViaPayload: false)]),
        SyncPlan([
          [
            Line(SyncEntityType.assetFavoriteDeleteV1, {'assetId': 'asset-1'}),
            complete(),
          ],
        ]),
      ],
      server: ServerProfile(syncRequestTypes: declared),
      tags: const ['fork'],
    ),
    Scenario(
      'favorites_viewer_b',
      'The same assets as user-2 sees them (a partner share from user-1): the payloads carry user-2\'s own favorite flags.',
      [
        SyncPlan([
          [
            Line(_auth, {'id': 'user-2', 'email': 'user2@example.com', 'name': 'User Two'}),
            Line(SyncEntityType.userV1, {'id': 'user-1', 'email': 'user1@example.com', 'name': 'User One'}),
            Line(SyncEntityType.userV1),
            Line(SyncEntityType.partnerV1, {'sharedById': 'user-1', 'sharedWithId': 'user-2'}),
            _asset('asset-1', owner: 'user-1', type: SyncEntityType.partnerAssetV2, more: {'isFavorite': false}),
            _asset('asset-2', owner: 'user-1', type: SyncEntityType.partnerAssetV2, more: {'isFavorite': true}),
            Line(SyncEntityType.assetFavoriteV1, {'assetId': 'asset-2'}),
            complete(),
          ],
        ]),
      ],
      currentUserId: 'user-2',
      server: ServerProfile(syncRequestTypes: declared),
      tags: const ['fork'],
    ),
  ];
}

List<Scenario> _requestTypeScenarios() {
  Scenario s(String id, String description, ServerProfile profile) => Scenario(
    id,
    description,
    [
      SyncPlan([
        [..._users().take(1), complete()],
      ]),
    ],
    server: profile,
    tags: const ['request-types'],
  );
  return [
    s(
      'request_types_stock_3_4_2',
      'A stock Immich 3.4.2 server declaring nothing: only stock request types, V1 variants.',
      const ServerProfile(major: 3, minor: 4, patch: 2),
    ),
    s(
      'request_types_stock_declared_empty',
      'A server that declares an empty syncRequestTypes: nothing fork-only is requested (absent is not empty).',
      const ServerProfile(major: 5, minor: 12, patch: 0, syncRequestTypes: []),
    ),
    s(
      'request_types_gallery_undeclared',
      'A Gallery 5.12 server with no syncRequestTypes field: the version rules apply, legacy fork types only.',
      const ServerProfile(major: 5, minor: 12, patch: 0),
    ),
    s(
      'request_types_gallery_declared',
      'A Gallery server declaring every type: declarations beat version checks, V2 and fork types included.',
      ServerProfile(syncRequestTypes: fullDeclaredTypes()),
    ),
    s(
      'request_types_gallery_rc_lying_version',
      'An RC image reporting the bare upstream version but declaring its types: the declaration wins.',
      ServerProfile(major: 3, minor: 4, patch: 2, syncRequestTypes: fullDeclaredTypes()),
    ),
  ];
}
