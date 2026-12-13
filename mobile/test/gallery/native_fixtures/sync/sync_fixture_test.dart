// Exporter for gallery-android/fixtures/sync. Every scenario is fed through the real
// SyncStreamService + SyncApiRepository + Drift repositories (sync_harness.dart); the acks it sent, the request types it
// built and the canonical tables it left are what the committed manifest holds.
import 'dart:convert';
import 'dart:io';

import 'package:drift/drift.dart' show driftRuntimeOptions;
import 'package:flutter_test/flutter_test.dart';
import 'package:openapi/api.dart';

import '../fixture_support.dart';
import 'sync_harness.dart';
import 'sync_payloads.dart';
import 'sync_scenarios.dart';

Map<String, Object?> _nonEmpty(Map<String, Object?> tables) => {
  for (final e in tables.entries)
    if (((e.value! as Map)['rows']! as List).isNotEmpty) e.key: {'rows': (e.value! as Map)['rows']},
};

String _streamName(int sync, int stream) => 'sync-${sync + 1}-stream-${stream + 1}.ndjson';

void main() {
  driftRuntimeOptions.dontWarnAboutMultipleDatabases = true;
  final scenarios = buildScenarios();

  test('every SyncEntityType has a payload kind, and its line decodes with the real decoder', () async {
    final h = await SyncHarness.create();
    addTearDown(h.dispose);
    final missing = recordedEntityTypes.where((t) => kindOf(t) == null).map((t) => t.name).toList();
    expect(missing, isEmpty, reason: 'entity types without a payload kind');
    // The real parser throws on a line it cannot decode, so one stream of one line per type proves every default payload.
    // (Each call runs against an empty database, so a line that needs a parent row may fail on a foreign key.)
    for (final type in recordedEntityTypes) {
      final result = await h.sync([
        ndjson([Line(type)]),
        if (type == SyncEntityType.syncResetV1) '',
      ], allowThrow: true);
      // A foreign-key failure in an empty database means the line decoded and reached its handler.
      expect(
        result.thrown,
        anyOf(isNull, 'SqliteException'),
        reason: 'a default ${type.name} line does not decode: ${result.error}',
      );
    }
  });

  test('the Flutter app skips every native-only type, and never asks for one', () async {
    for (final type in nativeOnlyEntityTypes) {
      final h = await SyncHarness.create();
      addTearDown(h.dispose);
      // A skipped line is never decoded, so an empty payload goes through; one the app handled would be decoded and acked.
      final result = await h.sync([
        ndjson([Line.raw(type, const {}), complete()]),
      ]);
      expect(result.thrown, isNull, reason: type.name);
      expect(result.requests.single['acks'], [
        '${SyncEntityType.syncCompleteV1.toJson()}|2',
      ], reason: '${type.name} is native-only, so the Flutter app must skip it');
    }

    final h = await SyncHarness.create();
    addTearDown(h.dispose);
    h.profile = ServerProfile(syncRequestTypes: SyncRequestType.values.map((t) => t.toJson()).toList());
    final asked = await h.sync([
      ndjson([complete()]),
    ]);
    final types = (asked.requests.single['types']! as List).cast<String>();
    expect(types, isNotEmpty);
    expect(types.where((t) => nativeOnlyRequestTypes.any((n) => n.toJson() == t)), isEmpty);
  });

  test('every SyncEntityType has a line in a scenario', () {
    final used = {
      for (final s in scenarios)
        for (final p in s.syncs)
          for (final st in p.streams)
            for (final l in st) l.type,
    };
    final missing = recordedEntityTypes.where((t) => !used.contains(t)).map((t) => t.name).toList();
    expect(missing, isEmpty, reason: 'entity types with no fixture line');
  });

  test('the canonical schema equals the committed one', () async {
    final h = await SyncHarness.create();
    addTearDown(h.dispose);
    final tables = await h.tables();
    // The native-only tables are kept as committed: the Dart code cannot export them (see [nativeOnlyTables]).
    final committed =
        (jsonDecode(File('${fixturesRoot.path}/sync/canonical-schema.json').readAsStringSync()) as Map)['tables']
            as Map;
    for (final table in nativeOnlyTables) {
      expect(tables.containsKey(table), isFalse, reason: 'the Flutter app now has $table: record it instead');
      expect(committed[table], isNotNull, reason: 'the committed schema lost the native-only table $table');
    }
    expectFixture('sync/canonical-schema.json', {
      'format': fixtureFormat,
      'suite': 'sync-canonical-schema',
      'notes':
          'Table names drop the `_entity` suffix. Rows are sorted by primaryKey. In scenario files an absent table is empty.',
      'tables': {
        for (final e in tables.entries)
          e.key: {'columns': (e.value! as Map)['columns'], 'primaryKey': (e.value! as Map)['primaryKey']},
        for (final table in nativeOnlyTables) table: committed[table],
      },
    });
  });

  for (final scenario in buildScenarios()) {
    test('scenario ${scenario.id} equals the committed fixture', () async {
      final h = await SyncHarness.create(currentUserId: scenario.currentUserId);
      addTearDown(h.dispose);
      h.profile = scenario.server;
      final syncs = <Map<String, Object?>>[];
      for (var i = 0; i < scenario.syncs.length; i++) {
        final plan = scenario.syncs[i];
        final texts = [
          for (var j = 0; j < plan.streams.length; j++)
            ndjson(plan.streams[j]) + (j == 0 ? plan.rawTail.map((l) => '$l\n').join() : ''),
        ];
        for (var j = 0; j < texts.length; j++) {
          expectTextFixture('sync/${scenario.id}/${_streamName(i, j)}', texts[j]);
        }
        final result = await h.sync(texts, allowThrow: plan.allowThrow);
        syncs.add({
          'streams': [for (var j = 0; j < texts.length; j++) _streamName(i, j)],
          'tags': plan.tags,
          'note': ?plan.note,
          'expected': {...result.toJson(), 'tables': _nonEmpty(await h.tables())},
        });
      }
      expectFixture('sync/${scenario.id}/scenario.json', {
        'format': fixtureFormat,
        'suite': 'sync',
        'id': scenario.id,
        'description': scenario.description,
        'tags': scenario.tags,
        'server': scenario.server.toJson(),
        'currentUserId': scenario.currentUserId,
        'syncs': syncs,
      });
    });
  }

  test('the committed streams contain every entity type', () {
    final dir = Directory('${fixturesRoot.path}/sync');
    if (!dir.existsSync()) {
      return; // first recording
    }
    final seen = <String>{};
    for (final f in dir.listSync(recursive: true).whereType<File>().where((f) => f.path.endsWith('.ndjson'))) {
      for (final line in const LineSplitter().convert(f.readAsStringSync())) {
        seen.add((jsonDecode(line) as Map)['type'] as String);
      }
    }
    final missing = recordedEntityTypes.where((t) => !seen.contains(t.toJson())).map((t) => t.name).toList();
    expect(missing, isEmpty, reason: 'entity types with no line in the committed streams');
  });
}
