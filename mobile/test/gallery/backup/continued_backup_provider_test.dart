import 'dart:async';

import 'package:drift/drift.dart' hide isNotNull, isNull;
import 'package:drift/native.dart';
import 'package:fake_async/fake_async.dart';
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
import 'package:immich_mobile/providers/backup/backup.provider.dart';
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
    when(() => host.finish(any(), any())).thenAnswer((_) async {});
    when(() => host.takeEndedRuns()).thenAnswer((_) async => <String>[]);
    when(() => sync.hashAssets()).thenAnswer((_) => hashing.future);
    when(() => sync.cancelResumeSyncs()).thenAnswer((_) async {});
    when(() => uploads.getBackupCounts(any())).thenAnswer((_) async => (total: 10, remainder: 4, processing: 0));
    when(
      () => uploads.uploadCandidates(
        any(),
        any(),
        callbacks: any(named: 'callbacks'),
        includeUnhashed: any(named: 'includeUnhashed'),
        concurrentWorkers: any(named: 'concurrentWorkers'),
      ),
    ).thenAnswer((invocation) async {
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
    verifyNever(() => host.finish(any(), any()));
  });

  test('hashes what is on the phone, uploads, uploads again, then finishes successfully', () async {
    await notifier().start();
    notifier().onStarted();
    await pump();
    expect(container.read(continuedBackupProvider), ContinuedBackupStatus.running);
    verify(() => sync.hashOnlyOnPhone = true).called(1);
    expect(uploadRuns, 0, reason: 'the checksums hashing adopts from the server keep those files from downloading');

    hashing.complete();
    await pump();
    await pump();
    expect(uploadRuns, 1);

    firstPass.complete();
    await pump();
    await pump();

    expect(uploadRuns, 2);
    verify(
      () => host.finish(true, 'the upload pass ended with nothing left it could upload, 0 of 4 uploaded'),
    ).called(1);
    verify(() => sync.hashOnlyOnPhone = false).called(1);
    expect(notifier().isActive, isFalse);
  });

  test('uploads files that are not hashed yet, 6 at a time', () async {
    await notifier().start();
    notifier().onStarted();
    hashing.complete();
    firstPass.complete();
    await pump();
    await pump();
    await pump();

    verify(
      () => uploads.uploadCandidates(
        any(),
        any(),
        callbacks: any(named: 'callbacks'),
        includeUnhashed: true,
        concurrentWorkers: 6,
      ),
    ).called(2);
  });

  test('losing Wi-Fi cancels the upload and ends the task without calling it a failure', () async {
    await notifier().start();
    notifier().onStarted();
    hashing.complete();
    await pump();
    await pump();

    notifier().onStop(ContinuedBackupStopReason.wifiLost);
    await pump();
    await pump();

    expect(uploadRuns, 1, reason: 'must not start another pass');
    verify(() => sync.cancelResumeSyncs()).called(1);
    verify(() => host.updateProgress(any(), any(), any())).called(greaterThanOrEqualTo(1));
    verify(() => host.finish(true, any())).called(1);
    expect(notifier().isActive, isFalse);
  });

  test('iOS expiring the task counts as a failure', () async {
    await notifier().start();
    notifier().onStarted();
    await pump();

    notifier().onStop(ContinuedBackupStopReason.expired);
    await pump();
    await pump();

    verify(() => host.finish(false, 'expired, 0 of 4 uploaded')).called(1);
  });

  test('takes how earlier runs ended before starting', () async {
    when(() => host.takeEndedRuns()).thenAnswer((_) async => ['2026-11-08 10:59:20 run ended without notice']);

    await notifier().start();

    verifyInOrder([() => host.takeEndedRuns(), () => host.start(any(), any())]);
  });

  test('a failure to read how earlier runs ended does not stop the start', () async {
    when(() => host.takeEndedRuns()).thenThrow(Exception('no channel'));

    expect(await notifier().start(), ContinuedBackupStartResult.started);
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
    verify(() => host.finish(true, any())).called(1);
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
    verify(() => host.finish(true, any())).called(1);
  });

  test('still finishes the task when the upload throws', () async {
    when(
      () => uploads.uploadCandidates(
        any(),
        any(),
        callbacks: any(named: 'callbacks'),
        includeUnhashed: any(named: 'includeUnhashed'),
        concurrentWorkers: any(named: 'concurrentWorkers'),
      ),
    ).thenThrow(StateError('boom'));

    await notifier().start();
    notifier().onStarted();
    hashing.complete();
    await pump();
    await pump();

    verify(() => host.finish(false, any())).called(1);
    expect(notifier().isActive, isFalse);
  });

  test('counts finished uploads even when a recount puts the database number back', () async {
    final subtitles = <int>[];
    when(() => host.updateProgress(any(), any(), any())).thenAnswer((invocation) async {
      subtitles.add(invocation.positionalArguments[0] as int);
    });
    await notifier().start();
    notifier().onStarted();
    hashing.complete();
    await pump();
    await pump();
    final callbacks =
        verify(
              () => uploads.uploadCandidates(
                any(),
                any(),
                callbacks: captureAny(named: 'callbacks'),
                includeUnhashed: any(named: 'includeUnhashed'),
                concurrentWorkers: any(named: 'concurrentWorkers'),
              ),
            ).captured.single
            as UploadCallbacks;

    callbacks.onSuccess!('local-1', 'remote-1');
    await container.read(backupProvider.notifier).getBackupStatus('user-1');
    firstPass.complete();
    await pump();
    await pump();
    await pump();

    expect(subtitles.last, greaterThanOrEqualTo(1000));
  });

  test('joins a backup that is already running instead of restarting it', () async {
    final backup = container.read(backupProvider.notifier);
    unawaited(backup.startForegroundBackup('user-1'));
    await pump();
    await pump();
    expect(uploadRuns, 1);

    await notifier().start();
    notifier().onStarted();
    hashing.complete();
    await pump();
    await pump();

    expect(uploadRuns, 1);
    expect(firstPass.isCompleted, isFalse);
    verifyNever(() => host.finish(any(), any()));
  });

  test('ends the task on a stop without waiting for a download that is still stuck', () async {
    when(
      () => uploads.uploadCandidates(
        any(),
        any(),
        callbacks: any(named: 'callbacks'),
        includeUnhashed: any(named: 'includeUnhashed'),
        concurrentWorkers: any(named: 'concurrentWorkers'),
      ),
    ).thenAnswer((_) => Completer<void>().future);
    await notifier().start();
    notifier().onStarted();
    hashing.complete();
    await pump();
    await pump();

    notifier().onStop(ContinuedBackupStopReason.wifiLost);
    await pump();
    await pump();
    await pump();

    verify(() => host.finish(true, any())).called(1);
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
    expect(total, 4000);
  });

  test('reports progress as soon as it starts, before any file moves', () async {
    await notifier().start();
    notifier().onStarted();
    await pump();

    verify(() => host.updateProgress(any(), 4000, any())).called(greaterThanOrEqualTo(1));
  });

  test('keeps the progress moving during a long silent download', () {
    fakeAsync((async) {
      final units = <int>[];
      when(() => host.updateProgress(any(), any(), any())).thenAnswer((invocation) async {
        units.add(invocation.positionalArguments[0] as int);
      });

      unawaited(notifier().start());
      async.flushMicrotasks();
      notifier().onStarted();
      async.elapse(const Duration(seconds: 60));

      expect(units.length, greaterThanOrEqualTo(25));
      for (var i = 1; i < units.length; i++) {
        expect(units[i], greaterThan(units[i - 1]));
      }

      notifier().onStop(ContinuedBackupStopReason.userStopped);
      async.flushMicrotasks();
      final reports = units.length;
      async.elapse(const Duration(seconds: 10));
      expect(units.length, reports, reason: 'the ticker must stop with the task');
    });
  });

  group('nextContinuedBackupUnits', () {
    int next({
      int reported = 0,
      int total = 4000,
      int done = 0,
      List<double> upload = const [],
      List<double> iCloud = const [],
    }) => nextContinuedBackupUnits(
      reported: reported,
      total: total,
      done: done,
      uploadProgress: upload,
      iCloudProgress: iCloud,
      unitsPerAsset: 1000,
    );

    test('counts an iCloud download as the first half of a file', () {
      expect(next(iCloud: [0.5]), 250);
    });

    test('counts an upload as the second half of a file', () {
      expect(next(upload: [0.5]), 750);
    });

    test('never goes backwards when a download becomes an upload or a file finishes', () {
      expect(next(reported: 900, upload: [0]), 901);
      expect(next(reported: 1990, done: 2), 2000);
    });

    test('does not reach the end until the files are done', () {
      expect(next(reported: 3999), 3999);
      expect(next(reported: 3999, done: 4), 4000);
    });

    test('stays at zero with nothing to back up', () {
      expect(next(total: 0), 0);
    });
  });
}

final _user = UserDto(
  id: 'user-1',
  email: 'user@example.com',
  name: 'User',
  profileChangedAt: DateTime(2026),
  avatarColor: AvatarColor.primary,
);
