package de.opennoodle.gallery.core.backup

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import kotlin.coroutines.CoroutineContext

/** The journal could not be written or read. Nothing is sent that cannot be written down first. */
class JournalException(cause: Throwable) : Exception("the journal: ${cause.message}", cause)

/** `backup.sqlite`: one connection, one thing at a time. Nothing here knows the core database. */
internal class JournalDatabase private constructor(private val connection: SQLiteConnection, private val context: CoroutineContext) {
  private val turn = Mutex()
  private val changed = MutableStateFlow(0L)

  /** Moves after every [write]. */
  val version: StateFlow<Long> get() = changed

  suspend fun <T> read(block: JournalSql.() -> T): T = withContext(context) { turn.withLock { guarded { JournalSql(connection).block() } } }

  /** All of [block] or nothing. */
  suspend fun <T> write(block: JournalSql.() -> T): T = withContext(context) {
    turn.withLock {
      guarded {
        connection.run("BEGIN IMMEDIATE")
        try {
          JournalSql(connection).block().also { connection.run("COMMIT") }
        } catch (e: Throwable) {
          try {
            connection.run("ROLLBACK")
          } catch (undone: Exception) {
            e.addSuppressed(undone)
          }
          throw e
        }
      }.also { changed.value++ }
    }
  }

  private inline fun <T> guarded(block: () -> T): T = try {
    block()
  } catch (e: CancellationException) {
    throw e
  } catch (e: IllegalArgumentException) {
    throw e
  } catch (e: Exception) {
    throw JournalException(e)
  }

  /** Nothing can be written then, as on a full disk. */
  suspend fun limit(full: Boolean) = withContext(context) {
    turn.withLock { connection.run("PRAGMA query_only = ${if (full) 1 else 0}") }
  }

  suspend fun close() = withContext(NonCancellable + context) { turn.withLock { connection.close() } }

  companion object {
    private const val LATEST = 3

    suspend fun open(driver: SQLiteDriver, path: String, context: CoroutineContext = Dispatchers.IO): JournalDatabase = withContext(context) {
      val connection = driver.open(path)
      try {
        connection.run("PRAGMA journal_mode = WAL")
        // A commit is on disk when it returns: the request that follows is not undone by a power cut.
        connection.run("PRAGMA synchronous = FULL")
        connection.run("PRAGMA foreign_keys = ON")
        connection.run("PRAGMA busy_timeout = 5000")
        migrate(connection)
      } catch (e: Throwable) {
        connection.close()
        throw e
      }
      JournalDatabase(connection, context)
    }

    private fun migrate(connection: SQLiteConnection) {
      connection.run("BEGIN EXCLUSIVE")
      try {
        val from = connection.prepare("PRAGMA user_version").use { it.step(); it.getLong(0).toInt() }
        check(from <= LATEST) { "the journal has version $from and this app knows $LATEST" }
        for (version in from + 1..LATEST) statements(script(version)).forEach { connection.run(it) }
        connection.run("PRAGMA user_version = $LATEST")
        connection.run("COMMIT")
      } catch (e: Throwable) {
        connection.run("ROLLBACK")
        throw e
      }
    }

    /** The whole path: R8 moves classes to other packages, and files stay where they are. */
    internal fun script(version: Int): String =
      checkNotNull(JournalDatabase::class.java.getResource("/de/opennoodle/gallery/core/backup/schema/$version.sql")) { "no schema/$version.sql" }.readText()

    private fun statements(script: String): List<String> =
      script.lineSequence().map { it.substringBefore("--").trimEnd() }.filter { it.isNotBlank() }.joinToString("\n")
        .split(";").map { it.trim() }.filter { it.isNotEmpty() }

    private fun SQLiteConnection.run(sql: String) = prepare(sql).use { while (it.step()) continue }
  }
}

/** Statements with parameters from 1, each read at once. */
internal class JournalSql(private val connection: SQLiteConnection) {
  fun execute(sql: String, vararg args: Any?) = connection.prepare(sql).use { statement ->
    statement.bind(args)
    while (statement.step()) continue
  }

  fun <T> query(sql: String, vararg args: Any?, row: (SQLiteStatement) -> T): List<T> = connection.prepare(sql).use { statement ->
    statement.bind(args)
    buildList { while (statement.step()) add(row(statement)) }
  }

  fun <T> single(sql: String, vararg args: Any?, row: (SQLiteStatement) -> T): T? = connection.prepare(sql).use { statement ->
    statement.bind(args)
    if (statement.step()) row(statement) else null
  }

  private fun SQLiteStatement.bind(args: Array<out Any?>) = args.forEachIndexed { i, value ->
    when (value) {
      null -> bindNull(i + 1)
      is Long -> bindLong(i + 1, value)
      is Int -> bindLong(i + 1, value.toLong())
      is Boolean -> bindLong(i + 1, if (value) 1 else 0)
      is String -> bindText(i + 1, value)
      is ByteArray -> bindBlob(i + 1, value)
      is Sha1 -> bindBlob(i + 1, value.bytes)
      is RemoteId -> bindBlob(i + 1, value.toBytes())
      is Enum<*> -> bindText(i + 1, value.name.lowercase())
      else -> throw IllegalArgumentException("cannot bind a ${value::class}")
    }
  }
}

internal fun RemoteId.toBytes(): ByteArray = ByteBuffer.allocate(16).putLong(high).putLong(low).array()

internal fun remoteId(bytes: ByteArray): RemoteId = ByteBuffer.wrap(bytes).let { RemoteId(it.getLong(), it.getLong()) }

internal fun SQLiteStatement.int(column: Int) = getLong(column).toInt()
internal fun SQLiteStatement.boolean(column: Int) = getLong(column) != 0L
internal fun SQLiteStatement.longOrNull(column: Int) = if (isNull(column)) null else getLong(column)
internal fun SQLiteStatement.textOrNull(column: Int) = if (isNull(column)) null else getText(column)
internal fun SQLiteStatement.id(column: Int) = remoteId(getBlob(column))
internal fun SQLiteStatement.sha1(column: Int) = Sha1(getBlob(column))

internal inline fun <reified T : Enum<T>> enumNamed(name: String): T = enumValues<T>().first { it.name.equals(name, ignoreCase = true) }
