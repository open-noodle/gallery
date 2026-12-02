import 'dart:async';
import 'dart:io';

import 'package:drift/drift.dart' hide isNotNull, isNull;
import 'package:drift/native.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:immich_mobile/data/db/main/database.dart';
import 'package:immich_mobile/domain/models/store.model.dart';
import 'package:immich_mobile/domain/services/asset.service.dart';
import 'package:immich_mobile/domain/services/store.service.dart';
import 'package:immich_mobile/entities/store.entity.dart';
import 'package:immich_mobile/infrastructure/repositories/backup.repository.dart';
import 'package:immich_mobile/infrastructure/repositories/storage.repository.dart';
import 'package:immich_mobile/infrastructure/repositories/store.repository.dart';
import 'package:immich_mobile/platform/connectivity_api.g.dart';
import 'package:immich_mobile/repositories/asset_media.repository.dart';
import 'package:immich_mobile/repositories/upload.repository.dart';
import 'package:immich_mobile/services/foreground_upload.service.dart';
import 'package:mocktail/mocktail.dart';
import 'package:photo_manager/photo_manager.dart';

import '../../fixtures/asset.stub.dart';

class MockUploadRepository extends Mock implements UploadRepository {}

class MockStorageRepository extends Mock implements StorageRepository {}

class MockBackupRepository extends Mock implements BackupRepository {}

class MockConnectivityApi extends Mock implements ConnectivityApi {}

class MockAssetMediaRepository extends Mock implements AssetMediaRepository {}

class MockAssetService extends Mock implements AssetService {}

class MockAssetEntity extends Mock implements AssetEntity {}

void main() {
  late ForegroundUploadService service;
  late Drift db;
  late MockUploadRepository uploads;
  late Directory dir;

  setUpAll(() async {
    TestWidgetsFlutterBinding.ensureInitialized();
    registerFallbackValue(File(''));
    registerFallbackValue(LocalAssetStub.image1);
    db = Drift(DatabaseConnection(NativeDatabase.memory(), closeStreamsSynchronously: true));
    await StoreService.init(storeRepository: StoreRepository(db));
    await Store.put(StoreKey.deviceId, 'device-1');
  });

  tearDownAll(() async {
    await db.close();
  });

  setUp(() async {
    dir = await Directory.systemTemp.createTemp('stale_cancel');
    addTearDown(() => dir.delete(recursive: true));
    final file = await File('${dir.path}/video.mov').create();

    final entity = MockAssetEntity();
    when(() => entity.isLivePhoto).thenReturn(false);
    final storage = MockStorageRepository();
    when(() => storage.getAssetEntityForAsset(any())).thenAnswer((_) async => entity);
    when(() => storage.isAssetAvailableLocally(any())).thenAnswer((_) async => true);
    when(() => storage.getFileForAsset(any())).thenAnswer((_) async => file);
    final assets = MockAssetService();
    when(() => assets.getLocalAsset(any())).thenAnswer((_) async => null);
    final media = MockAssetMediaRepository();
    when(() => media.getOriginalFilename(any())).thenAnswer((_) async => 'video.mov');

    uploads = MockUploadRepository();
    when(
      () => uploads.uploadFile(
        file: any(named: 'file'),
        originalFileName: any(named: 'originalFileName'),
        fields: any(named: 'fields'),
        cancelToken: any(named: 'cancelToken'),
        onProgress: any(named: 'onProgress'),
        logContext: any(named: 'logContext'),
      ),
    ).thenAnswer((_) async => UploadResult.cancelled());

    service = ForegroundUploadService(uploads, storage, MockBackupRepository(), MockConnectivityApi(), media, assets);
  });

  test('a run that was already cancelled leaves the flag shared with its replacement alone', () async {
    final cancelled = Completer<void>()..complete();

    await service.uploadSingleAsset(LocalAssetStub.image1, cancelled, callbacks: const UploadCallbacks());

    expect(service.shouldAbortUpload, isFalse);
  });

  test('a cancel that did not come from the run token still stops everything', () async {
    await service.uploadSingleAsset(LocalAssetStub.image1, Completer<void>(), callbacks: const UploadCallbacks());

    expect(service.shouldAbortUpload, isTrue);
  });
}
