import 'dart:convert';

import 'package:immich_mobile/domain/models/store.model.dart';
import 'package:immich_mobile/entities/store.entity.dart';

/// Files a background run could not prepare, kept so the next runs try other files first.
///
/// Candidates come newest first, so without this the same refused files fill every batch. iCloud refuses files for
/// a while and then serves them again (error 1005 arrives in batches), which is why this is a cooldown and not a
/// block list. Only background runs read it: opening the app still retries everything.
class FailedUploadCooldown {
  static const window = Duration(hours: 6);
  static const maxEntries = 2000;

  FailedUploadCooldown(this._failedAt, {DateTime Function()? now}) : _now = now ?? DateTime.now;

  factory FailedUploadCooldown.load({DateTime Function()? now}) {
    final stored = Store.tryGet(StoreKey.backgroundUploadCooldown);
    return FailedUploadCooldown(stored == null ? {} : _decode(stored), now: now);
  }

  final Map<String, int> _failedAt;
  final DateTime Function() _now;

  static Map<String, int> _decode(String stored) {
    try {
      return (jsonDecode(stored) as Map<String, dynamic>).cast<String, int>();
    } on Object {
      return {};
    }
  }

  bool isCoolingDown(String assetId) {
    final failedAt = _failedAt[assetId];
    return failedAt != null && _now().millisecondsSinceEpoch - failedAt < window.inMilliseconds;
  }

  void record(String assetId) {
    _failedAt.remove(assetId);
    _failedAt[assetId] = _now().millisecondsSinceEpoch;
  }

  Future<void> save() {
    final oldest = _now().millisecondsSinceEpoch - window.inMilliseconds;
    _failedAt.removeWhere((_, failedAt) => failedAt <= oldest);
    // Map keeps insertion order and record() re-inserts, so the first keys are the oldest failures
    final excess = _failedAt.length - maxEntries;
    if (excess > 0) {
      _failedAt.keys.take(excess).toList().forEach(_failedAt.remove);
    }
    return Store.put(StoreKey.backgroundUploadCooldown, jsonEncode(_failedAt));
  }
}
