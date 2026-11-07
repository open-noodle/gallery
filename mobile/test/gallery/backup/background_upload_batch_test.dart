import 'package:background_downloader/background_downloader.dart';
import 'package:drift/drift.dart' hide isNotNull, isNull;
import 'package:drift/native.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:immich_mobile/data/db/main/database.dart';
import 'package:immich_mobile/domain/models/asset/base_asset.model.dart';
import 'package:immich_mobile/domain/models/store.model.dart';
import 'package:immich_mobile/domain/services/store.service.dart';
import 'package:immich_mobile/entities/store.entity.dart';
import 'package:immich_mobile/gallery/backup/background_upload_batch.dart';
import 'package:immich_mobile/gallery/backup/failed_upload_cooldown.dart';
import 'package:immich_mobile/infrastructure/repositories/store.repository.dart';

import '../../fixtures/asset.stub.dart';

void main() {
  late Drift db;
  var now = DateTime(2026, 11, 6, 12);
  DateTime clock() => now;

  List<LocalAsset> assets(int count) => [
    for (var i = 0; i < count; i++) LocalAssetStub.image1.copyWith(id: 'asset-$i'),
  ];
  UploadTask task(LocalAsset asset) => UploadTask(taskId: asset.id, url: 'http://test', filename: 'file');

  setUpAll(() async {
    db = Drift(DatabaseConnection(NativeDatabase.memory(), closeStreamsSynchronously: true));
    await StoreService.init(storeRepository: StoreRepository(db));
  });

  setUp(() async {
    now = DateTime(2026, 11, 6, 12);
    await Store.delete(StoreKey.backgroundUploadCooldown);
  });

  tearDownAll(() async {
    await db.close();
  });

  Future<({int count, List<String> ids, List<int> chunks})> run(
    List<LocalAsset> candidates, {
    bool Function(LocalAsset asset)? fails,
    bool Function()? shouldStop,
  }) async {
    final ids = <String>[];
    final chunks = <int>[];
    final count = await enqueueBackgroundBatch(
      candidates,
      buildTask: (asset) async => (fails?.call(asset) ?? false) ? null : task(asset),
      enqueue: (tasks) async {
        ids.addAll(tasks.map((task) => task.taskId));
        chunks.add(tasks.length);
      },
      shouldStop: shouldStop ?? () => false,
      cooldown: FailedUploadCooldown.load(now: clock),
    );
    return (count: count, ids: ids, chunks: chunks);
  }

  test('stops at a full batch', () async {
    final result = await run(assets(250));

    expect(result.count, 100);
    expect(result.ids.first, 'asset-0');
    expect(result.ids.last, 'asset-99');
  });

  test('moves past failed files instead of losing their slots', () async {
    final result = await run(assets(150), fails: (asset) => int.parse(asset.id.split('-').last) < 79);

    expect(result.count, 71);
    expect(result.ids.first, 'asset-79');
  });

  test('the next run skips files that just failed', () async {
    final candidates = assets(30);
    await run(candidates, fails: (asset) => asset.id == 'asset-0');

    final attempted = <String>[];
    await enqueueBackgroundBatch(
      candidates,
      buildTask: (asset) async {
        attempted.add(asset.id);
        return task(asset);
      },
      enqueue: (_) async {},
      shouldStop: () => false,
      cooldown: FailedUploadCooldown.load(now: clock),
    );

    expect(attempted, isNot(contains('asset-0')));
    expect(attempted.first, 'asset-1');
  });

  test('retries a failed file once the cooldown has passed', () async {
    final candidates = assets(1);
    await run(candidates, fails: (_) => true);

    now = now.add(FailedUploadCooldown.window);
    final result = await run(candidates);

    expect(result.ids, ['asset-0']);
  });

  test('gives up after a long run of failures', () async {
    var attempts = 0;
    final result = await run(
      assets(500),
      fails: (_) {
        attempts++;
        return true;
      },
    );

    expect(attempts, 100);
    expect(result.count, 0);
  });

  test('hands tasks over in chunks so a run cut short keeps its work', () async {
    var built = 0;
    final result = await run(
      assets(100),
      fails: (_) {
        built++;
        return false;
      },
      shouldStop: () => built >= 25,
    );

    expect(result.chunks, [10, 10]);
    expect(result.count, 20);
  });

  test('does not enqueue the rest of a chunk after being stopped', () async {
    var built = 0;
    final result = await run(
      assets(5),
      fails: (_) {
        built++;
        return false;
      },
      shouldStop: () => built >= 3,
    );

    expect(result.count, 0);
  });

  group('FailedUploadCooldown', () {
    test('keeps only the newest failures', () async {
      final cooldown = FailedUploadCooldown({}, now: clock);
      for (var i = 0; i < FailedUploadCooldown.maxEntries + 5; i++) {
        cooldown.record('asset-$i');
      }
      await cooldown.save();

      final loaded = FailedUploadCooldown.load(now: clock);
      expect(loaded.isCoolingDown('asset-0'), isFalse);
      expect(loaded.isCoolingDown('asset-5'), isTrue);
    });

    test('ignores a damaged stored value', () async {
      await Store.put(StoreKey.backgroundUploadCooldown, 'not json');

      expect(FailedUploadCooldown.load(now: clock).isCoolingDown('asset-0'), isFalse);
    });
  });
}
