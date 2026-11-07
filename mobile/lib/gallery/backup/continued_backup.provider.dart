import 'dart:async';
import 'dart:math';

import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/extensions/platform_extensions.dart';
import 'package:immich_mobile/generated/translations.g.dart';
import 'package:immich_mobile/platform/continued_backup_api.g.dart';
import 'package:immich_mobile/providers/background_sync.provider.dart';
import 'package:immich_mobile/providers/backup/backup.provider.dart';
import 'package:immich_mobile/providers/infrastructure/settings.provider.dart';
import 'package:immich_mobile/providers/user.provider.dart';
import 'package:logging/logging.dart';

// "Keep backing up after I leave" (iOS 26). iOS only lets BGContinuedProcessingTask start from a user action, and while
// it runs the app keeps executing, so the normal foreground backup simply carries on instead of being cancelled when
// the app is sent to the background. ContinuedBackupApiImpl.swift owns the task and tells this notifier when to stop.

enum ContinuedBackupStatus { idle, starting, running }

final continuedBackupHostApiProvider = Provider<ContinuedBackupHostApi>((ref) => ContinuedBackupHostApi());

/// False on Android, before iOS 26, and on an app built with an older SDK.
final continuedBackupSupportedProvider = FutureProvider<bool>((ref) async {
  return CurrentPlatform.isIOS && await ref.watch(continuedBackupHostApiProvider).isSupported();
});

final continuedBackupProvider = NotifierProvider<ContinuedBackupNotifier, ContinuedBackupStatus>(
  ContinuedBackupNotifier.new,
);

class ContinuedBackupNotifier extends Notifier<ContinuedBackupStatus> implements ContinuedBackupFlutterApi {
  static const _unitsPerAsset = 1000;
  static const _progressInterval = Duration(seconds: 2);

  final _log = Logger('ContinuedBackup');

  ContinuedBackupStopReason? _stopReason;
  Completer<void> _stopped = Completer<void>();
  int _total = 0;
  int _baseline = 0;
  int _reportedUnits = 0;

  @override
  ContinuedBackupStatus build() => ContinuedBackupStatus.idle;

  /// The foreground backup must survive the app being backgrounded and must not be restarted on resume.
  bool get isActive => state != ContinuedBackupStatus.idle;

  ContinuedBackupHostApi get _host => ref.read(continuedBackupHostApiProvider);

  Future<ContinuedBackupStartResult> start() async {
    if (isActive) {
      return ContinuedBackupStartResult.refused;
    }

    ContinuedBackupFlutterApi.setUp(this);
    state = ContinuedBackupStatus.starting;
    final t = StaticTranslations.instance;
    final result = await _host.start(t.continued_backup_title, t.continued_backup_preparing);
    if (result != ContinuedBackupStartResult.started) {
      state = ContinuedBackupStatus.idle;
    }
    return result;
  }

  void stop() => onStop(ContinuedBackupStopReason.userStopped);

  @override
  void onStarted() {
    unawaited(_run());
  }

  @override
  void onStop(ContinuedBackupStopReason reason) {
    // iOS never launched the task
    if (state == ContinuedBackupStatus.starting) {
      state = ContinuedBackupStatus.idle;
      return;
    }
    if (state != ContinuedBackupStatus.running || _stopReason != null) {
      return;
    }

    _log.info('Stopping: ${reason.name}');
    _stopReason = reason;
    if (!_stopped.isCompleted) {
      _stopped.complete();
    }
    ref.read(backupProvider.notifier).stopForegroundBackup(reason: 'continued backup stopped: ${reason.name}');
    unawaited(ref.read(backgroundSyncProvider).cancelResumeSyncs());
  }

  Future<void> _run() async {
    state = ContinuedBackupStatus.running;
    _stopReason = null;
    _stopped = Completer<void>();

    final backup = ref.read(backupProvider.notifier);
    final user = ref.read(currentUserProvider);
    Timer? ticker;
    var success = false;

    try {
      if (user != null) {
        await backup.getBackupStatus(user.id);
        final start = ref.read(backupProvider);
        _total = start.remainderCount;
        _baseline = backup.completedUploads;
        _reportedUnits = 0;
        // iOS expires a task whose progress stops moving, and a video can take a minute to come from iCloud
        await _report(start);
        ticker = Timer.periodic(_progressInterval, (_) => _tick());

        // Only hashed files can upload, so upload what is ready while the rest hash, then upload those
        final hashing = ref.read(backgroundSyncProvider).hashAssets().catchError((Object error, StackTrace stack) {
          _log.warning('Hashing failed', error, stack);
        });
        // Workers can sit on an iCloud download for minutes after a stop, and iOS will not wait that long
        await Future.any([backup.joinForegroundBackup(user.id), _stopped.future]);
        await Future.any([hashing, _stopped.future]);
        if (_stopReason == null && ref.read(appConfigProvider).backup.enabled) {
          await Future.any([backup.startForegroundBackup(user.id), _stopped.future]);
        }
      }
      // Only an expired task failed: stopping for Wi-Fi or at the user's request is the task doing its job, and iOS
      // replaces the subtitle of a failed task with its own message
      success = _stopReason != ContinuedBackupStopReason.expired;
    } catch (error, stack) {
      _log.severe('Continued backup failed', error, stack);
    } finally {
      ticker?.cancel();
      await _finish(success);
    }
  }

  Future<void> _finish(bool success) async {
    try {
      await _report(ref.read(backupProvider));
      await _host.finish(success);
    } catch (error, stack) {
      _log.warning('Could not finish the task', error, stack);
    }
    state = ContinuedBackupStatus.idle;
  }

  void _tick() {
    unawaited(
      _report(ref.read(backupProvider)).catchError((Object error, StackTrace stack) {
        _log.warning('Could not report progress', error, stack);
      }),
    );
  }

  Future<void> _report(BackupState backupState) {
    final t = StaticTranslations.instance;
    final done = min(max(ref.read(backupProvider.notifier).completedUploads - _baseline, 0), _total);
    final total = _total * _unitsPerAsset;
    _reportedUnits = nextContinuedBackupUnits(
      reported: _reportedUnits,
      total: total,
      done: done,
      uploadProgress: backupState.uploadItems.values
          .where((item) => item.isFailed != true)
          .map((item) => item.progress),
      iCloudProgress: backupState.iCloudDownloadProgress.values,
      unitsPerAsset: _unitsPerAsset,
    );
    final subtitle = _stopReason == ContinuedBackupStopReason.wifiLost
        ? t.continued_backup_stopped_wifi
        : t.continued_backup_progress(done: done, total: _total);
    return _host.updateProgress(_reportedUnits, total, subtitle);
  }
}

/// The next value for the progress bar. Each file counts its iCloud download as the first half and its upload as the
/// second, and the value always moves forward: while real work is in flight, a quiet moment must not look like a stall.
int nextContinuedBackupUnits({
  required int reported,
  required int total,
  required int done,
  required Iterable<double> uploadProgress,
  required Iterable<double> iCloudProgress,
  required int unitsPerAsset,
}) {
  final inFlight =
      iCloudProgress.fold<double>(0, (sum, progress) => sum + progress / 2) +
      uploadProgress.fold<double>(0, (sum, progress) => sum + 0.5 + progress / 2);
  final measured = min(done * unitsPerAsset + (inFlight * unitsPerAsset).round(), total);
  if (measured > reported) {
    return measured;
  }
  // The last unit is left for real completion
  return max(reported, min(reported + 1, total - 1));
}
