// Runs recorded sync streams through the REAL SyncStreamService, SyncApiRepository (NDJSON parsing, request building,
// batching), SyncStreamRepository and GallerySyncStreamRepository against an in-memory Drift database. Only the network
// (an in-memory http client), the ack endpoint, the server info endpoint and the device-side repositories (local assets,
// trash mirror, permissions: none of them touch remote tables) are replaced.
import 'dart:collection';
import 'dart:convert';

import 'package:drift/drift.dart';
import 'package:drift/native.dart';
import 'package:http/http.dart' as http;
import 'package:immich_mobile/data/db/main/database.dart';
import 'package:immich_mobile/domain/models/store.model.dart';
import 'package:immich_mobile/domain/models/sync_event.model.dart';
import 'package:immich_mobile/domain/models/user.model.dart';
import 'package:immich_mobile/domain/services/store.service.dart';
import 'package:immich_mobile/domain/services/sync_stream.service.dart';
import 'package:immich_mobile/entities/store.entity.dart';
import 'package:immich_mobile/infrastructure/repositories/store.repository.dart';
import 'package:immich_mobile/infrastructure/repositories/sync_api.repository.dart';
import 'package:immich_mobile/models/server_info/server_version.model.dart';
import 'package:mocktail/mocktail.dart';
import 'package:openapi/api.dart';
import 'package:sqlite3/sqlite3.dart' as raw;

import '../../../api.mocks.dart';
import '../../../infrastructure/repository.mock.dart';
import '../../../repository.mocks.dart';
import '../../../service.mocks.dart';
import 'canonical_export.dart';

class _MockApiClient extends Mock implements ApiClient {}

/// What the fake server declares: its version and, optionally, `features.syncRequestTypes` (null = field absent).
class ServerProfile {
  const ServerProfile({this.major = 5, this.minor = 12, this.patch = 0, this.syncRequestTypes});
  final int major;
  final int minor;
  final int patch;
  final List<String>? syncRequestTypes;

  Map<String, Object?> toJson() => {'version': '$major.$minor.$patch', 'syncRequestTypes': syncRequestTypes};
}

/// Streams a sync response is made of: one NDJSON text per HTTP request the service sends.
class _FakeHttpClient extends Fake implements http.Client {
  _FakeHttpClient(this.responses);
  final Queue<String> responses;
  final List<Map<String, Object?>> requests = [];

  @override
  Future<http.StreamedResponse> send(http.BaseRequest request) async {
    final body = jsonDecode((request as http.Request).body) as Map<String, Object?>;
    requests.add(body);
    if (responses.isEmpty) {
      throw StateError('the service asked for stream #${requests.length}, but the scenario recorded fewer');
    }
    return http.StreamedResponse(Stream.value(utf8.encode(responses.removeFirst())), 200);
  }
}

class _InjectedSyncApiRepository extends SyncApiRepository {
  _InjectedSyncApiRepository(super.api, this._client);
  final http.Client _client;

  @override
  Future<void> streamChanges(
    Future<void> Function(List<SyncEvent>, Function() abort, Function() reset) onData, {
    required ServerVersion serverVersion,
    Set<String>? supportedSyncTypes,
    Function()? onReset,
    int batchSize = 5000,
    http.Client? httpClient,
    Future<void>? abortSignal,
  }) => super.streamChanges(
    onData,
    serverVersion: serverVersion,
    supportedSyncTypes: supportedSyncTypes,
    onReset: onReset,
    batchSize: batchSize,
    httpClient: _client,
    abortSignal: abortSignal,
  );
}

ServerFeaturesDto _features(List<String>? syncRequestTypes) => ServerFeaturesDto(
  configFile: false,
  duplicateDetection: false,
  email: false,
  facialRecognition: false,
  importFaces: false,
  map: true,
  oauth: false,
  oauthAutoLaunch: false,
  ocr: false,
  passwordLogin: true,
  peopleStatistics: false,
  realtimeTranscoding: false,
  reverseGeocoding: true,
  s3Storage: false,
  search: true,
  sidecar: true,
  smartSearch: false,
  smartSearchHasCutoff: false,
  trash: true,
  syncRequestTypes: syncRequestTypes == null ? const Optional.absent() : Optional.present(syncRequestTypes),
);

/// What one `SyncStreamService.sync()` call did.
class SyncCallResult {
  SyncCallResult({required this.returned, required this.requests, required this.ackDeletes, this.thrown, this.error});
  final bool returned;

  /// The runtime type of the error the call failed with, when it failed (messages are not part of the contract).
  final String? thrown;

  /// The error text, for debugging a scenario; never written to a fixture.
  final Object? error;

  /// One entry per HTTP request: the request types sent and the acks sent while that stream was processed.
  final List<Map<String, Object?>> requests;

  /// Types whose stored ack the pre-sync migration tasks deleted.
  final List<String> ackDeletes;

  Map<String, Object?> toJson() => {
    'returned': returned,
    'thrown': ?thrown,
    'requests': requests,
    'ackDeletes': ackDeletes,
  };
}

Drift? _storeDb;

class SyncHarness {
  SyncHarness._(this.db, this.rawDb, this._api, this._syncApi, this._serverApi, this._apiClient);

  final Drift db;

