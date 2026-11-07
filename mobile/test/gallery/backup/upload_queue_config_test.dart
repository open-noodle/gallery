import 'package:background_downloader/background_downloader.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:immich_mobile/gallery/backup/upload_queue_config.dart';

void main() {
  tearDown(() => debugDefaultTargetPlatformOverride = null);

  test('iOS can hand a full batch to URLSession and lets it wait', () {
    debugDefaultTargetPlatformOverride = TargetPlatform.iOS;

    expect(uploadHoldingQueueLimits.$3, greaterThanOrEqualTo(100));
    expect(uploadQueueConfig, contains((Config.resourceTimeout, uploadResourceTimeout)));
  });

  test('Android keeps upstream limits', () {
    debugDefaultTargetPlatformOverride = TargetPlatform.android;

    expect(uploadQueueConfig, [(Config.holdingQueue, (6, 6, 3))]);
  });
}
