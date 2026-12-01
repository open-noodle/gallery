// Canonical export of the sync tables, so two apps with different storage can be compared (gallery-android/fixtures/README.md,
// "Canonical table export").
//
// Mapping, which the Kotlin side must reproduce:
//  - Table name: the Drift SQL name without the `_entity` suffix (`remote_asset_entity` -> `remote_asset`).
//  - Columns: the SQL column names, snake_case, every column of the table.
//  - Values: null stays null; booleans are true/false; every date-time is epoch milliseconds (UTC); enums are their
//    Dart `name` (not the index they are stored as); integers and doubles are numbers; strings stay strings; JSON-valued
//    columns are the decoded JSON.
//  - Rows are sorted by the primary key columns (all columns when there is no key): null first, then numbers, then
//    strings by UTF-16 code unit order. Row order in storage never matters.
//  - Columns the app fills from the database clock (CURRENT_TIMESTAMP defaults that sync never sets) are left out, because no
//    recorded stream can pin them: `memory.updated_at`.
//  - `memory.data` holds JSON text; it is exported decoded.
//  - Tables the sync never writes (device albums and assets, trash mirror, store, settings) are left out.
import 'dart:convert';

import 'package:drift/drift.dart';
import 'package:immich_mobile/data/db/main/database.dart';

const _excluded = {
  'local_album_entity',
  'local_asset_entity',
  'local_album_asset_entity',
  'trashed_local_asset_entity',
  'store_entity',
  'settings_entity',
};

const _clockColumns = {
  'memory': {'updated_at'},
};
const _jsonTextColumns = {
  'memory': {'data'},
};

String logicalTableName(String sqlName) =>
    sqlName.endsWith('_entity') ? sqlName.substring(0, sqlName.length - 7) : sqlName;

Object? _canonicalValue(String table, GeneratedColumn column, Object? raw) {
  if (raw == null) {
    return null;
  }
  if (_jsonTextColumns[table]?.contains(column.$name) ?? false) {
    return jsonDecode(raw as String);
  }
  // The app's clamped date-time column is a custom TEXT type holding an ISO string.
  if (column.type is DialectAwareSqlType<DateTime>) {
    return _epochMs(raw);
  }
  final converter = column is GeneratedColumnWithTypeConverter ? column.converter : null;
  if (converter != null) {
    final converted = (converter as dynamic).fromSql(raw);
    if (converted is Enum) {
      return converted.name;
    }
    if (converted is DateTime) {
      return converted.toUtc().millisecondsSinceEpoch;
    }
    if (converted is Map || converted is List || converted is num || converted is String || converted is bool) {
      return converted;
    }
    return jsonDecode(jsonEncode(converted));
  }
  switch (column.type) {
    case DriftSqlType.bool:
      return raw is bool ? raw : (raw as num) != 0;
    case DriftSqlType.dateTime:
      return _epochMs(raw);
    default:
      return raw;
  }
}

int _epochMs(Object raw) {
  if (raw is String) {
    return DateTime.parse(raw.endsWith('Z') || raw.contains('+') ? raw : '${raw}Z').toUtc().millisecondsSinceEpoch;
  }
  return DateTime.fromMillisecondsSinceEpoch((raw as int) * 1000, isUtc: true).millisecondsSinceEpoch;
}

int _compare(Object? a, Object? b) {
  int rank(Object? v) => v == null ? 0 : (v is num || v is bool ? 1 : 2);
  final ra = rank(a);
  final rb = rank(b);
  if (ra != rb) {
    return ra.compareTo(rb);
  }
  if (ra == 0) {
    return 0;
  }
  if (ra == 1) {
    num asNum(Object? v) => v is bool ? (v ? 1 : 0) : v! as num;
    return asNum(a).compareTo(asNum(b));
  }
  return (a! as String).compareTo(b! as String);
}

/// Every synced table as `{table: {columns, primaryKey, rows}}`, in table-name order.
Future<Map<String, Object?>> exportCanonicalTables(Drift db) async {
  final tables = db.allTables.where((t) => !_excluded.contains(t.actualTableName)).toList()
    ..sort((a, b) => a.actualTableName.compareTo(b.actualTableName));
  final out = <String, Object?>{};
  for (final table in tables) {
    final logical = logicalTableName(table.actualTableName);
    final columns = table.$columns.where((c) => !(_clockColumns[logical]?.contains(c.$name) ?? false)).toList();
    final pk = (table.$primaryKey.isEmpty ? columns : table.$primaryKey.toList()).map((c) => c.$name).toList();
    final raw = await db.customSelect('SELECT * FROM "${table.actualTableName}"').get();
    final rows = [
      for (final r in raw) {for (final c in columns) c.$name: _canonicalValue(logical, c, r.data[c.$name])},
    ];
    rows.sort((a, b) {
      for (final key in pk) {
        final c = _compare(a[key], b[key]);
        if (c != 0) {
          return c;
        }
      }
      return 0;
    });
    out[logical] = {'columns': columns.map((c) => c.$name).toList(), 'primaryKey': pk, 'rows': rows};
  }
  return out;
}
