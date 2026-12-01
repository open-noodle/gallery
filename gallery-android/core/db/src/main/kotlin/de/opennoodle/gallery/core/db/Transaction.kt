package de.opennoodle.gallery.core.db

/** The writer inside [CoreDatabase.write]: statements, plus what they changed. */
class Transaction internal constructor(internal val sql: Sql) {
  private val touched = HashSet<String>()
  private var retiled: HashSet<Long>? = HashSet()
  private var pending: String? = null
  private var before = 0L

  fun execute(statement: String, vararg args: Any?) {
    if (writesAssets(statement)) retiled = null
    run(statement, *args)
  }

  fun <T> query(statement: String, vararg args: Any?, row: (Row) -> T): List<T> {
    if (writesAssets(statement)) retiled = null
    note(statement)
    return sql.query(statement, *args, row = row)
  }

  fun <T> single(statement: String, vararg args: Any?, row: (Row) -> T): T? {
    if (writesAssets(statement)) retiled = null
    note(statement)
    return sql.single(statement, *args, row = row)
  }

  fun long(statement: String, vararg args: Any?): Long = single(statement, *args) { it.longOrNull(0) } ?: 0

  /** For a statement on an asset table whose caller also says, with [retile], that it changes nothing but tiles. */
  internal fun run(statement: String, vararg args: Any?) {
    note(statement)
    sql.execute(statement, *args)
  }

  /** The flags or the color of [row] changed, and nothing that decides whether or where it shows. */
  internal fun retile(row: Long) {
    retiled?.let { if (it.size < MAX_RETILED) it += row else retiled = null }
  }

  /** Asset rows came, went or moved. */
  internal fun rearranged() {
    retiled = null
  }

  private fun writesAssets(statement: String) = sql.tables(statement).writes.any { it in ASSET_TABLES }

  /** A statement that changed no row changed no table: an idle sync must not rebuild a timeline. */
  private fun note(statement: String?) {
    if (statement == pending) return
    pending?.let { if (totalChanges() != before) touched += sql.tables(it).writes }
    pending = null
    val writes = if (statement == null) emptySet() else sql.tables(statement).writes
    if (touched.containsAll(writes)) return
    pending = statement
    before = totalChanges()
  }

  private fun totalChanges() = sql.long("SELECT total_changes()")

  internal fun changes(urgent: Boolean): Changes {
    note(null)
    return Changes(touched.toSet(), retiled?.toSet(), urgent)
  }

  private companion object {
    const val MAX_RETILED = 500
  }
}

internal val ASSET_TABLES = setOf("remote_asset", "device_asset")

internal suspend fun <T> Sql.transaction(begin: String, block: suspend () -> T): T {
  execute(begin)
  try {
    return block().also { execute("COMMIT") }
  } catch (e: Throwable) {
    // A full disk may have rolled back already. A failed rollback must not hide what went wrong first.
    if (connection.inTransaction()) runCatching { execute("ROLLBACK") }.onFailure(e::addSuppressed)
    throw e
  }
}
