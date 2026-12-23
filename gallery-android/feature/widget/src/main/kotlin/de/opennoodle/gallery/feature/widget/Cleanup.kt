package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.core.rest.cleanup.CleanupHub
import de.opennoodle.gallery.core.rest.cleanup.CleanupQueue
import de.opennoodle.gallery.core.rest.cleanup.CountState
import de.opennoodle.gallery.core.rest.cleanup.Support
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** A size in bytes, said as the Cleanup screen says sizes ("1.2 GiB"). */
data class WidgetBytes(val bytes: Long)

/**
 * One queue a medium Cleanup widget lists: [queue] the server's name of it, [name] and [countText] as the Cleanup overview says them
 * (no [countText]: the count is said as a number), [picture] its first photo's file, and where a tap on it goes.
 */
data class CleanupRow(
  val queue: String,
  val name: WidgetText,
  val count: Int,
  val bytes: Long,
  val countText: WidgetText? = null,
  val picture: String? = null,
  val link: String,
)

/**
 * What a Cleanup widget shows at one size (`specs/2026-12-15-native-widgets-design.md`, "9. Cleanup"; the shared fixture `cleanup.json`
 * says each field): a [message], or the [bytes] that could be freed with its [title], the small size's [action], the medium size's
 * [rows]; [empty] when nothing is to be freed, and [stale] the age of numbers fetched more than a day ago.
 */
data class CleanupPlan(
  val message: StatusMessage? = null,
  val bytes: Long? = null,
  val title: WidgetText? = null,
  val action: WidgetText? = null,
  val rows: List<CleanupRow> = emptyList(),
  val empty: Boolean = false,
  val stale: WidgetText? = null,
  /** Where a tap on the widget goes, without the scheme; null: the app. */
  val link: String? = null,
  val reload: PlanReload = PlanReload.Never,
  val wish: WidgetSource? = null,
)

object CleanupPlanner {
  /** Older than this, the numbers say the day they are of. Exactly a day is not. */
  const val DAY = 24 * 60 * 60 * 1000L

  /** Of a server without cleanup, and of numbers that say their age: asked again in an hour. */
  const val HOUR = 60 * 60 * 1000L

  /** The queues the medium size lists. */
  const val ROWS = 3

  /**
   * Those of [queues] with something in them, the most bytes first, equal bytes in the overview's order. Of a name this version does
   * not know, none.
   */
  fun shown(queues: List<ShelfCleanupQueue>): List<ShelfCleanupQueue> =
    queues.filter { it.count > 0 && it.id in ShelfCleanup.known }.sortedWith(compareByDescending<ShelfCleanupQueue> { it.bytes }.thenBy { ShelfCleanup.known.indexOf(it.id) })

  /** The Cleanup widget at [family] (`systemSmall`; any other size is the medium one) at [now]. */
  fun plan(contents: ShelfContents, family: String, now: Long): CleanupPlan {
    val shelf = when (contents) {
      ShelfContents.SignedOut -> return CleanupPlan(StatusMessage.SignedOut)
      ShelfContents.Waiting -> return CleanupPlan(StatusMessage.CleanupWaiting, wish = WidgetSource.Cleanup)
      is ShelfContents.Ready -> contents.shelf
    }
    val cleanup = shelf.cleanup ?: return CleanupPlan(StatusMessage.CleanupWaiting, wish = WidgetSource.Cleanup)
    if (!cleanup.supported) return CleanupPlan(StatusMessage.CleanupUnavailable, reload = PlanReload.After(now + HOUR), wish = WidgetSource.Cleanup)
    val turns = cleanup.fetchedAt + DAY + 1
    val stale = now >= turns
    val shown = shown(cleanup.queues)
    val base = CleanupPlan(
      bytes = cleanup.bytes, link = LINK, wish = WidgetSource.Cleanup,
      stale = if (stale) WidgetText.of(S.widget_cleanup_as_of, "day" to WidgetDay(cleanup.fetchedAt)) else null,
      reload = PlanReload.After(if (stale) now + HOUR else turns),
    )
    if (shown.isEmpty()) return base.copy(empty = true, title = WidgetText.of(S.widget_cleanup_nothing))
    return if (family == WidgetRefresher.SMALL) {
      base.copy(title = WidgetText.of(S.widget_cleanup_could_free), action = WidgetText.of(S.widget_cleanup_review))
    } else {
      base.copy(title = WidgetText.of(S.widget_cleanup_to_free, "size" to WidgetBytes(cleanup.bytes)), rows = shown.take(ROWS).map(::row))
    }
  }

  private fun row(queue: ShelfCleanupQueue) = CleanupRow(
    queue.id, WidgetText.of(nameOf(queue.id)), queue.count, queue.bytes, countText(queue), queue.picture, "$LINK?queue=${queue.id}",
  )

  /** As the overview says a queue's count; null: the count alone. */
  private fun countText(queue: ShelfCleanupQueue): WidgetText? = when {
    queue.id == "space_hogs" -> WidgetText.of(S.cleanup_queue_count_files, "count" to queue.count)
    queue.id == "bursts" -> WidgetText.of(S.cleanup_up_to_count, "count" to queue.count)
    queue.id == "duplicates" -> WidgetText.of(S.cleanup_queue_count_groups, "count" to queue.count)
    queue.analysing -> WidgetText.of(S.cleanup_queue_count_so_far, "count" to queue.count)
    else -> null
  }

  /** The overview's name of a queue. */
  fun nameOf(queue: String): StringKey = when (queue) {
    "space_hogs" -> S.cleanup_queue_space_hogs
    "bursts" -> S.cleanup_queue_bursts
    "screenshots" -> S.cleanup_queue_screenshots
    "duplicates" -> S.cleanup_queue_duplicates
    else -> S.cleanup_queue_blurry
  }

  const val LINK = "cleanup"
}

/**
 * The Cleanup overview's figures as a background run fetches them for the widget (spec, "9. Cleanup"), with the calls the overview
 * makes (`OverviewModel`): whether the server has cleanup, each quick win's count, and the first photo of those of the three the
 * widget shows that the overview gives a cover. Null where the server cannot say now: what was fetched before stays.
 */
object CleanupFetch {
  suspend fun of(hub: CleanupHub, now: Long): ShelfCleanup? = hub.onHub { fetch(this, now) }

  private suspend fun fetch(hub: CleanupHub, now: Long): ShelfCleanup? {
    when (hub.probe().await()) {
      Support.Unsupported -> return ShelfCleanup(now, supported = false)
      is Support.Supported -> Unit
      Support.Unknown, Support.Unavailable -> return null
    }
    val counts = coroutineScope { CleanupQueue.quickWins.map { queue -> async { queue to hub.countOf(queue) } }.awaitAll() }
    if (counts.none { it.second is CountState.Loaded }) return null
    // Refused, or failed: not counted, as the overview counts neither in what could be freed.
    val loaded = counts.mapNotNull { (queue, state) -> (state as? CountState.Loaded)?.let { queue to it } }
    val rows = loaded.map { (queue, state) -> ShelfCleanupQueue(queue.wire, state.count.count, state.count.bytes, state.count.isAnalysing) }
    val shown = CleanupPlanner.shown(rows).take(CleanupPlanner.ROWS).mapTo(HashSet()) { it.id }
    val pictured = loaded.zip(rows) { (queue, state), row ->
      if (row.id !in shown) row else hub.coverOf(queue, state)?.let { row.copy(picture = ShelfWriter.fileOf(it.id), photo = it.id) } ?: row
    }
    return ShelfCleanup(now, pictured.sumOf { it.bytes }, pictured)
  }
}
