import 'package:background_downloader/background_downloader.dart';
import 'package:immich_mobile/extensions/platform_extensions.dart';

/// How many tasks background_downloader passes on at once: overall, per host, per group.
///
/// The queue lives in the app's memory, so on iOS it only moves while the app is awake. iOS delays each
/// transfer an app starts from the background, longer every time it wakes the app, and asks apps to hand over
/// many at once (Apple's "Downloading files in the background"). The per-group figure covers a full batch from
/// BackgroundUploadService; the overall one leaves room for the live photo group, and URLSession still limits how
/// many actually run together.
(int, int, int) get uploadHoldingQueueLimits => CurrentPlatform.isIOS ? (200, 200, 100) : (6, 6, 3);

/// Tasks can now wait in URLSession for a good moment to run, and the library's 4 hour default would fail them.
const uploadResourceTimeout = Duration(days: 1);

/// The `globalConfig` entries both engines pass to `FileDownloader().configure`.
List<(String, dynamic)> get uploadQueueConfig => [
  (Config.holdingQueue, uploadHoldingQueueLimits),
  if (CurrentPlatform.isIOS) (Config.resourceTimeout, uploadResourceTimeout),
];
