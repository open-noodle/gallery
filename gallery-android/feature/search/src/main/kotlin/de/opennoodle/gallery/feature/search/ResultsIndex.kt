package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TimelineOrder
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.search.Results
import de.opennoodle.gallery.core.rest.search.ResultsSource
import de.opennoodle.gallery.core.rest.search.SearchHit
import de.opennoodle.gallery.core.rest.search.SearchOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap

/**
 * One answer as the grid reads it: every photo in the answer's order, as an [IndexSnapshot]. A month of a browse answer is a run of
 * stand-ins of its count until it is read, at its first day, so the grid has its whole length at once; a month is read where the grid
 * asks for its pictures, and nowhere else. A photo's row is its server id, which no row
 * of the database has (theirs have no high half).
 */
class ResultsIndex(
  results: Results,
  private val work: CoroutineScope,
  private val month: suspend (String) -> List<SearchHit>,
) : AutoCloseable {
  private val hits = ConcurrentHashMap<RowKey, SearchHit>()
  private val months: List<Month>
  private val loading = Semaphore(PARALLEL)
  private val own = CoroutineScope(work.coroutineContext + SupervisorJob(work.coroutineContext[Job]))
  private var version = 0L

  /** The answer; a paged one grows ([page]). */
  @Volatile var results: Results = results
    private set

  private class Month(val month: String, val count: Int, var hits: List<SearchHit>? = null, var asked: Boolean = false)

  private val _snapshot = MutableStateFlow<IndexSnapshot?>(null)
  val snapshot: StateFlow<IndexSnapshot?> = _snapshot.asStateFlow()

  /** Where the order is not by date: the grid has no days to show. */
  val isRanked: Boolean get() = results.order == SearchOrder.Relevance

  init {
    months = if (this.results.source == ResultsSource.Timeline) results.buckets.orEmpty().filter { it.count > 0 }.map { Month(it.month, it.count) } else emptyList()
    publish()
    // The first months, before anybody asks.
    months.take(2).forEach(::read)
  }

  /** A paged answer's next page, of the same question: it only adds. */
  fun page(newer: Results) {
    if (months.isNotEmpty() || newer.round != results.round || newer.forState != results.forState || newer.hits === results.hits) return
    results = newer
    publish()
  }

  /** Of those of [rows] that are read. Asks for the months of the others. */
  fun details(rows: Collection<RowKey>): List<AssetDetails> = rows.mapNotNull { row ->
    hits[row]?.let(::details) ?: run {
      // Its own month alone. Reading the next one too made a chain: each month read is a new snapshot, whose new photos the grid
      // asks for ahead, which read the month after, and so on through all of them, a new list and a redraw for every one.
      if (row.high == STAND_IN) months.getOrNull((row.low ushr 32).toInt())?.let(::read)
      null
    }
  }

  /** The photos read so far, in the answer's order: what the viewer swipes through. */
  fun shownIds(): List<RemoteId> = snapshot.value?.let { list -> (0 until list.size).mapNotNull { idOf(list.key(it)) } }.orEmpty()

  /** The server's id of [row]. */
  fun idOf(row: RowKey): RemoteId? = hits[row]?.let { RemoteId.parse(it.id) }

  private fun read(at: Month) {
    synchronized(at) {
      if (at.asked) return
      at.asked = true
    }
    own.launch {
      try {
        val read = loading.withPermit { month(at.month) }
        synchronized(this@ResultsIndex) { at.hits = read }
        publish()
      } catch (_: AppException) {
        // Asked again when the grid asks again.
        synchronized(at) { at.asked = false }
      }
    }
  }

  @Synchronized
  private fun publish() {
    val all = ArrayList<Pair<RowKey, SearchHit?>>()
    val days = ArrayList<Int>()
    if (months.isEmpty()) {
      for (hit in results.hits.orEmpty()) {
        val key = keyOf(hit) ?: continue
        hits[key] = hit
        all += key to hit
        days += dayOf(hit)
      }
    } else {
      months.forEachIndexed { m, at ->
        val read = at.hits
        if (read != null) {
          for (hit in read) {
            val key = keyOf(hit) ?: continue
            hits[key] = hit
            all += key to hit
            days += dayOf(hit)
          }
        } else {
          val first = runCatching { LocalDate.parse(at.month.take(10)).toEpochDay().toInt() }.getOrDefault(0)
          repeat(at.count) { i ->
            all += RowKey(STAND_IN, (m.toLong() shl 32) or i.toLong()) to null
            days += first
          }
        }
      }
    }
    val size = all.size
    val high = LongArray(size) { all[it].first.high }
    val low = LongArray(size) { all[it].first.low }
    val day = if (isRanked) IntArray(size) else IntArray(size) { days[it] }
    val flags = IntArray(size) { i -> all[i].second?.let(::flagsOf) ?: 0 }
    val sections = ArrayList<Int>()
    for (i in 0 until size) if (i == 0 || day[i] != day[i - 1]) sections += i
    val order = when {
      results.byUpload -> TimelineOrder.LastAddedFirst
      results.order == SearchOrder.Oldest -> TimelineOrder.OldestFirst
      else -> TimelineOrder.NewestFirst
    }
    _snapshot.value = IndexSnapshot(++version, size, high, low, day, IntArray(size), flags, sections.toIntArray(), order)
  }

  override fun close() = own.cancel()

  companion object {
    /** The high half of a stand-in's key; a real one is a server id. */
    const val STAND_IN = 0x5EA4C4L
    private const val PARALLEL = 2

    fun keyOf(hit: SearchHit): RowKey? = RemoteId.parse(hit.id)?.let { RowKey(it.high, it.low) }?.takeIf { it.high != 0L && it.high != STAND_IN }

    private fun dayOf(hit: SearchHit): Int = hit.localTime?.let { Math.floorDiv(it, 86_400_000L).toInt() } ?: 0

    private fun flagsOf(hit: SearchHit): Int =
      TileFlags.ON_SERVER or (if (hit.isVideo) TileFlags.VIDEO else 0) or (if (hit.isFavorite) TileFlags.FAVORITE else 0) or (if (hit.livePhoto != null) TileFlags.MOTION else 0)

    /** What a tile and the viewer need, as far as the answer says. */
    fun details(hit: SearchHit): AssetDetails? {
      val id = RemoteId.parse(hit.id) ?: return null
      val ref = AssetRef(RowKey(id.high, id.low), id)
      return AssetDetails(
        ref = ref, owner = hit.owner?.let(RemoteId::parse), kind = if (hit.isVideo) AssetKind.Video else AssetKind.Image, name = hit.name.orEmpty(),
        createdAt = hit.localTime ?: 0, localDateTime = hit.localTime, width = null, height = null, durationMs = hit.durationMs,
        isFavorite = hit.isFavorite, isEdited = false, motionVideo = hit.livePhoto?.let(RemoteId::parse), isMotion = hit.livePhoto != null,
        isAnimated = false, visibility = when (hit.visibility) {
          "archive" -> AssetVisibility.Archive
          "timeline" -> AssetVisibility.Timeline
          else -> null
        },
        deletedAt = null, uploadedAt = null, stack = null, library = null, thumbHash = hit.thumbHash, deviceVersion = null, orientation = 0,
      )
    }
  }
}
