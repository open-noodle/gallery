import 'package:pigeon/pigeon.dart';

// iOS only: BGContinuedProcessingTask (iOS 26). See lib/gallery/backup/continued_backup.provider.dart.
@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/platform/continued_backup_api.g.dart',
    swiftOut: 'ios/Runner/Core/ContinuedBackup.g.swift',
    swiftOptions: SwiftOptions(includeErrorClass: false),
    dartOptions: DartOptions(),
    dartPackageName: 'immich_mobile',
  ),
)
enum ContinuedBackupStartResult { started, unsupported, noWifi, refused }

enum ContinuedBackupStopReason { wifiLost, expired, userStopped }

@HostApi()
abstract class ContinuedBackupHostApi {
  bool isSupported();

  // Must be called from a user action while the app is in the foreground
  ContinuedBackupStartResult start(String title, String subtitle);

  void updateProgress(int completed, int total, String subtitle);

  void finish(bool success);
}

@FlutterApi()
abstract class ContinuedBackupFlutterApi {
  void onStarted();

  void onStop(ContinuedBackupStopReason reason);
}
