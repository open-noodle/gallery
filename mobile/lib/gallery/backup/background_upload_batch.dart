import 'package:background_downloader/background_downloader.dart';
import 'package:immich_mobile/domain/models/asset/base_asset.model.dart';
import 'package:immich_mobile/gallery/backup/failed_upload_cooldown.dart';

const _batchSize = 100;
const _maxFailuresPerRun = 100;
const _enqueueChunkSize = 10;

/// Fills one background batch from [candidates], skipping files that recently failed and handing tasks over in small
/// chunks. A refresh run has 20 seconds, so a run that ends early keeps what it already queued.
///
/// Returns how many tasks were enqueued.
Future<int> enqueueBackgroundBatch(
  List<LocalAsset> candidates, {
  required Future<UploadTask?> Function(LocalAsset asset) buildTask,
  required Future<void> Function(List<UploadTask> tasks) enqueue,
  required bool Function() shouldStop,
  required FailedUploadCooldown cooldown,
}) async {
  final pending = <UploadTask>[];
  var enqueued = 0;
  var failures = 0;

  Future<void> flush() async {
    if (pending.isEmpty) {
      return;
    }
    await enqueue(List.of(pending));
    enqueued += pending.length;
    pending.clear();
  }

  try {
    for (final asset in candidates) {
      if (shouldStop() || enqueued + pending.length >= _batchSize || failures >= _maxFailuresPerRun) {
        break;
      }
      if (cooldown.isCoolingDown(asset.id)) {
        continue;
      }

      final task = await buildTask(asset);
      if (task == null) {
        cooldown.record(asset.id);
        failures++;
        continue;
      }

      pending.add(task);
      if (pending.length >= _enqueueChunkSize) {
        await flush();
      }
    }

    if (!shouldStop()) {
      await flush();
    }
  } finally {
    await cooldown.save();
  }

  return enqueued;
}
