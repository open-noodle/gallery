import 'dart:async';

import 'package:drift/drift.dart' as drift;
import 'package:drift/native.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:immich_mobile/data/db/main/database.dart';
import 'package:immich_mobile/domain/models/asset/base_asset.model.dart';
import 'package:immich_mobile/domain/models/store.model.dart';
import 'package:immich_mobile/domain/models/sync_event.model.dart';
import 'package:immich_mobile/domain/services/store.service.dart';
import 'package:immich_mobile/domain/services/sync_stream.service.dart';
import 'package:immich_mobile/entities/store.entity.dart';
import 'package:immich_mobile/infrastructure/repositories/gallery_sync_stream.repository.dart';
import 'package:immich_mobile/infrastructure/repositories/local_asset.repository.dart';
import 'package:immich_mobile/infrastructure/repositories/store.repository.dart';
import 'package:immich_mobile/infrastructure/repositories/sync_api.repository.dart';
import 'package:immich_mobile/infrastructure/repositories/sync_stream.repository.dart';
import 'package:immich_mobile/infrastructure/repositories/trashed_local_asset.repository.dart';
import 'package:immich_mobile/models/server_info/server_version.model.dart';
import 'package:immich_mobile/repositories/asset_media.repository.dart';
import 'package:mocktail/mocktail.dart';
import 'package:openapi/api.dart';

import '../../api.mocks.dart';
import '../../fixtures/asset.stub.dart';
import '../../fixtures/sync_stream.stub.dart';
import '../../fixtures/user.stub.dart';
import '../../infrastructure/repository.mock.dart';
import '../../repository.mocks.dart';
import '../../service.mocks.dart';

class _AbortCallbackWrapper {
  const _AbortCallbackWrapper();

  bool call() => false;
}

class _MockAbortCallbackWrapper extends Mock implements _AbortCallbackWrapper {}

/// Records every repository method the service calls, so a test can see whether an entity
/// type reached any handler at all. Every public method on both repositories returns `Future<void>`.
class _RecordingSyncStreamRepository implements SyncStreamRepository {
  final List<Symbol> calls;
  _RecordingSyncStreamRepository(this.calls);

  @override
  dynamic noSuchMethod(Invocation invocation) {
    calls.add(invocation.memberName);
    return Future<void>.value();
  }
}

class _RecordingGallerySyncStreamRepository implements GallerySyncStreamRepository {
  final List<Symbol> calls;
  _RecordingGallerySyncStreamRepository(this.calls);

  @override
  dynamic noSuchMethod(Invocation invocation) {
    calls.add(invocation.memberName);
    return Future<void>.value();
  }
}

/// A /server/features response; [syncRequestTypes] defaults to ABSENT — the shape an
/// older fork server (no capability signalling) produces.
ServerFeaturesDto makeServerFeatures({Optional<List<String>?> syncRequestTypes = const Optional.absent()}) =>
    ServerFeaturesDto(
      backups: false,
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
      syncRequestTypes: syncRequestTypes,
    );

