// Exporter for gallery-android/fixtures/backup/flutter_queries.json: the SQL BackupRepository really runs, recorded on its way to
// SQLite, with the tables it runs on. The native app runs it over random worlds and compares its own plan with the answers.
// Re-record: NATIVE_FIXTURES_RECORD=1.
import 'package:drift/drift.dart';
import 'package:drift/native.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:immich_mobile/data/db/main/database.dart';
import 'package:immich_mobile/infrastructure/repositories/backup.repository.dart';

import '../fixture_support.dart';

const _tables = ['local_asset_entity', 'local_album_entity', 'local_album_asset_entity', 'remote_asset_entity'];

class _Recorder extends QueryInterceptor {
  final recorded = <Map<String, Object?>>[];

  @override
  Future<List<Map<String, Object?>>> runSelect(QueryExecutor executor, String statement, List<Object?> args) {
    recorded.add({'sql': statement, 'args': args});
    return super.runSelect(executor, statement, args);
  }
}

void main() {
  test('the SQL of BackupRepository, word for word', () async {
    final recorder = _Recorder();
    final db = Drift(
      DatabaseConnection(NativeDatabase.memory().interceptWith(recorder), closeStreamsSynchronously: true),
    );
    final sut = BackupRepository(db);
    await db.customSelect('SELECT 1').get();

    Future<Map<String, Object?>> record(Future<Object?> Function() run) async {
      recorder.recorded.clear();
      await run();
      return recorder.recorded.single;
    }

    final candidates = await record(() => sut.getCandidates('USER'));
    final unhashed = await record(() => sut.getCandidates('USER', onlyHashed: false));
    final counts = await record(() => sut.getAllCounts('USER'));
    final tables = <String, Object?>{
      for (final table in _tables)
        table:
            (await db
                    .customSelect(
                      'SELECT sql FROM sqlite_master WHERE name = ?',
                      variables: [Variable.withString(table)],
                    )
                    .getSingle())
                .data['sql'],
    };
    await db.close();

    expectFixture('backup/flutter_queries.json', {
      'format': fixtureFormat,
      'suite': 'backup-queries',
      'source': 'mobile/lib/infrastructure/repositories/backup.repository.dart',
      'tables': tables,
      'getCandidates': candidates,
      'getCandidatesUnhashed': unhashed,
      'getAllCounts': counts,
    });
  });
}
