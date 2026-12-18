package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.model.RemoteId
import java.time.LocalDate
import java.util.Base64

/**
 * The remote tables as `fixtures/sync/README.md` writes them, so that two apps with different storage compare equal. A row is a
 * map of column name to null, Boolean, Long, Double, String or [RawJson]. Only non-empty tables are listed.
 *
 * [idText] names an id and [bytesText] a checksum or thumbhash: fixtures use short names for some, and the runner that mapped
 * those to UUIDs and bytes maps them back here.
 */
fun Sql.canonicalExport(
  idText: (RemoteId) -> String = RemoteId::toString,
  bytesText: (ByteArray) -> String = Base64.getEncoder()::encodeToString,
): Map<String, List<Map<String, Any?>>> =
  RemoteTable.entries.associate { table ->
    val columns = table.columns.filter { it.canonical != null }
    val rows = query("SELECT ${columns.joinToString { it.name }} FROM ${table.table}") { row ->
      columns.withIndex().associate { (i, column) -> column.canonical!! to column.canonicalValue(table, row.value(i), idText, bytesText) }
    }
    val key = table.key.map { name -> columns.first { it.name == name }.canonical!! }
    table.table to rows.sortedWith { a, b -> key.firstNotNullOfOrNull { compare(a[it], b[it]).takeIf { c -> c != 0 } } ?: 0 }
  }.filterValues { it.isNotEmpty() }

/** JSON text to be read as a value, not as a string. */
data class RawJson(val text: String)

private fun Column.canonicalValue(
  table: RemoteTable,
  value: Any?,
  idText: (RemoteId) -> String,
  bytesText: (ByteArray) -> String,
): Any? = when (kind) {
  Kind.Id -> (value as ByteArray?)?.let { idText(remoteId(it)) }
  Kind.Bool -> (value as Long?)?.let { it != 0L }
  Kind.Day -> (value as Long?)?.let { LocalDate.ofEpochDay(it).toString() }
  Kind.Bytes -> (value as ByteArray?)?.let(bytesText)
  Kind.Json -> (value as String?)?.let(::RawJson)
  // Flutter stores this one order as an integer column of its own, not as an enum.
  Kind.Enum -> if (table == RemoteTable.SharedSpaceAlbum && name == "asset_order") (if (value == "asc") 0L else 1L) else value
  Kind.Text, Kind.Int, Kind.Real, Kind.Time -> value
}

/** Null first, then numbers, then strings by UTF-16 code unit. */
private fun compare(a: Any?, b: Any?): Int {
  fun rank(value: Any?) = when (value) {
    null -> 0
    is Boolean, is Number -> 1
    else -> 2
  }
  return when {
    rank(a) != rank(b) -> rank(a) - rank(b)
    a == null -> 0
    a is Number && b is Number -> a.toDouble().compareTo(b.toDouble())
    else -> a.toString().compareTo(b.toString())
  }
}
