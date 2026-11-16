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
  // Files in flight at once. Each mostly waits on iCloud, which hands a video over in minutes even when the network is
  // fast, so more of them at once moves more data.
  static const _uploadWorkers = 6;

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
    await logEndedRuns();
    final t = StaticTranslations.instance;
    final result = await _host.start(t.continued_backup_title, t.continued_backup_preparing);
    if (result != ContinuedBackupStartResult.started) {
      state = ContinuedBackupStatus.idle;
    }
    return result;
  }

  void stop() => onStop(ContinuedBackupStopReason.userStopped);

  /// Writes to the log how earlier runs ended. The phone keeps that record because the log misses what happens while
  /// iOS suspends the app.
  Future<void> logEndedRuns() async {
    try {
      for (final entry in await _host.takeEndedRuns()) {
        _log.info('Earlier run: $entry');
      }
    } catch (error, stack) {
      _log.warning('Could not read how earlier runs ended', error, stack);
    }
  }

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
    final sync = ref.read(backgroundSyncProvider);
    final user = ref.read(currentUserProvider);
    Timer? ticker;
    var success = false;
    var outcome = 'no user signed in';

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

        // Hash only what is on the phone, which takes seconds: a file only in iCloud is fingerprinted from its upload,
        // so it downloads once instead of twice. Hashing also takes the checksums the server already has by iCloud ID,
        // so the upload starts after it and does not download those.
        sync.hashOnlyOnPhone = true;
        final hashing = sync.hashAssets().catchError((Object error, StackTrace stack) {
          _log.warning('Hashing failed', error, stack);
        });
        await Future.any([hashing, _stopped.future]);
        // Workers can sit on an iCloud download for minutes after a stop, and iOS will not wait that long
        if (_stopReason == null) {
          await Future.any([
            backup.joinForegroundBackup(user.id, includeUnhashed: true, concurrentWorkers: _uploadWorkers),
            _stopped.future,
          ]);
        }
        // a run already going when this one started uploaded only hashed files, so pick up the rest
        if (_stopReason == null && ref.read(appConfigProvider).backup.enabled) {
          await Future.any([
            backup.startForegroundBackup(user.id, includeUnhashed: true, concurrentWorkers: _uploadWorkers),
            _stopped.future,
          ]);
        }
      }
      // Only an expired task failed: stopping for Wi-Fi or at the user's request is the task doing its job, and iOS
      // replaces the subtitle of a failed task with its own message
      success = _stopReason != ContinuedBackupStopReason.expired;
      if (user != null) {
        outcome = _stopReason == null ? 'the upload pass ended with nothing left it could upload' : _stopReason!.name;
      }
    } catch (error, stack) {
      outcome = 'failed: $error';
      _log.severe('Continued backup failed', error, stack);
    } finally {
      ticker?.cancel();
      sync.hashOnlyOnPhone = false;
      await _finish(success, outcome);
    }
  }

  Future<void> _finish(bool success, String outcome) async {
    final uploaded = ref.read(backupProvider.notifier).completedUploads - _baseline;
    final fullOutcome = '$outcome, $uploaded of $_total uploaded';
    _log.info('Finished: $fullOutcome');
    try {
      await _report(ref.read(backupProvider));
      await _host.finish(success, fullOutcome);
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
