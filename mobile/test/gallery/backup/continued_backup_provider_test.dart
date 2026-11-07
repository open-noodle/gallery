import 'dart:async';

import 'package:drift/drift.dart' hide isNotNull, isNull;
import 'package:drift/native.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/data/db/main/database.dart';
import 'package:immich_mobile/domain/models/config/app_config.dart';
import 'package:immich_mobile/domain/models/config/backup_config.dart';
import 'package:immich_mobile/domain/models/user.model.dart';
import 'package:immich_mobile/domain/services/store.service.dart';
import 'package:immich_mobile/domain/utils/background_sync.dart';
import 'package:immich_mobile/gallery/backup/continued_backup.provider.dart';
import 'package:immich_mobile/infrastructure/repositories/store.repository.dart';
import 'package:immich_mobile/platform/continued_backup_api.g.dart';
import 'package:immich_mobile/providers/background_sync.provider.dart';
import 'package:immich_mobile/providers/infrastructure/settings.provider.dart';
import 'package:immich_mobile/providers/user.provider.dart';
import 'package:immich_mobile/services/background_upload.service.dart';
import 'package:immich_mobile/services/foreground_upload.service.dart';
import 'package:mocktail/mocktail.dart';

class MockHost extends Mock implements ContinuedBackupHostApi {}

class MockForegroundUploadService extends Mock implements ForegroundUploadService {}

class MockBackgroundUploadService extends Mock implements BackgroundUploadService {}

class MockBackgroundSync extends Mock implements BackgroundSyncManager {}

class TestCurrentUser extends StateNotifier<UserDto?> implements CurrentUserProvider {
  TestCurrentUser() : super(_user);

  @override
  dynamic noSuchMethod(Invocation invocation) => super.noSuchMethod(invocation);
}

