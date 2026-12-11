package de.opennoodle.gallery.core.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.CancellationException
import java.nio.ByteBuffer

/**
 * One connection. Keeps its statements prepared, and knows which tables each of them reads and writes: not by parsing SQL
 * but by asking SQLite for the program it compiled, so subqueries, triggers and foreign keys are included.
 */
class Sql internal constructor(internal val connection: SQLiteConnection) : AutoCloseable {
  private val prepared = HashMap<String, SQLiteStatement>()
  private val programs = HashMap<String, Tables>()
  private var roots: Map<Long, String>? = null

  /** Table names of one statement. */
  internal class Tables(val reads: Set<String>, val writes: Set<String>)

  /** Runs [sql] for its effect. Parameters are numbered from 1. */
  fun execute(sql: String, vararg args: Any?) {
    use(sql, args) { while (step()) continue }
  }

  fun <T> query(sql: String, vararg args: Any?, row: (Row) -> T): List<T> = use(sql, args) {
    val out = ArrayList<T>()
    val cursor = Row(this)
    while (step()) out += row(cursor)
    out
  }

  fun <T> single(sql: String, vararg args: Any?, row: (Row) -> T): T? = use(sql, args) {
    if (step()) row(Row(this)) else null
  }

  fun long(sql: String, vararg args: Any?): Long = single(sql, *args) { it.longOrNull(0) } ?: 0

  /** For the bulk reads: [block] steps the statement itself, with no object per row. */
  internal inline fun <T> use(sql: String, args: Array<out Any?>, block: SQLiteStatement.() -> T): T = naming(sql) {
    // A statement is taken out while it runs, so the same SQL may run inside its own loop.
    val statement = prepared.remove(sql) ?: connection.prepare(sql)
    try {
      args.forEachIndexed { index, value -> statement.bind(index + 1, value) }
      statement.block()
    } finally {
      statement.reset()
      statement.clearBindings()
      prepared.put(sql, statement)?.close()
    }
  }

  /** SQLite's message does not say which statement failed. Its exception class has another name on Android (ValuesTest). */
  private inline fun <T> naming(sql: String, block: () -> T): T = try {
    block()
  } catch (e: RuntimeException) {
    if (e !is CancellationException && e.suppressed.none { it is InStatement }) e.addSuppressed(InStatement(sql))
    throw e
  }

  internal fun tables(sql: String): Tables = programs.getOrPut(sql) {
    val names = roots ?: HashMap<Long, String>().also { map ->
      query("SELECT rootpage, tbl_name FROM sqlite_schema WHERE rootpage > 0") { map[it.long(0)] = it.text(1) }
      roots = map
    }
    val reads = HashSet<String>()
    val writes = HashSet<String>()
    // addr, opcode, p1, p2, p3, ...: the root page is p2 and the database p3, except for Clear.
    naming(sql) {
      connection.prepare("EXPLAIN $sql").use { program ->
        while (program.step()) {
          when (program.getText(1)) {
            "OpenRead", "ReopenIdx" -> if (program.getLong(4) == 0L) names[program.getLong(3)]?.let { reads += it }
            "OpenWrite" -> if (program.getLong(4) == 0L) names[program.getLong(3)]?.let { writes += it }
            "Clear" -> if (program.getLong(3) == 0L) names[program.getLong(2)]?.let { writes += it }
          }
        }
      }
    }
    Tables(reads - writes, writes)
  }

  internal fun schemaChanged() {
    roots = null
    programs.clear()
  }

  override fun close() {
    prepared.values.forEach { it.close() }
    prepared.clear()
    connection.close()
  }

  companion object {
    internal fun SQLiteStatement.bind(index: Int, value: Any?) = when (value) {
      null -> bindNull(index)
      is Long -> bindLong(index, value)
      is Int -> bindLong(index, value.toLong())
      is Boolean -> bindLong(index, if (value) 1 else 0)
      is String -> bindText(index, value)
      is ByteArray -> bindBlob(index, value)
      is RemoteId -> bindBlob(index, value.toBytes())
      is Double -> bindDouble(index, value)
      else -> throw IllegalArgumentException("cannot bind a ${value::class}")
    }
  }
}

/** Hangs on the failure of a statement, to say which one. Never thrown. */
internal class InStatement(sql: String) : Exception(sql.trim().lineSequence().first())

class Row internal constructor(private val statement: SQLiteStatement) {
  fun long(column: Int): Long = statement.getLong(column)
  fun longOrNull(column: Int): Long? = if (statement.isNull(column)) null else statement.getLong(column)
  fun int(column: Int): Int = statement.getLong(column).toInt()
  fun boolean(column: Int): Boolean = statement.getLong(column) != 0L
  fun text(column: Int): String = statement.getText(column)
  fun double(column: Int): Double = statement.getDouble(column)
  fun textOrNull(column: Int): String? = if (statement.isNull(column)) null else statement.getText(column)
  fun blob(column: Int): ByteArray = statement.getBlob(column)
  fun blobOrNull(column: Int): ByteArray? = if (statement.isNull(column)) null else statement.getBlob(column)
  fun id(column: Int): RemoteId = remoteId(statement.getBlob(column))
  fun idOrNull(column: Int): RemoteId? = if (statement.isNull(column)) null else id(column)

  /** As SQLite stored it: Long, Double, String, ByteArray or null. */
  fun value(column: Int): Any? = when (statement.getColumnType(column)) {
    1 -> statement.getLong(column)
    2 -> statement.getDouble(column)
    3 -> statement.getText(column)
    4 -> statement.getBlob(column)
    else -> null
  }
}

fun RemoteId.toBytes(): ByteArray = ByteBuffer.allocate(16).putLong(high).putLong(low).array()

fun remoteId(bytes: ByteArray): RemoteId {
  require(bytes.size == 16) { "an id has 16 bytes, not ${bytes.size}" }
  val buffer = ByteBuffer.wrap(bytes)
  return RemoteId(buffer.getLong(), buffer.getLong())
}
