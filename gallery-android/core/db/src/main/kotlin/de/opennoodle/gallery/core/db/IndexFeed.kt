package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.IndexSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** How often an index may be read again. */
internal class Pace(
  /** The next build begins no sooner than this many times what the last one took. */
  val rest: Int = 5,
  /** Nor sooner than this: every new snapshot is also work for the screen that shows it, however fast it was read. */
  val least: Duration = 200.milliseconds,
  val time: TimeSource = TimeSource.Monotonic,
)

/**
 * The index of one query, kept like the database: one build at a time, however many commits there were, and patches where only
 * tiles changed. The pace holds for both, each for itself, so a sync or a hash run cannot keep a core busy; what the user caused
 * ([CoreDatabase.write] with `urgent`, [refresh]) is read at once.
 *
 * [snapshots] is collected by one collector at a time, and goes on where the one before it ended.
 */
internal class IndexFeed(private val db: CoreDatabase, private val query: IndexQuery, private val pace: Pace = Pace()) {
  private val asked = MutableStateFlow(0L)
  private var answered = 0L
  private var seen = 0L
  private var last: IndexSnapshot? = null
  private var nextBuild: TimeMark? = null
  private var nextPatch: TimeMark? = null

  var builds = 0
    private set
  var patches = 0
    private set

  fun refresh() {
    asked.value++
  }

  val snapshots: Flow<IndexSnapshot> = flow {
    val tables = db.tablesOf(query.statements)
    last?.let { emit(it) }
    while (true) {
      val now = db.version.value
      val request = asked.value
      val before = last
      val changes = db.changesSince(seen)
      if (before == null || request != answered || changes.touch(tables)) {
        val patch = before != null && request == answered && canPatch(changes, tables)
        if (before != null && request == answered && !changes.urgent) {
          val rest = -((if (patch) nextPatch else nextBuild)?.elapsedNow() ?: Duration.ZERO)
          // More may have come meanwhile, so what to do is decided anew.
          if (rest.isPositive()) {
            waitFor(rest) { request != asked.value || db.changesSince(seen).urgent }
            continue
          }
        }
        val start = pace.time.markNow()
        val next = (if (patch) db.read { patched(before, changes, now) }?.also { patches++ } else null)
          ?: db.read { query.snapshot(this, now) }.also { builds++ }
        val end = pace.time.markNow() + maxOf(start.elapsedNow() * pace.rest, pace.least)
        if (patch) nextPatch = end else nextBuild = end
        seen = now
        answered = request
        last = next
        if (before == null || !next.shows(before)) emit(next)
      } else {
        seen = now
        combine(db.version, asked) { version, request -> version != now || request != answered }.first { it }
      }
    }
  }

  private fun canPatch(changes: Changes, tables: Set<String>) = changes.retiled != null && changes.tables!!.all { it in ASSET_TABLES || it !in tables } &&
    (query.isPatchable || changes.retiled.isEmpty() && changes.left.isNotEmpty()) && (query.showsTimelineOnly || changes.left.isEmpty())

  private fun Sql.patched(before: IndexSnapshot, changes: Changes, version: Long): IndexSnapshot? {
    if (changes.left.isNotEmpty() && query.uncovers(this, before, changes.left)) return null
    val retiled = changes.retiled!! - changes.left
    val rest = if (changes.left.isEmpty()) before else before.without(version, changes.left)
    return if (retiled.isEmpty() && rest !== before) rest else query.retiled(this, rest, retiled, version)
  }

  private suspend fun waitFor(rest: Duration, sooner: () -> Boolean) {
    withTimeoutOrNull(rest) { combine(db.version, asked) { _, _ -> sooner() }.first { it } }
  }
}