  /// The SQLite handle under [db], so a populated database can be copied into a new harness.
  final raw.Database rawDb;
  final MockApiService _api;
  final MockSyncApi _syncApi;
  final MockServerApi _serverApi;
  final _MockApiClient _apiClient;
  final List<String> _ackDeletes = [];
  ServerProfile profile = const ServerProfile();

  static Future<SyncHarness> create({String currentUserId = 'user-1', SyncHarness? copyOf}) async {
    final rawDb = copyOf == null ? raw.sqlite3.openInMemory() : raw.sqlite3.copyIntoMemory(copyOf.rawDb);
    final db = Drift(DatabaseConnection(NativeDatabase.opened(rawDb), closeStreamsSynchronously: true));
    // `Store` is bound to the first StoreService of the process, so one preference store serves the whole file and is
    // emptied per scenario.
    _storeDb ??= Drift(DatabaseConnection(NativeDatabase.memory(), closeStreamsSynchronously: true));
    await StoreService.init(storeRepository: StoreRepository(_storeDb!), listenUpdates: false);
    await Store.clear();
    await Store.put(
      StoreKey.currentUser,
      UserDto(
        id: currentUserId,
        email: '$currentUserId@example.com',
        name: currentUserId,
        isAdmin: false,
        updatedAt: DateTime.utc(2026),
        profileChangedAt: DateTime.utc(2026),
        avatarColor: AvatarColor.primary,
      ),
    );
    final h = SyncHarness._(db, rawDb, MockApiService(), MockSyncApi(), MockServerApi(), _MockApiClient());
    when(() => h._api.apiClient).thenReturn(h._apiClient);
    when(() => h._api.syncApi).thenReturn(h._syncApi);
    when(() => h._api.serverInfoApi).thenReturn(h._serverApi);
    when(() => h._apiClient.basePath).thenReturn('http://sync.fixture/api');
    registerFallbackValue(SyncAckSetDto());
    registerFallbackValue(SyncAckDeleteDto());
    when(() => h._syncApi.deleteSyncAck(any())).thenAnswer((inv) async {
      final dto = inv.positionalArguments.first as SyncAckDeleteDto;
      h._ackDeletes.addAll((dto.types.orElse(null) ?? const <SyncEntityType>[]).map((t) => t.name));
    });
    when(() => h._serverApi.getServerVersion()).thenAnswer(
      (_) async => ServerVersionResponseDto(
        major: h.profile.major,
        minor: h.profile.minor,
        patch_: h.profile.patch,
        prerelease: null,
        featureLevel: 1,
      ),
    );
    when(() => h._serverApi.getServerFeatures()).thenAnswer((_) async => _features(h.profile.syncRequestTypes));
    return h;
  }

  Future<void> dispose() async {
    await Store.clear();
    await db.close();
  }

  /// One `sync()` call. [streams] are the NDJSON bodies of the HTTP requests it makes: normally one, two when the first
  /// contains SyncResetV1 (the service then asks again).
  Future<SyncCallResult> sync(List<String> streams, {bool allowThrow = false}) async {
    final client = _FakeHttpClient(Queue.of(streams));
    final localAssets = MockLocalAssetRepository();
    final trashed = MockTrashedLocalAssetRepository();
    final migration = MockSyncMigrationRepository();
    when(() => migration.v20260128CopyExifWidthHeightToAsset()).thenAnswer((_) async {});
    final syncApi = _InjectedSyncApiRepository(_api, client);
    final service = SyncStreamService(
      syncApiRepository: syncApi,
      syncStreamRepository: db.syncStreamRepository,
      gallerySyncStreamRepository: db.syncStreamRepository.gallery,
      localAssetRepository: localAssets,
      trashedLocalAssetRepository: trashed,
      assetMediaRepository: MockAssetMediaRepository(),
      permissionRepository: MockPermissionRepository(),
      syncMigrationRepository: migration,
      api: _api,
    );
    _ackDeletes.clear();
    // Acks are attributed to the request that is open when they are sent.
    final perRequest = <List<String>>[];
    when(() => _syncApi.sendSyncAck(any())).thenAnswer((inv) async {
      final dto = inv.positionalArguments.first as SyncAckSetDto;
      final index = client.requests.length - 1;
      while (perRequest.length <= index) {
        perRequest.add([]);
      }
      perRequest[index].addAll(dto.acks);
    });
    var returned = false;
    String? thrown;
    Object? failure;
    try {
      returned = await service.sync();
    } catch (error) {
      if (!allowThrow) {
        rethrow;
      }
      thrown = error.runtimeType.toString();
      failure = error;
    }
    if (thrown == null && client.responses.isNotEmpty) {
      throw StateError('${client.responses.length} recorded stream(s) were never requested');
    }
    return SyncCallResult(
      returned: returned,
      requests: [
        for (var i = 0; i < client.requests.length; i++)
          {
            'types': ((client.requests[i]['types'] as List?) ?? const []).cast<String>(),
            'acks': i < perRequest.length ? perRequest[i] : <String>[],
          },
      ],
      ackDeletes: List.of(_ackDeletes),
      thrown: thrown,
      error: failure,
    );
  }

  Future<Map<String, Object?>> tables() => exportCanonicalTables(db);
}
