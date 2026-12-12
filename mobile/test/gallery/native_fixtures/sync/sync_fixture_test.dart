// Exporter for gallery-android/fixtures/sync (spec 4.10 rule 6, slice 6). Every scenario is fed through the real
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
    final missing = SyncEntityType.values.where((t) => kindOf(t) == null).map((t) => t.name).toList();
    expect(missing, isEmpty, reason: 'entity types without a payload kind');
    // The real parser throws on a line it cannot decode, so one stream of one line per type proves every default payload.
    // (Each call runs against an empty database, so a line that needs a parent row may fail on a foreign key.)
    for (final type in SyncEntityType.values) {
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

  test('every SyncEntityType has a line in a scenario', () {
    final used = {
      for (final s in scenarios)
        for (final p in s.syncs)
          for (final st in p.streams)
            for (final l in st) l.type,
    };
    final missing = SyncEntityType.values.where((t) => !used.contains(t)).map((t) => t.name).toList();
    expect(missing, isEmpty, reason: 'entity types with no fixture line');
  });

  test('the canonical schema equals the committed one', () async {
    final h = await SyncHarness.create();
    addTearDown(h.dispose);
    final tables = await h.tables();
    expectFixture('sync/canonical-schema.json', {
      'format': fixtureFormat,
      'suite': 'sync-canonical-schema',
      'notes':
          'Table names drop the `_entity` suffix. Rows are sorted by primaryKey. In scenario files an absent table is empty.',
      'tables': {
        for (final e in tables.entries)
          e.key: {'columns': (e.value! as Map)['columns'], 'primaryKey': (e.value! as Map)['primaryKey']},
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
    final missing = SyncEntityType.values.where((t) => !seen.contains(t.toJson())).map((t) => t.name).toList();
    expect(missing, isEmpty, reason: 'entity types with no line in the committed streams');
  });
}
