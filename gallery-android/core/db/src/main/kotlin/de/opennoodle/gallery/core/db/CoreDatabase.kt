package de.opennoodle.gallery.core.db

import androidx.sqlite.SQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * The core database: one writer and a few readers on one WAL file, in one process. A read sees one commit and never waits
 * for a write.
 *
 * Only the writer checkpoints: readers are read-only and close first. Two connections that checkpoint and write at the same
 * moment are what SQLite before 3.51.3 needs to corrupt a WAL, and the bundled one is 3.50.1.
 */
class CoreDatabase private constructor(
  private val writer: Sql,
  private val readers: List<Sql>,
  private val context: CoroutineContext,
) {
  private val writing = Mutex()
  private val idle = ArrayDeque(readers)

  // Not a channel of connections: what it hands to a coroutine that is cancelled at that moment is lost.
  private val free = Semaphore(readers.size)
  private val log = CommitLog()

  /** The number of the last commit that changed something. */
  val version: StateFlow<Long> get() = log.version

  /** What the commits after [version] changed, as one. */
  fun changesSince(version: Long): Changes = log.since(version)

  /** [block] sees one snapshot of the database, whatever is written meanwhile. */
  suspend fun <T> read(block: suspend Sql.() -> T): T = withContext(context) {
    free.withPermit {
      val reader = synchronized(idle) { idle.removeLast() }
      try {
        reader.transaction("BEGIN") { reader.block() }
      } finally {
        synchronized(idle) { idle.addLast(reader) }
      }
    }
  }

  /** All of [block] or nothing. [version] moves once, after the commit. [urgent]: the user waits to see it. */
  suspend fun <T> write(urgent: Boolean = false, block: suspend Transaction.() -> T): T = withContext(context) {
    writing.withLock {
      val transaction = Transaction(writer)
      val result = writer.transaction("BEGIN IMMEDIATE") { transaction.block() }
      log.add(transaction.changes(urgent))
      result
    }
  }

  /** The tables that [statements] read, however deep in them. */
  suspend fun tablesOf(statements: List<String>): Set<String> = read { statements.flatMapTo(HashSet()) { tables(it).reads } }

  /**
   * [query] now, and again after every commit that touches a table [sql] reads, however deep in it. Commits that arrive while
   * the collector is busy count as one.
   */
  fun <T> observe(sql: String, query: suspend Sql.() -> T): Flow<T> = observe(listOf(sql), query)

  fun <T> observe(sql: List<String>, query: suspend Sql.() -> T): Flow<T> = flow {
    val tables = tablesOf(sql)
    var seen: Long? = null
    version.collect { now ->
      val before = seen
      seen = now
      if (before == null || changesSince(before).touch(tables)) emit(read(query))
    }
  }

  /** Waits for what is running. Readers first, so that the last close, which checkpoints, is the writer's. */
  suspend fun close() = withContext(NonCancellable + context) {
    writing.withLock {
      repeat(readers.size) { free.acquire() }
      readers.forEach { it.close() }
      writer.close()
    }
  }

  companion object {
    suspend fun open(
      driver: SQLiteDriver,
      path: String,
      readers: Int = 3,
      context: CoroutineContext = Dispatchers.IO,
      migrations: Migrations = Migrations.Core,
    ): CoreDatabase = withContext(context) {
      val writer = open(driver, path, readOnly = false)
      val opened = mutableListOf(writer)
      try {
        migrations.run(writer)
        repeat(readers) { opened += open(driver, path, readOnly = true) }
      } catch (e: Throwable) {
        opened.asReversed().forEach { it.close() }
        throw e
      }
      CoreDatabase(writer, opened.drop(1), context)
    }

    private fun open(driver: SQLiteDriver, path: String, readOnly: Boolean) = Sql(driver.open(path)).apply {
      execute("PRAGMA journal_mode = WAL")
      // FULL: a commit is on disk when it returns. The server is acked right after, so one lost to a power cut would be
      // missing until the next reset. One flush per batch is nothing next to the batch.
      execute("PRAGMA synchronous = FULL")
      execute("PRAGMA foreign_keys = ON")
      execute("PRAGMA busy_timeout = 5000")
      execute("PRAGMA cache_size = -8000")
      execute("PRAGMA journal_size_limit = 33554432")
      if (readOnly) execute("PRAGMA query_only = ON")
    }
  }
}

/**
 * [tables] that changed; null when too much has for it to be known. [retiled] are row keys, when all that changed in the asset
 * tables is the flags or color of those few: a timeline then patches itself. Null means "read again". [urgent]: the user caused
 * some of it. Where [retiled] is known, [left] are rows that are out of the timeline now besides.
 */
class Changes(val tables: Set<String>?, val retiled: Set<Long>? = null, val urgent: Boolean = false, val left: Set<Long> = emptySet()) {
  fun touch(others: Set<String>) = tables == null || tables.any { it in others }
}

/** The last commits, so that a collector which missed some still learns what they changed. */
internal class CommitLog(private val limit: Int = 64) {
  private val recent = ArrayDeque<Changes>()
  private val number = MutableStateFlow(0L)
  val version: StateFlow<Long> = number

  fun add(changes: Changes) {
    if (changes.tables?.isEmpty() == true) return
    synchronized(recent) {
      recent += changes
      if (recent.size > limit) recent.removeFirst()
      number.value++
    }
  }

  fun since(version: Long): Changes = synchronized(recent) {
    val count = number.value - version
    if (count > recent.size) return Changes(null, urgent = recent.any { it.urgent })
    val missed = recent.takeLast(count.toInt())
    val rows = HashSet<Long>()
    val known = missed.filter { it.touch(ASSET_TABLES) }.all { change -> change.retiled?.let { rows.addAll(it) } != null }
    Changes(
      missed.flatMapTo(HashSet()) { it.tables.orEmpty() }, rows.takeIf { known }, missed.any { it.urgent }, missed.flatMapTo(HashSet()) { it.left },
    )
  }
}
