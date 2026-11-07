import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:immich_mobile/providers/backup/backup.provider.dart';
import 'package:immich_mobile/services/background_upload.service.dart';
import 'package:immich_mobile/services/foreground_upload.service.dart';
import 'package:immich_mobile/utils/upload_speed_calculator.dart';
import 'package:mocktail/mocktail.dart';

class MockForegroundUploadService extends Mock implements ForegroundUploadService {}

class MockBackgroundUploadService extends Mock implements BackgroundUploadService {}

void main() {
  late MockForegroundUploadService uploads;
  late BackupNotifier notifier;
  late Completer<void> run;
  late List<Completer<void>> tokens;
  UploadCallbacks? callbacks;

  setUpAll(() {
    registerFallbackValue(Completer<void>());
    registerFallbackValue(const UploadCallbacks());
  });

  setUp(() {
    uploads = MockForegroundUploadService();
    notifier = BackupNotifier(uploads, MockBackgroundUploadService(), UploadSpeedManager());
    addTearDown(notifier.dispose);
    run = Completer<void>();
    tokens = [];
    when(() => uploads.getBackupCounts(any())).thenAnswer((_) async => (total: 10, remainder: 4, processing: 2));
    when(() => uploads.uploadCandidates(any(), any(), callbacks: any(named: 'callbacks'))).thenAnswer((invocation) {
      tokens.add(invocation.positionalArguments[1] as Completer<void>);
      callbacks = invocation.namedArguments[#callbacks] as UploadCallbacks;
      return run.future;
    });
  });

  Future<void> pump() => Future<void>.delayed(Duration.zero);

  test('joining leaves a running backup alone', () async {
    unawaited(notifier.startForegroundBackup('user-1'));
    await pump();

    var joined = false;
    unawaited(notifier.joinForegroundBackup('user-1').then((_) => joined = true));
    await pump();

    expect(tokens, hasLength(1));
    expect(tokens.single.isCompleted, isFalse);
    expect(joined, isFalse);

    run.complete();
    await pump();
    expect(joined, isTrue);
  });

  test('joining starts a backup when none is running', () async {
    run.complete();

    await notifier.joinForegroundBackup('user-1');

    expect(tokens, hasLength(1));
  });

  test('joining starts a new backup once the last one finished', () async {
    run.complete();
    await notifier.startForegroundBackup('user-1');

    await notifier.joinForegroundBackup('user-1');

    expect(tokens, hasLength(2));
  });

  test('joining starts a new backup once the last one was stopped', () async {
    unawaited(notifier.startForegroundBackup('user-1'));
    await pump();
    notifier.stopForegroundBackup(reason: 'test');

    unawaited(notifier.joinForegroundBackup('user-1'));
    await pump();

    expect(tokens, hasLength(2));
  });

  test('a recount from the local database does not lose finished uploads', () async {
    unawaited(notifier.startForegroundBackup('user-1'));
    await pump();

    callbacks!.onSuccess!('local-1', 'remote-1');
    callbacks!.onSuccess!('local-2', 'remote-2');
    await notifier.getBackupStatus('user-1');

    expect(notifier.state.backupCount, 6);
    expect(notifier.completedUploads, 2);
  });
}