void main() {
  late SyncStreamService sut;
  late SyncStreamRepository mockSyncStreamRepo;
  late GallerySyncStreamRepository mockGallerySyncStreamRepo;
  late SyncApiRepository mockSyncApiRepo;
  late LocalAssetRepository mockLocalAssetRepo;
  late TrashedLocalAssetRepository mockTrashedLocalAssetRepo;
  late AssetMediaRepository mockAssetMediaRepo;
  late MockPermissionRepository mockPermissionRepo;
  late MockApiService mockApi;
  late MockServerApi mockServerApi;
  late MockSyncMigrationRepository mockSyncMigrationRepo;
  late Future<void> Function(List<SyncEvent>, Function(), Function()) handleEventsCallback;
  late _MockAbortCallbackWrapper mockAbortCallbackWrapper;
  late _MockAbortCallbackWrapper mockResetCallbackWrapper;
  late Drift db;
  late bool hasManageMediaPermission;

  setUpAll(() async {
    TestWidgetsFlutterBinding.ensureInitialized();
    debugDefaultTargetPlatformOverride = TargetPlatform.android;
    registerFallbackValue(LocalAssetStub.image1);
    registerFallbackValue(const ServerVersion(major: 2, minor: 5, patch: 0));

    db = Drift(drift.DatabaseConnection(NativeDatabase.memory(), closeStreamsSynchronously: true));
    await StoreService.init(storeRepository: StoreRepository(db));
  });

  tearDownAll(() async {
    debugDefaultTargetPlatformOverride = null;
    await Store.clear();
    await db.close();
  });

  Future<bool> successHandler(Invocation _) async => true;

  setUp(() async {
    mockSyncStreamRepo = MockSyncStreamRepository();
    mockGallerySyncStreamRepo = MockGallerySyncStreamRepository();
    mockSyncApiRepo = MockSyncApiRepository();
    mockLocalAssetRepo = MockLocalAssetRepository();
    mockTrashedLocalAssetRepo = MockTrashedLocalAssetRepository();
    mockAssetMediaRepo = MockAssetMediaRepository();
    mockPermissionRepo = MockPermissionRepository();
    mockAbortCallbackWrapper = _MockAbortCallbackWrapper();
    mockResetCallbackWrapper = _MockAbortCallbackWrapper();
    mockApi = MockApiService();
    mockServerApi = MockServerApi();
    mockSyncMigrationRepo = MockSyncMigrationRepository();

    when(() => mockAbortCallbackWrapper()).thenReturn(false);

    when(
      () => mockSyncApiRepo.streamChanges(
        any(),
        serverVersion: any(named: 'serverVersion'),
        abortSignal: any(named: 'abortSignal'),
      ),
    ).thenAnswer((invocation) async {
      handleEventsCallback = invocation.positionalArguments.first;
    });

    when(
      () => mockSyncApiRepo.streamChanges(
        any(),
        onReset: any(named: 'onReset'),
        serverVersion: any(named: 'serverVersion'),
        supportedSyncTypes: any(named: 'supportedSyncTypes'),
        abortSignal: any(named: 'abortSignal'),
      ),
    ).thenAnswer((invocation) async {
      handleEventsCallback = invocation.positionalArguments.first;
    });

    when(() => mockSyncApiRepo.ack(any())).thenAnswer((_) async => {});
    when(() => mockSyncApiRepo.deleteSyncAck(any())).thenAnswer((_) async => {});

    when(() => mockApi.serverInfoApi).thenReturn(mockServerApi);
    when(() => mockServerApi.getServerVersion()).thenAnswer(
      (_) async => ServerVersionResponseDto(major: 1, minor: 132, patch_: 0, prerelease: null, featureLevel: 1),
    );
    // Default: a server that predates capability signalling (no syncRequestTypes field).
    when(() => mockServerApi.getServerFeatures()).thenAnswer((_) async => makeServerFeatures());

    when(() => mockSyncStreamRepo.updateUsersV1(any())).thenAnswer(successHandler);
    when(() => mockSyncStreamRepo.deleteUsersV1(any())).thenAnswer(successHandler);
    when(() => mockSyncStreamRepo.updatePartnerV1(any())).thenAnswer(successHandler);
    when(() => mockSyncStreamRepo.deletePartnerV1(any())).thenAnswer(successHandler);
    when(() => mockSyncStreamRepo.updateAssetsV1(any())).thenAnswer(successHandler);
    when(
      () => mockSyncStreamRepo.updateAssetsV1(any(), debugLabel: any(named: 'debugLabel')),
    ).thenAnswer(successHandler);
    when(() => mockSyncStreamRepo.deleteAssetsV1(any())).thenAnswer(successHandler);
    when(
      () => mockSyncStreamRepo.deleteAssetsV1(any(), debugLabel: any(named: 'debugLabel')),
    ).thenAnswer(successHandler);
    when(() => mockSyncStreamRepo.updateAssetsExifV1(any())).thenAnswer(successHandler);
    when(
      () => mockSyncStreamRepo.updateAssetsExifV1(any(), debugLabel: any(named: 'debugLabel')),
    ).thenAnswer(successHandler);
    when(() => mockSyncStreamRepo.updateMemoriesV2(any())).thenAnswer(successHandler);
    when(() => mockSyncStreamRepo.deleteMemoriesV1(any())).thenAnswer(successHandler);
    when(() => mockSyncStreamRepo.updateMemoryAssetsV1(any())).thenAnswer(successHandler);
    when(() => mockSyncStreamRepo.deleteMemoryAssetsV1(any())).thenAnswer(successHandler);
    when(
      () => mockSyncStreamRepo.updateStacksV1(any(), debugLabel: any(named: 'debugLabel')),
    ).thenAnswer(successHandler);
    when(
      () => mockSyncStreamRepo.deleteStacksV1(any(), debugLabel: any(named: 'debugLabel')),
    ).thenAnswer(successHandler);
    when(() => mockSyncStreamRepo.updateUserMetadatasV1(any())).thenAnswer(successHandler);
    when(() => mockSyncStreamRepo.deleteUserMetadatasV1(any())).thenAnswer(successHandler);
    when(() => mockSyncStreamRepo.updatePeopleV1(any())).thenAnswer(successHandler);
    when(() => mockSyncStreamRepo.deletePeopleV1(any())).thenAnswer(successHandler);
    when(() => mockSyncStreamRepo.updateAssetFacesV1(any())).thenAnswer(successHandler);
    when(() => mockSyncStreamRepo.deleteAssetFacesV1(any())).thenAnswer(successHandler);
    // Shared-space sync handlers — wired in PR 1. Stubbed here so the
    // parameterized dispatch tests can route sharedSpace* events through
    // all 14 case arms without falling into the default arm.
    when(() => mockGallerySyncStreamRepo.updateSharedSpacesV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.deleteSharedSpacesV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.updateSharedSpaceMembersV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.deleteSharedSpaceMembersV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.updateSharedSpaceAssetsV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.updateSharedSpaceAssetExifsV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.updateSharedSpaceToAssetsV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.deleteSharedSpaceToAssetsV1(any())).thenAnswer(successHandler);
    // Library sync handlers — wired in PR 2 Task 33/34. Stubbed here so the
    // dispatch tests can route a libraryV1/libraryDeleteV1 event without
    // falling through to the default case (which would log a warning).
    when(() => mockGallerySyncStreamRepo.updateLibrariesV1(any())).thenAnswer(successHandler);
    when(
      () => mockGallerySyncStreamRepo.deleteLibrariesV1(any(), currentUserId: any(named: 'currentUserId')),
    ).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.updateLibraryAssetsV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.deleteLibraryAssetsV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.updateLibraryAssetExifsV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.updateSharedSpaceLibrariesV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.deleteSharedSpaceLibrariesV1(any())).thenAnswer(successHandler);
    // SharedSpaceAlbum sync handlers — Phase 2B Slice B1.
    when(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumsV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.deleteSharedSpaceAlbumsV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumLinksV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.deleteSharedSpaceAlbumLinksV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumToAssetsV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.deleteSharedSpaceAlbumToAssetsV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumAssetsV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumAssetExifsV1(any())).thenAnswer(successHandler);
    // gallery-fork (#1041): per-member "hidden from my timeline" album rows.
    when(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumHiddenV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.deleteSharedSpaceAlbumHiddenV1(any())).thenAnswer(successHandler);
    // Folder sync handlers — M-2 gap fill.
    when(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumFoldersV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.deleteSharedSpaceAlbumFoldersV1(any())).thenAnswer(successHandler);
    // Per-user favorites sync handlers (#763).
    when(() => mockGallerySyncStreamRepo.updateAssetFavoritesV1(any())).thenAnswer(successHandler);
    when(() => mockGallerySyncStreamRepo.deleteAssetFavoritesV1(any())).thenAnswer(successHandler);
    when(() => mockSyncMigrationRepo.v20260128CopyExifWidthHeightToAsset()).thenAnswer(successHandler);

    sut = SyncStreamService(
      syncApiRepository: mockSyncApiRepo,
      syncStreamRepository: mockSyncStreamRepo,
      gallerySyncStreamRepository: mockGallerySyncStreamRepo,
      localAssetRepository: mockLocalAssetRepo,
      trashedLocalAssetRepository: mockTrashedLocalAssetRepo,
      assetMediaRepository: mockAssetMediaRepo,
      permissionRepository: mockPermissionRepo,
      api: mockApi,
      syncMigrationRepository: mockSyncMigrationRepo,
    );

    when(() => mockLocalAssetRepo.getAssetsFromBackupAlbums(any())).thenAnswer((_) async => {});
    when(() => mockTrashedLocalAssetRepo.trashLocalAsset(any())).thenAnswer((_) async {});
    when(() => mockTrashedLocalAssetRepo.getToRestore()).thenAnswer((_) async => []);
    when(() => mockTrashedLocalAssetRepo.applyRestoredAssets(any())).thenAnswer((_) async {});
    hasManageMediaPermission = false;
    when(() => mockPermissionRepo.hasManageMediaPermission()).thenAnswer((_) async => hasManageMediaPermission);
    when(() => mockAssetMediaRepo.deleteAll(any())).thenAnswer((invocation) async {
      final ids = invocation.positionalArguments.first as List<String>;
      return ids;
    });
    when(() => mockAssetMediaRepo.restoreAssetsFromTrash(any())).thenAnswer((_) async => []);
    await Store.put(StoreKey.manageLocalMediaAndroid, false);
  });

  Future<void> simulateEvents(List<SyncEvent> events) async {
    await sut.sync();
    await handleEventsCallback(events, mockAbortCallbackWrapper.call, mockResetCallbackWrapper.call);
  }

  group("SyncStreamService - _handleEvents", () {
    test("processes events and acks successfully when handlers succeed", () async {
      final events = [
        SyncStreamStub.userDeleteV1,
        SyncStreamStub.userV1Admin,
        SyncStreamStub.userV1User,
        SyncStreamStub.partnerDeleteV1,
        SyncStreamStub.partnerV1,
      ];

      await simulateEvents(events);

      verifyInOrder([
        () => mockSyncStreamRepo.deleteUsersV1(any()),
        () => mockSyncApiRepo.ack(["2"]),
        () => mockSyncStreamRepo.updateUsersV1(any()),
        () => mockSyncApiRepo.ack(["5"]),
        () => mockSyncStreamRepo.deletePartnerV1(any()),
        () => mockSyncApiRepo.ack(["4"]),
        () => mockSyncStreamRepo.updatePartnerV1(any()),
        () => mockSyncApiRepo.ack(["3"]),
      ]);
      verifyNever(() => mockAbortCallbackWrapper());
    });

    test("processes final batch correctly", () async {
      final events = [SyncStreamStub.userDeleteV1, SyncStreamStub.userV1Admin];

      await simulateEvents(events);

      verifyInOrder([
        () => mockSyncStreamRepo.deleteUsersV1(any()),
        () => mockSyncApiRepo.ack(["2"]),
        () => mockSyncStreamRepo.updateUsersV1(any()),
        () => mockSyncApiRepo.ack(["1"]),
      ]);
      verifyNever(() => mockAbortCallbackWrapper());
    });

    test("does not process or ack when event list is empty", () async {
      await simulateEvents([]);

      verifyNever(() => mockSyncStreamRepo.updateUsersV1(any()));
      verifyNever(() => mockSyncStreamRepo.deleteUsersV1(any()));
      verifyNever(() => mockSyncStreamRepo.updatePartnerV1(any()));
      verifyNever(() => mockSyncStreamRepo.deletePartnerV1(any()));
      verifyNever(() => mockAbortCallbackWrapper());
      verifyNever(() => mockSyncApiRepo.ack(any()));
    });

    test("syncCompleteV1 triggers pruneAssets (mobile-3)", () async {
      when(() => mockGallerySyncStreamRepo.pruneAssets()).thenAnswer((_) async {});
      when(() => mockGallerySyncStreamRepo.flushDeferredMemoryAssetsV1()).thenAnswer((_) async {});

      await simulateEvents([
        const SyncEvent(type: SyncEntityType.syncCompleteV1, data: 'complete', ack: 'ack-complete'),
      ]);

      verify(() => mockGallerySyncStreamRepo.pruneAssets()).called(1);
    });

    // Memory -> asset links parked because their asset had not been streamed yet are replayed
    // once the stream is done. It has to happen BEFORE the GC: pruneAssets drops assets that are
    // no longer reachable and cascades the links away with them, so flushing afterwards would
    // re-add links for assets the GC just decided to remove.
    test("syncCompleteV1 replays deferred memory asset links before pruning", () async {
      final calls = <String>[];
      when(() => mockGallerySyncStreamRepo.flushDeferredMemoryAssetsV1()).thenAnswer((_) async {
        calls.add('flush');
      });
      when(() => mockGallerySyncStreamRepo.pruneAssets()).thenAnswer((_) async {
        calls.add('prune');
      });

      await simulateEvents([
        const SyncEvent(type: SyncEntityType.syncCompleteV1, data: 'complete', ack: 'ack-complete'),
      ]);

      expect(calls, ['flush', 'prune']);
    });

    test("aborts and stops processing if cancelled during iteration", () async {
      final cancellation = Completer<void>();

      sut = SyncStreamService(
        syncApiRepository: mockSyncApiRepo,
        syncStreamRepository: mockSyncStreamRepo,
        gallerySyncStreamRepository: mockGallerySyncStreamRepo,
        localAssetRepository: mockLocalAssetRepo,
        trashedLocalAssetRepository: mockTrashedLocalAssetRepo,
        assetMediaRepository: mockAssetMediaRepo,
        permissionRepository: mockPermissionRepo,
        cancellation: cancellation,
        api: mockApi,
        syncMigrationRepository: mockSyncMigrationRepo,
      );
      await sut.sync();

      final events = [SyncStreamStub.userDeleteV1, SyncStreamStub.userV1Admin, SyncStreamStub.partnerDeleteV1];

      when(() => mockSyncStreamRepo.deleteUsersV1(any())).thenAnswer((_) async {
        cancellation.complete();
      });

      await handleEventsCallback(events, mockAbortCallbackWrapper.call, mockResetCallbackWrapper.call);

      verify(() => mockSyncStreamRepo.deleteUsersV1(any())).called(1);
      verifyNever(() => mockSyncStreamRepo.updateUsersV1(any()));
      verifyNever(() => mockSyncStreamRepo.deletePartnerV1(any()));

      verify(() => mockAbortCallbackWrapper()).called(1);

      verify(() => mockSyncApiRepo.ack(["2"])).called(1);
    });

    test("aborts and stops processing if cancelled before processing batch", () async {
      final cancellation = Completer<void>();

      final processingCompleter = Completer<void>();
      bool handler1Started = false;
      when(() => mockSyncStreamRepo.deleteUsersV1(any())).thenAnswer((_) async {
        handler1Started = true;
        return processingCompleter.future;
      });

      sut = SyncStreamService(
        syncApiRepository: mockSyncApiRepo,
        syncStreamRepository: mockSyncStreamRepo,
        gallerySyncStreamRepository: mockGallerySyncStreamRepo,
        localAssetRepository: mockLocalAssetRepo,
        trashedLocalAssetRepository: mockTrashedLocalAssetRepo,
        assetMediaRepository: mockAssetMediaRepo,
        permissionRepository: mockPermissionRepo,
        cancellation: cancellation,
        api: mockApi,
        syncMigrationRepository: mockSyncMigrationRepo,
      );

      await sut.sync();

      final events = [SyncStreamStub.userDeleteV1, SyncStreamStub.userV1Admin, SyncStreamStub.partnerDeleteV1];

      final processingFuture = handleEventsCallback(
        events,
        mockAbortCallbackWrapper.call,
        mockResetCallbackWrapper.call,
      );
      await pumpEventQueue();

      expect(handler1Started, isTrue);

      // Signal cancellation while handler 1 is waiting
      cancellation.complete();
      await pumpEventQueue();

      processingCompleter.complete();
      await processingFuture;

      verifyNever(() => mockSyncStreamRepo.updateUsersV1(any()));

      verify(() => mockSyncApiRepo.ack(["2"])).called(1);
    });

    test("processes memory sync events successfully", () async {
      final events = [
        SyncStreamStub.memoryV1,
        SyncStreamStub.memoryDeleteV1,
        SyncStreamStub.memoryToAssetV1,
        SyncStreamStub.memoryToAssetDeleteV1,
      ];

      await simulateEvents(events);

      verifyInOrder([
        () => mockSyncStreamRepo.updateMemoriesV2(any()),
        () => mockSyncApiRepo.ack(["5"]),
        () => mockSyncStreamRepo.deleteMemoriesV1(any()),
        () => mockSyncApiRepo.ack(["6"]),
        () => mockSyncStreamRepo.updateMemoryAssetsV1(any()),
        () => mockSyncApiRepo.ack(["7"]),
        () => mockSyncStreamRepo.deleteMemoryAssetsV1(any()),
        () => mockSyncApiRepo.ack(["8"]),
      ]);
      verifyNever(() => mockAbortCallbackWrapper());
    });

    test("processes mixed memory and user events in correct order", () async {
      final events = [
        SyncStreamStub.memoryDeleteV1,
        SyncStreamStub.userV1Admin,
        SyncStreamStub.memoryToAssetV1,
        SyncStreamStub.memoryV1,
      ];

      await simulateEvents(events);

      verifyInOrder([
        () => mockSyncStreamRepo.deleteMemoriesV1(any()),
        () => mockSyncApiRepo.ack(["6"]),
        () => mockSyncStreamRepo.updateUsersV1(any()),
        () => mockSyncApiRepo.ack(["1"]),
        () => mockSyncStreamRepo.updateMemoryAssetsV1(any()),
        () => mockSyncApiRepo.ack(["7"]),
        () => mockSyncStreamRepo.updateMemoriesV2(any()),
        () => mockSyncApiRepo.ack(["5"]),
      ]);
      verifyNever(() => mockAbortCallbackWrapper());
    });

    test("handles memory sync failure gracefully", () async {
      when(() => mockSyncStreamRepo.updateMemoriesV2(any())).thenThrow(Exception("Memory sync failed"));

      final events = [SyncStreamStub.memoryV1, SyncStreamStub.userV1Admin];

      expect(() async => await simulateEvents(events), throwsA(isA<Exception>()));
    });

    test("processes memory asset events with correct data types", () async {
      final events = [SyncStreamStub.memoryToAssetV1];

      await simulateEvents(events);

      verify(() => mockSyncStreamRepo.updateMemoryAssetsV1(any())).called(1);
      verify(() => mockSyncApiRepo.ack(["7"])).called(1);
    });

    test("processes memory delete events with correct data types", () async {
      final events = [SyncStreamStub.memoryDeleteV1];

      await simulateEvents(events);

      verify(() => mockSyncStreamRepo.deleteMemoriesV1(any())).called(1);
      verify(() => mockSyncApiRepo.ack(["6"])).called(1);
    });

    test("processes memory create/update events with correct data types", () async {
      final events = [SyncStreamStub.memoryV1];

      await simulateEvents(events);

      verify(() => mockSyncStreamRepo.updateMemoriesV2(any())).called(1);
      verify(() => mockSyncApiRepo.ack(["5"])).called(1);
    });

    test("processes memory v2 events", () async {
      final events = [SyncStreamStub.memoryV2, SyncStreamStub.memoryToAssetV2];

      await simulateEvents(events);

      verifyInOrder([
        () => mockSyncStreamRepo.updateMemoriesV2(any()),
        () => mockSyncApiRepo.ack(["9"]),
        () => mockSyncStreamRepo.updateMemoryAssetsV1(any()),
        () => mockSyncApiRepo.ack(["10"]),
      ]);
    });

    // --- gallery-fork: parameterized dispatch arm tests ---
    //
    // sync_stream.service.dart has 24 case arms for shared-space and library
    // sync entity types. A typo in any one of them would send events to the
    // wrong repository method (or the default arm, which silently logs and
    // skips). The repository handlers are exhaustively covered by
    // sync_stream_repository_test.dart; these tests verify the dispatch
    // routing one level up. They are structured as individual test cases so
    // a single-arm failure is easy to identify in CI output.

    group('SyncStreamService - library dispatch arms', () {
      test('libraryV1 → updateLibrariesV1', () async {
        await simulateEvents([SyncStreamStub.libraryV1]);
        verify(() => mockGallerySyncStreamRepo.updateLibrariesV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['library-v1-ack'])).called(1);
      });

      test('libraryDeleteV1 → deleteLibrariesV1 (no-op when no currentUser in Store)', () async {
        // The dispatch reads Store.tryGet(currentUser) to pass into the
        // sweep handler. In this isolated test the store has no user row,
        // so the dispatch logs a warning and does NOT call the handler.
        // We verify the SKIP path: event is still acked (forward progress
        // is essential — we cannot wedge on a missing store) and the
        // repository method is NOT called.
        await simulateEvents([SyncStreamStub.libraryDeleteV1]);
        verifyNever(
          () => mockGallerySyncStreamRepo.deleteLibrariesV1(any(), currentUserId: any(named: 'currentUserId')),
        );
        // The event is still acked — the dispatch must not wedge when
        // there's no current user. (If you change the contract to wedge,
        // update this assertion.)
        verify(() => mockSyncApiRepo.ack(['library-delete-ack'])).called(1);
      });

      test('libraryAssetCreateV1 → updateLibraryAssetsV1', () async {
        await simulateEvents([SyncStreamStub.libraryAssetCreateV1]);
        verify(() => mockGallerySyncStreamRepo.updateLibraryAssetsV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['lib-asset-create-ack'])).called(1);
      });

      test('libraryAssetBackfillV1 → updateLibraryAssetsV1 (same handler as create)', () async {
        await simulateEvents([SyncStreamStub.libraryAssetBackfillV1]);
        verify(() => mockGallerySyncStreamRepo.updateLibraryAssetsV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['lib-asset-backfill-ack'])).called(1);
      });

      test('libraryAssetDeleteV1 → deleteLibraryAssetsV1', () async {
        await simulateEvents([SyncStreamStub.libraryAssetDeleteV1]);
        verify(() => mockGallerySyncStreamRepo.deleteLibraryAssetsV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['lib-asset-delete-ack'])).called(1);
      });

      test('libraryAssetExifCreateV1 → updateLibraryAssetExifsV1', () async {
        await simulateEvents([SyncStreamStub.libraryAssetExifCreateV1]);
        verify(() => mockGallerySyncStreamRepo.updateLibraryAssetExifsV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['lib-asset-exif-create-ack'])).called(1);
      });

      test('libraryAssetExifBackfillV1 → updateLibraryAssetExifsV1 (same handler)', () async {
        await simulateEvents([SyncStreamStub.libraryAssetExifBackfillV1]);
        verify(() => mockGallerySyncStreamRepo.updateLibraryAssetExifsV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['lib-asset-exif-backfill-ack'])).called(1);
      });

      test('sharedSpaceLibraryV1 → updateSharedSpaceLibrariesV1', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceLibraryV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceLibrariesV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['shared-space-library-v1-ack'])).called(1);
      });

      test('sharedSpaceLibraryBackfillV1 → updateSharedSpaceLibrariesV1 (same handler)', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceLibraryBackfillV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceLibrariesV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['shared-space-library-backfill-ack'])).called(1);
      });

      test('sharedSpaceLibraryDeleteV1 → deleteSharedSpaceLibrariesV1', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceLibraryDeleteV1]);
        verify(() => mockGallerySyncStreamRepo.deleteSharedSpaceLibrariesV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['shared-space-library-delete-ack'])).called(1);
      });
    });

    group('SyncStreamService - shared space dispatch arms (PR 1 gap fill)', () {
      test('sharedSpaceV1 → updateSharedSpacesV1', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpacesV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['shared-space-v1-ack'])).called(1);
      });

      test('sharedSpaceDeleteV1 → deleteSharedSpacesV1', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceDeleteV1]);
        verify(() => mockGallerySyncStreamRepo.deleteSharedSpacesV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['shared-space-delete-ack'])).called(1);
      });

      test('sharedSpaceMemberV1 → updateSharedSpaceMembersV1', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceMemberV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceMembersV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['shared-space-member-v1-ack'])).called(1);
      });

      test('sharedSpaceMemberBackfillV1 → updateSharedSpaceMembersV1 (same handler)', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceMemberBackfillV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceMembersV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['shared-space-member-backfill-ack'])).called(1);
      });

      test('sharedSpaceMemberDeleteV1 → deleteSharedSpaceMembersV1', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceMemberDeleteV1]);
        verify(() => mockGallerySyncStreamRepo.deleteSharedSpaceMembersV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['shared-space-member-delete-ack'])).called(1);
      });
    });

    // --- gallery-fork: SharedSpaceAlbum dispatch arm tests (Phase 2B) ---
    //
    // Parameterized tests, one per handler arm (plus backfill variants and
    // deletes), asserting that each of the 15 entity types routes to the
    // correct SyncStreamRepository method and is acked. The absorbed-invariant
    // assertion (personal album handlers never called) is in the handler-level
    // test (sync_stream_repository_test.dart).
    group('SyncStreamService - shared space album dispatch arms', () {
      test('sharedSpaceAlbumV1 → updateSharedSpaceAlbumsV1', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumsV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-album-v1-ack'])).called(1);
      });

      test('sharedSpaceAlbumBackfillV1 → updateSharedSpaceAlbumsV1 (same handler as create)', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumBackfillV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumsV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-album-backfill-ack'])).called(1);
      });

      test('sharedSpaceAlbumDeleteV1 → deleteSharedSpaceAlbumsV1', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumDeleteV1]);
        verify(() => mockGallerySyncStreamRepo.deleteSharedSpaceAlbumsV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-album-delete-ack'])).called(1);
      });

      test('sharedSpaceAlbumLinkV1 → updateSharedSpaceAlbumLinksV1', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumLinkV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumLinksV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-album-link-v1-ack'])).called(1);
      });

      test('sharedSpaceAlbumLinkBackfillV1 → updateSharedSpaceAlbumLinksV1 (same handler)', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumLinkBackfillV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumLinksV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-album-link-backfill-ack'])).called(1);
      });

      test('sharedSpaceAlbumLinkDeleteV1 → deleteSharedSpaceAlbumLinksV1', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumLinkDeleteV1]);
        verify(() => mockGallerySyncStreamRepo.deleteSharedSpaceAlbumLinksV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-album-link-delete-ack'])).called(1);
      });

      test('sharedSpaceAlbumToAssetV1 → updateSharedSpaceAlbumToAssetsV1', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumToAssetV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumToAssetsV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-album-to-asset-v1-ack'])).called(1);
      });

      test('sharedSpaceAlbumToAssetBackfillV1 → updateSharedSpaceAlbumToAssetsV1 (same handler)', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumToAssetBackfillV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumToAssetsV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-album-to-asset-backfill-ack'])).called(1);
      });

      test('sharedSpaceAlbumToAssetDeleteV1 → deleteSharedSpaceAlbumToAssetsV1', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumToAssetDeleteV1]);
        verify(() => mockGallerySyncStreamRepo.deleteSharedSpaceAlbumToAssetsV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-album-to-asset-delete-ack'])).called(1);
      });

      test('sharedSpaceAlbumAssetCreateV1 → updateSharedSpaceAlbumAssetsV1', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumAssetCreateV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumAssetsV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-asset-create-ack'])).called(1);
      });

      test('sharedSpaceAlbumAssetUpdateV1 → updateSharedSpaceAlbumAssetsV1 (same handler)', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumAssetUpdateV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumAssetsV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-asset-update-ack'])).called(1);
      });

      test('sharedSpaceAlbumAssetBackfillV1 → updateSharedSpaceAlbumAssetsV1 (same handler)', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumAssetBackfillV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumAssetsV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-asset-backfill-ack'])).called(1);
      });

      test('sharedSpaceAlbumAssetExifCreateV1 → updateSharedSpaceAlbumAssetExifsV1', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumAssetExifCreateV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumAssetExifsV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-exif-create-ack'])).called(1);
      });

      test('sharedSpaceAlbumAssetExifUpdateV1 → updateSharedSpaceAlbumAssetExifsV1 (same handler)', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumAssetExifUpdateV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumAssetExifsV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-exif-update-ack'])).called(1);
      });

      test('sharedSpaceAlbumAssetExifBackfillV1 → updateSharedSpaceAlbumAssetExifsV1 (same handler)', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumAssetExifBackfillV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumAssetExifsV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-exif-backfill-ack'])).called(1);
      });

      // gallery-fork (#1041): per-member "hidden from my timeline" album rows.
      test('stores a hidden row from a SharedSpaceAlbumHiddenV1 upsert', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumHiddenV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumHiddenV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-album-hidden-v1-ack'])).called(1);
      });

      test('stores a hidden row from a SharedSpaceAlbumHiddenBackfillV1 event', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumHiddenBackfillV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumHiddenV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-album-hidden-backfill-ack'])).called(1);
      });

      test('removes the row on SharedSpaceAlbumHiddenDeleteV1', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumHiddenDeleteV1]);
        verify(() => mockGallerySyncStreamRepo.deleteSharedSpaceAlbumHiddenV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-album-hidden-delete-ack'])).called(1);
      });

      // M-2 — the three SharedSpaceAlbumFolder* dispatch arms had no coverage: Dart's switch
      // exhaustiveness only proves each case is HANDLED, not that it calls the RIGHT handler, so
      // swapping the delete arm to call the upsert handler would compile and every other test
      // would still pass. Follows the exact pattern above (15/15 other SharedSpaceAlbum* types).
      test('sharedSpaceAlbumFolderV1 → updateSharedSpaceAlbumFoldersV1', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumFolderV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumFoldersV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-album-folder-v1-ack'])).called(1);
      });

      test('sharedSpaceAlbumFolderBackfillV1 → updateSharedSpaceAlbumFoldersV1 (same handler as create)', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumFolderBackfillV1]);
        verify(() => mockGallerySyncStreamRepo.updateSharedSpaceAlbumFoldersV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-album-folder-backfill-ack'])).called(1);
      });

      test('sharedSpaceAlbumFolderDeleteV1 → deleteSharedSpaceAlbumFoldersV1', () async {
        await simulateEvents([SyncStreamStub.sharedSpaceAlbumFolderDeleteV1]);
        verify(() => mockGallerySyncStreamRepo.deleteSharedSpaceAlbumFoldersV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['sa-album-folder-delete-ack'])).called(1);
      });
    });

    // --- gallery-fork: per-user favorites dispatch arm tests (#763) ---
    group('SyncStreamService - asset favorites dispatch arms', () {
      test('assetFavoriteV1 → updateAssetFavoritesV1', () async {
        await simulateEvents([SyncStreamStub.assetFavoriteV1]);
        verify(() => mockGallerySyncStreamRepo.updateAssetFavoritesV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['asset-favorite-v1-ack'])).called(1);
      });

      test('assetFavoriteDeleteV1 → deleteAssetFavoritesV1', () async {
        await simulateEvents([SyncStreamStub.assetFavoriteDeleteV1]);
        verify(() => mockGallerySyncStreamRepo.deleteAssetFavoritesV1(any())).called(1);
        verify(() => mockSyncApiRepo.ack(['asset-favorite-delete-ack'])).called(1);
      });
    });
  });

  group("SyncStreamService - pending reset", () {
    SyncEvent pendingReset(SyncRequestType type, String ack) => SyncEvent(
      type: SyncEntityType.syncPendingResetV1,
      data: SyncPendingResetV1(type: type),
      ack: ack,
    );

    setUp(() {
      when(() => mockSyncStreamRepo.resetAssetOcrV1()).thenAnswer((_) async {});
    });

    test("resets OCR and acks the event", () async {
      await simulateEvents([pendingReset(SyncRequestType.assetOcrV1, "1")]);

      verifyInOrder([
        () => mockSyncStreamRepo.resetAssetOcrV1(),
        () => mockSyncApiRepo.ack(["1"]),
      ]);
    });

    test("acks each reset individually", () async {
      await simulateEvents([
        pendingReset(SyncRequestType.assetOcrV1, "1"),
        pendingReset(SyncRequestType.assetOcrV1, "2"),
      ]);

      verifyInOrder([
        () => mockSyncStreamRepo.resetAssetOcrV1(),
        () => mockSyncApiRepo.ack(["1"]),
        () => mockSyncStreamRepo.resetAssetOcrV1(),
        () => mockSyncApiRepo.ack(["2"]),
      ]);
    });

    test("throws and does not ack an unsupported reset", () async {
      await expectLater(simulateEvents([pendingReset(SyncRequestType.usersV1, "1")]), throwsA(isA<UnsupportedError>()));

      verifyNever(() => mockSyncStreamRepo.resetAssetOcrV1());
      verifyNever(() => mockSyncApiRepo.ack(any()));
    });
  });

  group("SyncStreamService - server version", () {
    Future<ServerVersion> syncWith(ServerVersionResponseDto dto) async {
      when(() => mockServerApi.getServerVersion()).thenAnswer((_) async => dto);

      await sut.sync();

      final captured = verify(
        () => mockSyncApiRepo.streamChanges(
          any(),
          onReset: any(named: 'onReset'),
          serverVersion: captureAny(named: 'serverVersion'),
          abortSignal: any(named: 'abortSignal'),
        ),
      ).captured;
      return captured.single as ServerVersion;
    }

    test("supports pending resets from feature level 3", () async {
      final version = await syncWith(
        ServerVersionResponseDto(major: 3, minor: 4, patch_: 0, prerelease: null, featureLevel: 3),
      );

      expect(version.supportsSyncPendingReset, isTrue);
    });

    test("does not support pending resets below feature level 3", () async {
      final version = await syncWith(
        ServerVersionResponseDto(major: 3, minor: 4, patch_: 0, prerelease: null, featureLevel: 2),
      );

      expect(version.supportsSyncPendingReset, isFalse);
    });
  });

  group("SyncStreamService - remote trash & restore", () {
    setUp(() async {
      await Store.put(StoreKey.manageLocalMediaAndroid, true);
      hasManageMediaPermission = true;
    });

    tearDown(() async {
      await Store.put(StoreKey.manageLocalMediaAndroid, false);
      hasManageMediaPermission = false;
    });

    test("moves backed up local and merged assets to device trash when remote trash events are received", () async {
      final localAsset = LocalAssetStub.image1.copyWith(id: 'local-only', checksum: 'checksum-local', remoteId: null);
      final mergedAsset = LocalAssetStub.image2.copyWith(
        id: 'merged-local',
        checksum: 'checksum-merged',
        remoteId: 'remote-merged',
      );
      final assetsByAlbum = {
        'album-a': [localAsset],
        'album-b': [mergedAsset],
      };
      when(() => mockLocalAssetRepo.getAssetsFromBackupAlbums(any())).thenAnswer((invocation) async {
        final Iterable<String> requestedRemoteIds = invocation.positionalArguments.first as Iterable<String>;
        expect(requestedRemoteIds.toSet(), equals({'remote-1', 'remote-2', 'remote-3'}));
        return assetsByAlbum;
      });

      when(() => mockAssetMediaRepo.deleteAll(any())).thenAnswer((invocation) async {
        final ids = invocation.positionalArguments.first as List<String>;
        expect(ids, unorderedEquals(['local-only', 'merged-local']));
        return ids;
      });

      final events = [
        SyncStreamStub.assetTrashed(
          id: 'remote-1',
          checksum: localAsset.checksum!,
          ack: 'asset-remote-local-1',
          trashedAt: DateTime(2025, 5, 1),
        ),
        SyncStreamStub.assetTrashed(
          id: 'remote-2',
          checksum: mergedAsset.checksum!,
          ack: 'asset-remote-merged-2',
          trashedAt: DateTime(2025, 5, 2),
        ),
        SyncStreamStub.assetTrashed(
          id: 'remote-3',
          checksum: 'checksum-remote-only',
          ack: 'asset-remote-only-3',
          trashedAt: DateTime(2025, 5, 3),
        ),
      ];

      await simulateEvents(events);

      final trashArgs =
          verify(() => mockTrashedLocalAssetRepo.trashLocalAsset(captureAny())).captured.single
              as Map<String, List<LocalAsset>>;
      expect(trashArgs.keys, unorderedEquals(['album-a', 'album-b']));
      expect(trashArgs['album-a'], [localAsset]);
      expect(trashArgs['album-b'], [mergedAsset]);
      verify(() => mockAssetMediaRepo.deleteAll(any())).called(1);
      verify(() => mockSyncApiRepo.ack(['asset-remote-only-3'])).called(1);
    });

    test("records only assets that were moved to device trash", () async {
      final movedAsset = LocalAssetStub.image1.copyWith(id: 'moved-local', checksum: 'checksum-moved');
      final skippedAsset = LocalAssetStub.image2.copyWith(id: 'skipped-local', checksum: 'checksum-skipped');
      when(() => mockLocalAssetRepo.getAssetsFromBackupAlbums(any())).thenAnswer(
        (_) async => {
          'album-a': [movedAsset],
          'album-b': [skippedAsset],
        },
      );
      when(() => mockAssetMediaRepo.deleteAll(any())).thenAnswer((_) async => ['moved-local']);

      final events = [
        SyncStreamStub.assetTrashed(
          id: 'remote-moved',
          checksum: movedAsset.checksum!,
          ack: 'asset-remote-moved',
          trashedAt: DateTime(2025, 5, 1),
        ),
        SyncStreamStub.assetTrashed(
          id: 'remote-skipped',
          checksum: skippedAsset.checksum!,
          ack: 'asset-remote-skipped',
          trashedAt: DateTime(2025, 5, 2),
        ),
      ];

      await simulateEvents(events);

      final trashArgs =
          verify(() => mockTrashedLocalAssetRepo.trashLocalAsset(captureAny())).captured.single
              as Map<String, List<LocalAsset>>;
      expect(trashArgs.keys, ['album-a']);
      expect(trashArgs['album-a'], [movedAsset]);
    });

    test("skips device trashing when no local assets match the remote trash payload", () async {
      final events = [
        SyncStreamStub.assetTrashed(
          id: 'remote-only',
          checksum: 'checksum-only',
          ack: 'asset-remote-only-9',
          trashedAt: DateTime(2025, 6, 1),
        ),
      ];

      await simulateEvents(events);

      verify(() => mockLocalAssetRepo.getAssetsFromBackupAlbums(any())).called(1);
      verifyNever(() => mockAssetMediaRepo.deleteAll(any()));
      verifyNever(() => mockTrashedLocalAssetRepo.trashLocalAsset(any()));
    });

    test("requests local deletions lookup by remote ids for permanent remote delete events", () async {
      when(() => mockLocalAssetRepo.getAssetsFromBackupAlbums(any())).thenAnswer((invocation) async {
        final Iterable<String> requestedRemoteIds = invocation.positionalArguments.first as Iterable<String>;
        expect(requestedRemoteIds.toSet(), equals({'remote-asset'}));
        return {};
      });

      final events = [SyncStreamStub.assetDeleteV1];

      await simulateEvents(events);

      verify(() => mockLocalAssetRepo.getAssetsFromBackupAlbums(any())).called(1);
      verifyNever(() => mockAssetMediaRepo.deleteAll(any()));
      verify(() => mockSyncStreamRepo.deleteAssetsV1(any())).called(1);
    });

    test("restores trashed local assets once the matching remote assets leave the trash", () async {
      final trashedAssets = [
        LocalAssetStub.image1.copyWith(id: 'trashed-1', checksum: 'checksum-trash', remoteId: 'remote-1'),
      ];
      when(() => mockTrashedLocalAssetRepo.getToRestore()).thenAnswer((_) async => trashedAssets);

      final restoredIds = ['trashed-1'];
      when(() => mockAssetMediaRepo.restoreAssetsFromTrash(any())).thenAnswer((invocation) async {
        final Iterable<LocalAsset> requestedAssets = invocation.positionalArguments.first as Iterable<LocalAsset>;
        expect(requestedAssets, orderedEquals(trashedAssets));
        return restoredIds;
      });

      final events = [
        SyncStreamStub.assetModified(id: 'remote-1', checksum: 'checksum-trash', ack: 'asset-remote-1-11'),
      ];

      await simulateEvents(events);

      verify(() => mockTrashedLocalAssetRepo.applyRestoredAssets(restoredIds)).called(1);
    });
  });

  group('SyncStreamService - Sync Migration', () {
    test('ensure that asset payload migrations run', () async {
      await Store.put(StoreKey.syncMigrationStatus, "[]");
      when(() => mockServerApi.getServerVersion()).thenAnswer(
        (_) async => ServerVersionResponseDto(major: 3, minor: 0, patch_: 0, prerelease: null, featureLevel: 1),
      );
      await sut.sync();

      verifyInOrder([
        () => mockSyncApiRepo.deleteSyncAck([
          SyncEntityType.assetExifV1,
          SyncEntityType.partnerAssetExifV1,
          SyncEntityType.albumAssetExifCreateV1,
          SyncEntityType.albumAssetExifUpdateV1,
        ]),
        () => mockSyncApiRepo.deleteSyncAck([
          SyncEntityType.assetV1,
          SyncEntityType.partnerAssetV1,
          SyncEntityType.albumAssetCreateV1,
          SyncEntityType.albumAssetUpdateV1,
        ]),
        () => mockSyncApiRepo.deleteSyncAck([SyncEntityType.assetV1, SyncEntityType.assetV2]),
      ]);

      // v20260128_ResetAssetV1 writes that v20260128_CopyExifWidthHeightToAsset has been completed
      verifyNever(() => mockSyncMigrationRepo.v20260128CopyExifWidthHeightToAsset());
    });

    test('ensure that migrations do not re-run', () async {
      await Store.put(
        StoreKey.syncMigrationStatus,
        '["${SyncMigrationTask.v20260128_CopyExifWidthHeightToAsset.name}"]',
      );

      when(() => mockServerApi.getServerVersion()).thenAnswer(
        (_) async => ServerVersionResponseDto(major: 3, minor: 0, patch_: 0, prerelease: null, featureLevel: 1),
      );

      await sut.sync();

      verifyNever(() => mockSyncMigrationRepo.v20260128CopyExifWidthHeightToAsset());
    });
  });

  group('SyncStreamService - sync capability detection', () {
    Set<String>? capturedSupportedTypes() {
      final captured = verify(
        () => mockSyncApiRepo.streamChanges(
          any(),
          onReset: any(named: 'onReset'),
          serverVersion: any(named: 'serverVersion'),
          supportedSyncTypes: captureAny(named: 'supportedSyncTypes'),
          abortSignal: any(named: 'abortSignal'),
        ),
      ).captured;
      return captured.single as Set<String>?;
    }

    test('passes the server-declared sync request types through to streamChanges', () async {
      when(() => mockServerApi.getServerFeatures()).thenAnswer(
        (_) async => makeServerFeatures(syncRequestTypes: const Optional.present(['AssetsV1', 'SharedSpaceAlbumsV1'])),
      );

      await sut.sync();

      expect(capturedSupportedTypes(), {'AssetsV1', 'SharedSpaceAlbumsV1'});
    });

    test('passes null when the server predates capability signalling (field absent)', () async {
      // The generated DTO's DEFAULT is Optional.present([]) — an ABSENT field must not
      // collapse into "declares nothing", which would silently disable fork sync types.
      when(() => mockServerApi.getServerFeatures()).thenAnswer((_) async => makeServerFeatures());

      await sut.sync();

      expect(capturedSupportedTypes(), isNull);
    });

    test('passes null and still syncs when the features fetch fails', () async {
      when(() => mockServerApi.getServerFeatures()).thenThrow(ApiException(500, 'boom'));

      final result = await sut.sync();

      expect(result, isTrue);
      expect(capturedSupportedTypes(), isNull);
    });

    test('the post-reset re-stream carries the same declared types', () async {
      // A server-requested reset triggers a full resync — the moment the fork tables get
      // rebuilt — so dropping the declaration there would reintroduce the empty-tables bug.
      when(
        () => mockServerApi.getServerFeatures(),
      ).thenAnswer((_) async => makeServerFeatures(syncRequestTypes: const Optional.present(['SharedSpaceAlbumsV1'])));
      var calls = 0;
      when(
        () => mockSyncApiRepo.streamChanges(
          any(),
          onReset: any(named: 'onReset'),
          serverVersion: any(named: 'serverVersion'),
          supportedSyncTypes: any(named: 'supportedSyncTypes'),
          abortSignal: any(named: 'abortSignal'),
        ),
      ).thenAnswer((invocation) async {
        calls++;
        if (calls == 1) {
          (invocation.namedArguments[const Symbol('onReset')] as Function)();
        }
      });

      await sut.sync();

      final captured = verify(
        () => mockSyncApiRepo.streamChanges(
          any(),
          onReset: any(named: 'onReset'),
          serverVersion: any(named: 'serverVersion'),
          supportedSyncTypes: captureAny(named: 'supportedSyncTypes'),
          abortSignal: any(named: 'abortSignal'),
        ),
      ).captured;
      expect(captured, hasLength(2));
      expect(captured[1], {'SharedSpaceAlbumsV1'});
    });
  });

  // A fork type without a handler would be acked and silently dropped (the fork map is reached
  // through `default`, so the compiler no longer checks exhaustiveness). Drive every entity type
  // the generated client knows through the real dispatch and require it to reach a repository.
  // This proves reachability only: a handler wired to the wrong repository method still passes.
  group("SyncStreamService - handler exhaustiveness", () {
    // Checkpoint events carry no data to store.
    const intentionallyUnhandled = {
      SyncEntityType.syncAckV1,
      // Native apps only: the Flutter app never requests the space people streams.
      SyncEntityType.sharedSpacePersonV1,
      SyncEntityType.sharedSpacePersonBackfillV1,
      SyncEntityType.sharedSpacePersonDeleteV1,
      SyncEntityType.sharedSpaceAssetFaceCreateV1,
      SyncEntityType.sharedSpaceAssetFaceUpdateV1,
      SyncEntityType.sharedSpaceAssetFaceBackfillV1,
      SyncEntityType.sharedSpacePersonFaceV1,
      SyncEntityType.sharedSpacePersonFaceBackfillV1,
      SyncEntityType.sharedSpacePersonFaceDeleteV1,
      SyncEntityType.sharedSpacePersonAliasV1,
      SyncEntityType.sharedSpacePersonAliasDeleteV1,
      SyncEntityType.faceIdentityFavoriteV1,
      SyncEntityType.faceIdentityFavoriteDeleteV1,
      SyncEntityType.personIdentityV1,
      SyncEntityType.personIdentityDeleteV1,
    };

    test("every SyncEntityType reaches a repository method", () async {
      final calls = <Symbol>[];
      sut = SyncStreamService(
        syncApiRepository: mockSyncApiRepo,
        syncStreamRepository: _RecordingSyncStreamRepository(calls),
        gallerySyncStreamRepository: _RecordingGallerySyncStreamRepository(calls),
        localAssetRepository: mockLocalAssetRepo,
        trashedLocalAssetRepository: mockTrashedLocalAssetRepo,
        assetMediaRepository: mockAssetMediaRepo,
        permissionRepository: mockPermissionRepo,
        api: mockApi,
        syncMigrationRepository: mockSyncMigrationRepo,
      );
      // libraryDeleteV1 skips its sweep without a signed-in user.
      await Store.put(StoreKey.currentUser, UserStub.admin);
      addTearDown(() => Store.delete(StoreKey.currentUser));
      await sut.sync();

      final unhandled = <SyncEntityType>[];
      for (final type in SyncEntityType.values) {
        if (intentionallyUnhandled.contains(type)) {
          continue;
        }
        calls.clear();
        final data = type == SyncEntityType.syncPendingResetV1
            ? SyncPendingResetV1(type: SyncRequestType.assetOcrV1)
            : Object();
        await handleEventsCallback([SyncEvent(type: type, data: data, ack: 'ack')], () => false, () {});
        if (calls.isEmpty) {
          unhandled.add(type);
        }
      }

      expect(unhandled, isEmpty);
    });
  });
}
