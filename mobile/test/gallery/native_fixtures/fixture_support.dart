// Shared plumbing for the native-app fixture exporters (gallery-android/fixtures/README.md).
//
// An exporter computes every `expected` by RUNNING the Dart code, compares the result with the committed JSON, and
// rewrites that JSON when NATIVE_FIXTURES_RECORD=1, exactly like the search contract fixtures' record mode.
import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

const fixtureFormat = 1;

bool get _recording => Platform.environment['NATIVE_FIXTURES_RECORD'] == '1';

/// `<repo>/gallery-android/fixtures`, found from the mobile/ working directory `flutter test` runs in.
Directory get fixturesRoot {
  final dir = Directory('${Directory.current.path}/../gallery-android/fixtures');
  return dir;
}

/// One step of a case: call [fn] with [input]; the code under test produced [expected].
Map<String, Object?> step(String fn, Map<String, Object?> input, Object? expected, {String? note}) => {
  'fn': fn,
  'input': input,
  'expected': expected,
  'note': ?note,
};

/// A source test, as `file > group path > name` (the same key the parity ledger uses), with its steps.
Map<String, Object?> fixtureCase(
  String source,
  List<String> groupPath,
  String name,
  List<Map<String, Object?>> steps, {
  List<String> tags = const [],
  String? note,
}) => {
  'id': [source, ...groupPath, name].join(' > '),
  'tags': tags,
  'note': ?note,
  'steps': steps,
};

String encodeFixture(Object? json) => '${const JsonEncoder.withIndent('  ').convert(json)}\n';

/// Compares [actual] with the committed fixture at [relativePath] under the fixtures root; records it instead when
/// NATIVE_FIXTURES_RECORD=1.
void expectFixture(String relativePath, Object? actual) {
  final file = File('${fixturesRoot.path}/$relativePath');
  final encoded = encodeFixture(actual);
  if (_recording) {
    file.parent.createSync(recursive: true);
    file.writeAsStringSync(encoded);
    return;
  }
  expect(
    file.existsSync(),
    isTrue,
    reason: 'missing fixture $relativePath; record it with NATIVE_FIXTURES_RECORD=1 flutter test <exporter>',
  );
  expect(
    jsonDecode(file.readAsStringSync()),
    equals(jsonDecode(encoded)),
    reason:
        'fixture $relativePath no longer matches what the Dart code computes. If the change is intended, re-record '
        'with NATIVE_FIXTURES_RECORD=1 and review the diff: the Kotlin runner replays this file.',
  );
}

/// Like [expectFixture] for a text file (NDJSON streams), byte for byte.
void expectTextFixture(String relativePath, String actual) {
  final file = File('${fixturesRoot.path}/$relativePath');
  if (_recording) {
    file.parent.createSync(recursive: true);
    file.writeAsStringSync(actual);
    return;
  }
  expect(file.existsSync(), isTrue, reason: 'missing fixture $relativePath; record it with NATIVE_FIXTURES_RECORD=1');
  expect(file.readAsStringSync(), actual, reason: 'fixture $relativePath no longer matches what the exporter builds');
}

/// Names of the tests declared in a Dart test file, read from its source, so an exporter can prove it represents every
/// one of them (adjacent string literals are joined, `$` templates stay as written).
List<String> declaredTestNames(String sourcePath) {
  final source = File('${Directory.current.path}/$sourcePath').readAsStringSync();
  final call = RegExp(
    r'''^\s*(?:test|testWidgets)\(\s*((?:(?:'(?:[^'\\]|\\.)*'|"(?:[^"\\]|\\.)*")\s*)+)''',
    multiLine: true,
  );
  final literal = RegExp(r'''('(?:[^'\\]|\\.)*'|"(?:[^"\\]|\\.)*")''');
  return [
    for (final m in call.allMatches(source))
      literal.allMatches(m.group(1)!).map((l) {
        final text = l.group(1)!;
        return text.substring(1, text.length - 1).replaceAll(r"\'", "'").replaceAll(r'\\', r'\');
      }).join(),
  ];
}

/// Fails unless every test declared in [sourcePath] has a case in [cases] (matched on the last id segment), and no
/// case names a test the file does not declare.
void expectEveryTestRepresented(String sourcePath, List<Map<String, Object?>> cases) {
  final declared = declaredTestNames(sourcePath)..sort();
  final represented = cases.map((c) => (c['id']! as String).split(' > ').last).toList()..sort();
  expect(represented, declared, reason: 'fixture cases must be 1:1 with the tests declared in $sourcePath');
}
