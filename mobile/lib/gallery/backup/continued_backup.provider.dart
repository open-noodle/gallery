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
  static const _unitsPerAsset = 100;
  static const _progressInterval = Duration(seconds: 1);

  final _log = Logger('ContinuedBackup');
  final _sinceLastReport = Stopwatch();

  ContinuedBackupStopReason? _stopReason;
  Completer<void> _stopped = Completer<void>();
  int _total = 0;
  int _baseline = 0;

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
    void Function()? removeListener;
    var success = false;

    try {
      if (user != null) {
        await backup.getBackupStatus(user.id);
        final start = ref.read(backupProvider);
        _total = start.remainderCount;
        _baseline = start.backupCount;
        _sinceLastReport
          ..reset()
          ..start();
        removeListener = backup.addListener(_onBackupChanged, fireImmediately: false);

        // Only hashed files can upload, so upload what is ready while the rest hash, then upload those
        final hashing = ref.read(backgroundSyncProvider).hashAssets().catchError((Object error, StackTrace stack) {
          _log.warning('Hashing failed', error, stack);
        });
        await backup.startForegroundBackup(user.id);
        await Future.any([hashing, _stopped.future]);
        if (_stopReason == null && ref.read(appConfigProvider).backup.enabled) {
          await backup.startForegroundBackup(user.id);
        }
      }
      success = _stopReason == null;
    } catch (error, stack) {
      _log.severe('Continued backup failed', error, stack);
    } finally {
      removeListener?.call();
      _sinceLastReport.stop();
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

  void _onBackupChanged(BackupState backupState) {
    if (_sinceLastReport.elapsed < _progressInterval) {
      return;
    }
    _sinceLastReport
      ..reset()
      ..start();
    unawaited(
      _report(backupState).catchError((Object error, StackTrace stack) {
        _log.warning('Could not report progress', error, stack);
      }),
    );
  }

  // iOS ends tasks that look stuck first, so a long video has to move the bar too: count each file's own progress
  Future<void> _report(BackupState backupState) {
    final t = StaticTranslations.instance;
    final done = min(max(backupState.backupCount - _baseline, 0), _total);
    final inFlight = backupState.uploadItems.values.where((item) => item.isFailed != true).map((item) => item.progress);
    final fraction = inFlight.fold<double>(0, (sum, progress) => sum + progress);
    final total = _total * _unitsPerAsset;
    final completed = min(done * _unitsPerAsset + (fraction * _unitsPerAsset).round(), total);
    final subtitle = _stopReason == ContinuedBackupStopReason.wifiLost
        ? t.continued_backup_stopped_wifi
        : t.continued_backup_progress(done: done, total: _total);
    return _host.updateProgress(completed, total, subtitle);
  }
}
