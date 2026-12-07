import 'package:flutter_test/flutter_test.dart';
import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/domain/models/config/app_config.dart';
import 'package:immich_mobile/domain/models/log.model.dart';
import 'package:immich_mobile/domain/services/log.service.dart';
import 'package:immich_mobile/gallery/backup/continued_backup.provider.dart';
import 'package:immich_mobile/models/auth/auth_state.model.dart';
import 'package:immich_mobile/providers/app_life_cycle.provider.dart';
import 'package:immich_mobile/providers/auth.provider.dart';
import 'package:immich_mobile/providers/backup/backup.provider.dart';
import 'package:immich_mobile/providers/infrastructure/platform.provider.dart';
import 'package:immich_mobile/providers/websocket.provider.dart';
import 'package:immich_mobile/utils/upload_speed_calculator.dart';
import 'package:mocktail/mocktail.dart';

import '../../infrastructure/repository.mock.dart';
import '../../service.mocks.dart';

class FakeLogMessage extends Fake implements LogMessage {}

class TestAuthNotifier extends AuthNotifier {
  TestAuthNotifier(Ref ref)
    : super(
        MockAuthService(),
        MockApiService(),
        MockUserService(),
        MockSecureStorageService(),
        MockWidgetService(),
        ref,
      ) {
    state = const AuthState(
      deviceId: 'device-1',
      userId: 'user-1',
      userEmail: 'user@example.com',
      name: 'User',
      profileImagePath: '',
      isAdmin: false,
      isAuthenticated: true,
    );
  }
}

class TestWebsocketNotifier extends WebsocketNotifier {
  TestWebsocketNotifier(super.ref);

  @override
  void disconnect() {}
}

class RecordingBackupNotifier extends BackupNotifier {
  RecordingBackupNotifier() : super(MockForegroundUploadService(), MockBackgroundUploadService(), UploadSpeedManager());

  final stopReasons = <String>[];

  @override
  void stopForegroundBackup({required String reason}) => stopReasons.add(reason);
}

class ActiveContinuedBackup extends ContinuedBackupNotifier {
  @override
  ContinuedBackupStatus build() => ContinuedBackupStatus.running;
}

void main() {
  late LogService logService;
  late RecordingBackupNotifier backup;

  setUpAll(() async {
    final logRepository = MockLogRepository();
    final settingsRepository = MockSettingsRepository();
    registerFallbackValue(FakeLogMessage());
    when(() => logRepository.truncate(limit: any(named: 'limit'))).thenAnswer((_) async {});
    when(() => logRepository.insert(any())).thenAnswer((_) async => true);
    when(() => settingsRepository.appConfig).thenReturn(const AppConfig());
    logService = await LogService.init(
      logRepository: logRepository,
      settingsRepository: settingsRepository,
      storeService: MockStoreService(),
      shouldBuffer: false,
    );
  });

  tearDownAll(() => logService.dispose());

  AppLifeCycleNotifier lifeCycle({required bool continuedBackup}) {
    final lock = MockBackgroundWorkerLockService();
    when(() => lock.unlock()).thenAnswer((_) async {});
    backup = RecordingBackupNotifier();

    final container = ProviderContainer(
      overrides: [
        authProvider.overrideWith(TestAuthNotifier.new),
        websocketProvider.overrideWith(TestWebsocketNotifier.new),
        backupProvider.overrideWith((_) => backup),
        backgroundWorkerLockServiceProvider.overrideWithValue(lock),
        if (continuedBackup) continuedBackupProvider.overrideWith(ActiveContinuedBackup.new),
      ],
    );
    addTearDown(container.dispose);
    return container.read(appStateProvider.notifier);
  }

  test('leaving the app stops the foreground backup', () async {
    await lifeCycle(continuedBackup: false).handleAppPause();

    expect(backup.stopReasons, ['the app being sent to the background']);
  });

  test('leaving the app keeps the backup running during a continued backup', () async {
    await lifeCycle(continuedBackup: true).handleAppPause();

    expect(backup.stopReasons, isEmpty);
  });
}