void main() {
  late MockHost host;
  late MockForegroundUploadService uploads;
  late MockBackgroundSync sync;
  late ProviderContainer container;
  late Completer<void> hashing;
  late Completer<void> firstPass;
  late bool backupEnabled;
  late Drift db;
  var uploadRuns = 0;

  setUpAll(() async {
    TestWidgetsFlutterBinding.ensureInitialized();
    registerFallbackValue(Completer<void>());
    registerFallbackValue(const UploadCallbacks());
    db = Drift(DatabaseConnection(NativeDatabase.memory(), closeStreamsSynchronously: true));
    await StoreService.init(storeRepository: StoreRepository(db));
  });

  tearDownAll(() async {
    await db.close();
  });

  setUp(() {
    host = MockHost();
    uploads = MockForegroundUploadService();
    sync = MockBackgroundSync();
    hashing = Completer<void>();
    firstPass = Completer<void>();
    backupEnabled = true;
    uploadRuns = 0;

    when(() => host.start(any(), any())).thenAnswer((_) async => ContinuedBackupStartResult.started);
    when(() => host.updateProgress(any(), any(), any())).thenAnswer((_) async {});
    when(() => host.finish(any())).thenAnswer((_) async {});
    when(() => sync.hashAssets()).thenAnswer((_) => hashing.future);
    when(() => sync.cancelResumeSyncs()).thenAnswer((_) async {});
    when(() => uploads.getBackupCounts(any())).thenAnswer((_) async => (total: 10, remainder: 4, processing: 0));
    when(() => uploads.uploadCandidates(any(), any(), callbacks: any(named: 'callbacks'))).thenAnswer((
      invocation,
    ) async {
      uploadRuns++;
      if (uploadRuns == 1) {
        final cancelToken = invocation.positionalArguments[1] as Completer<void>;
        await Future.any([firstPass.future, cancelToken.future]);
      }
    });

    container = ProviderContainer(
      overrides: [
        continuedBackupHostApiProvider.overrideWithValue(host),
        foregroundUploadServiceProvider.overrideWithValue(uploads),
        backgroundUploadServiceProvider.overrideWithValue(MockBackgroundUploadService()),
        backgroundSyncProvider.overrideWithValue(sync),
        currentUserProvider.overrideWith((ref) => TestCurrentUser()),
        appConfigProvider.overrideWith((ref) => AppConfig(backup: BackupConfig(enabled: backupEnabled))),
      ],
    );
    addTearDown(container.dispose);
  });

  ContinuedBackupNotifier notifier() => container.read(continuedBackupProvider.notifier);

  Future<void> pump() => Future<void>.delayed(Duration.zero);

  test('stays idle when iOS refuses the task', () async {
    when(() => host.start(any(), any())).thenAnswer((_) async => ContinuedBackupStartResult.noWifi);

    expect(await notifier().start(), ContinuedBackupStartResult.noWifi);
    expect(notifier().isActive, isFalse);
  });

  test('is active while waiting for iOS, and goes idle if iOS never launches it', () async {
    await notifier().start();
    expect(notifier().isActive, isTrue);

    notifier().onStop(ContinuedBackupStopReason.expired);

    expect(notifier().isActive, isFalse);
    verifyNever(() => host.finish(any()));
  });

  test('uploads, hashes, uploads what was hashed, then finishes successfully', () async {
    await notifier().start();
    notifier().onStarted();
    await pump();
    expect(container.read(continuedBackupProvider), ContinuedBackupStatus.running);

    firstPass.complete();
    await pump();
    expect(uploadRuns, 1);

    hashing.complete();
    await pump();
    await pump();

    expect(uploadRuns, 2);
    verify(() => host.finish(true)).called(1);
    expect(notifier().isActive, isFalse);
  });

  test('losing Wi-Fi cancels the upload and ends the task as failed', () async {
    await notifier().start();
    notifier().onStarted();
    await pump();

    notifier().onStop(ContinuedBackupStopReason.wifiLost);
    await pump();
    await pump();

    expect(uploadRuns, 1, reason: 'must not start another pass');
    verify(() => sync.cancelResumeSyncs()).called(1);
    verify(() => host.updateProgress(any(), any(), any())).called(greaterThanOrEqualTo(1));
    verify(() => host.finish(false)).called(1);
    expect(notifier().isActive, isFalse);
  });

  test('a second stop is ignored', () async {
    await notifier().start();
    notifier().onStarted();
    await pump();

    notifier().onStop(ContinuedBackupStopReason.wifiLost);
    notifier().onStop(ContinuedBackupStopReason.expired);
    await pump();
    await pump();

    verify(() => sync.cancelResumeSyncs()).called(1);
    verify(() => host.finish(false)).called(1);
  });

  test('does not restart uploads if backup was switched off meanwhile', () async {
    backupEnabled = false;
    await notifier().start();
    notifier().onStarted();
    await pump();

    firstPass.complete();
    hashing.complete();
    await pump();
    await pump();

    expect(uploadRuns, 1);
    verify(() => host.finish(true)).called(1);
  });

  test('still finishes the task when the upload throws', () async {
    when(
      () => uploads.uploadCandidates(any(), any(), callbacks: any(named: 'callbacks')),
    ).thenThrow(StateError('boom'));

    await notifier().start();
    notifier().onStarted();
    await pump();
    await pump();

    verify(() => host.finish(false)).called(1);
    expect(notifier().isActive, isFalse);
  });

  test('reports progress on a scale of the files left at the start', () async {
    await notifier().start();
    notifier().onStarted();
    await pump();
    notifier().onStop(ContinuedBackupStopReason.userStopped);
    await pump();
    await pump();

    final total = verify(() => host.updateProgress(any(), captureAny(), any())).captured.last;
    expect(total, 400);
  });
}

final _user = UserDto(
  id: 'user-1',
  email: 'user@example.com',
  name: 'User',
  profileChangedAt: DateTime(2026),
  avatarColor: AvatarColor.primary,
);
