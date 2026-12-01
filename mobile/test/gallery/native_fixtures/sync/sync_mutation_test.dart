// "Can this fixture fail?" for the sync payloads. A payload whose date fields share one value, or whose handler drops a
// field, would let a mapping bug (createdAt written to the wrong column) pass every fixture. For every entity type this test
//
//   (a) swaps each pair of same-kind fields of the payload (two dates, two strings, two ints, two bools, ...), and
//   (b) changes each field on its own (what an Update line of that type does to its Create),
//
// feeds the changed line through the real handlers on top of a populated database, and requires the canonical tables to
// differ from the unchanged run (or the line to fail). A field the app really does not store must be listed in
// [unmappedFields] with the reason; a listed field that turns out to matter fails the test, so the list cannot rot.
import 'dart:convert';

import 'package:drift/drift.dart' show driftRuntimeOptions;
import 'package:flutter_test/flutter_test.dart';
import 'package:openapi/api.dart';

import 'sync_harness.dart';
import 'sync_payloads.dart';
import 'sync_scenarios.dart';

/// Fields the handler of an entity type deliberately does not store, with the reason and the code that shows it.
/// Key: `<payload kind>.<field>` (the kind is what `kindOf` returns, shared by every entity type that decodes to the same DTO).
const unmappedFields = <String, String>{
  'authUserV1.deletedAt': 'sync_stream.repository.dart:99-118 builds the companion without it',
  'authUserV1.oauthId': 'sync_stream.repository.dart:99-118 builds the companion without it',
  'authUserV1.storageLabel': 'sync_stream.repository.dart:99-118 builds the companion without it',
  'authUser.deletedAt': 'sync_stream.repository.dart:128-148 builds the companion without it',
  'authUser.oauthId': 'sync_stream.repository.dart:128-148 builds the companion without it',
  'authUser.storageLabel': 'sync_stream.repository.dart:128-148 builds the companion without it',
  'user.deletedAt': 'sync_stream.repository.dart:170-183 builds the companion without it',
  'exif.modifyDate': 'sync_stream.repository.dart:346-368 builds the companion without it',
  'exif.fps': 'sync_stream.repository.dart:346-368 builds the companion without it',
  'exif.profileDescription': 'sync_stream.repository.dart:346-368 builds the companion without it',
  'memory.updatedAt': 'sync_stream.repository.dart:659-670 leaves updated_at to the clock default of memory.dart:14',
  'sharedSpaceLibrary.updatedAt': 'gallery_sync_stream.repository.dart:448-453 builds the companion without it',
  'assetOcrDelete.id': 'sync_stream.repository.dart:951 deletes every OCR row of the asset, by assetId only',
  'assetOcrDelete.deletedAt': 'sync_stream.repository.dart:951 deletes every OCR row of the asset, by assetId only',
  'assetMetadata.key': 'sync_stream.repository.dart:423 stores only the key mobile-app and ignores every other key',
};

/// Lines applied before the line under test, when the default prelude already holds the state the line would set.
Map<SyncEntityType, List<Line>> get _setup => {
  // The prelude's asset-1 is already a favorite, so favoriting it would change nothing.
  SyncEntityType.assetFavoriteV1: [
    Line(SyncEntityType.assetV2, {'isFavorite': false}),
  ],
  // The prelude already holds the link, and a link to something unknown is parked, not stored: remove it first.
  SyncEntityType.memoryToAssetV1: [Line(SyncEntityType.memoryToAssetDeleteV1)],
  SyncEntityType.memoryToAssetV2: [Line(SyncEntityType.memoryToAssetDeleteV1)],
};

final _dateShape = RegExp(r'^\d{4}-\d\d-\d\dT');

String _cls(String field, Object? v) {
  if (v == null) {
    return 'null';
  }
  // Enum-valued strings only make sense in their own field: swapping one with an id makes the line undecodable.
  if (v is String && (enumAlternatives.containsKey(v) || field == 'key')) {
    return 'enum:$field';
  }
  if (v is String) {
    return _dateShape.hasMatch(v) ? 'date' : 'string';
  }
  if (v is int) {
    return 'int';
  }
  if (v is double) {
    return 'double';
  }
  if (v is bool) {
    return 'bool';
  }
  return 'map';
}

void main() {
  driftRuntimeOptions.dontWarnAboutMultipleDatabases = true;

  test('payload fields are distinct and each one is stored where it belongs', () async {
    final prelude = everyTypeStream().where((l) {
      final n = l.type.name;
      return !n.contains('Delete') && !n.startsWith('sync');
    }).toList();
    final template = await SyncHarness.create();
    addTearDown(template.dispose);
    await template.sync([ndjson(prelude)]);

    Future<String> run(SyncEntityType type, Map<String, Object?> data) async {
      final h = await SyncHarness.create(copyOf: template);
      try {
        await h.sync([
          ndjson([...?_setup[type], Line.raw(type, data)]),
        ]);
        return jsonEncode(await h.tables());
      } catch (_) {
        return 'threw';
      } finally {
        await h.dispose();
      }
    }

    final problems = <String>[];
    final unmappedSeen = <String>{};
    for (final type in SyncEntityType.values) {
      final kind = kindOf(type)!;
      if (kind == 'empty') {
        continue;
      }
      final base = payloadFor(type);
      final baseline = await run(type, base);
      expect(baseline, isNot('threw'), reason: 'the default ${type.name} line must apply cleanly');
      final fields = base.keys.toList();

      bool detected(Map<String, Object?> variant, String result) => result != baseline;

      // (b) each field on its own
      final single = <String, bool>{};
      for (final f in fields) {
        final changed = changedValue(f, base[f]);
        single[f] = changed != base[f] && detected({...base, f: changed}, await run(type, {...base, f: changed}));
      }
      for (final f in fields) {
        final key = '$kind.$f';
        final listed = unmappedFields.containsKey(key);
        if (listed) {
          unmappedSeen.add(key);
        }
        if (!single[f]! && !listed) {
          problems.add('$key: changing the field changes nothing (unmapped? list it with a reason)');
        }
        if (single[f]! && listed) {
          problems.add('$key: listed as unmapped but the field is stored; remove it from unmappedFields');
        }
      }

      // (a) swap each pair of same-kind fields
      for (var i = 0; i < fields.length; i++) {
        for (var j = i + 1; j < fields.length; j++) {
          final a = fields[i];
          final b = fields[j];
          final ca = _cls(a, base[a]);
          if (ca != _cls(b, base[b]) || ca == 'map' || ca == 'null') {
            continue;
          }
          if (base[a] == base[b]) {
            problems.add('${type.name}: $a and $b have the same value ${base[a]}, a swap cannot be seen');
            continue;
          }
          final swapped = {...base, a: base[b], b: base[a]};
          if (await run(type, swapped) == baseline) {
            final excused = unmappedFields.containsKey('$kind.$a') || unmappedFields.containsKey('$kind.$b');
            if (!excused) {
              problems.add('${type.name}: swapping $a and $b changes nothing');
            }
          }
        }
      }
    }
    for (final key in unmappedFields.keys) {
      if (!unmappedSeen.contains(key)) {
        problems.add('$key: listed as unmapped but no such entity type field exists');
      }
    }
    expect(problems, isEmpty, reason: problems.join('\n'));
  }, timeout: const Timeout(Duration(minutes: 30)));
}
