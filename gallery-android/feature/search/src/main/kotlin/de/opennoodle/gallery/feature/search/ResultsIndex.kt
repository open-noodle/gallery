package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.PagePlace
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.RowSuccessors
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TileMarks
import de.opennoodle.gallery.core.api.TimelineAnchor
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelineOrder
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.api.anchorAt
import de.opennoodle.gallery.core.api.positionOf
import de.opennoodle.gallery.core.api.positionOfDay
import de.opennoodle.gallery.core.api.thumbhashColor
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.search.Results
import de.opennoodle.gallery.core.rest.search.ResultsSource
import de.opennoodle.gallery.core.rest.search.SearchHit
import de.opennoodle.gallery.core.rest.search.SearchOrder
import de.opennoodle.gallery.core.rest.search.SearchPage
import de.opennoodle.gallery.core.rest.search.SearchServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * One answer as a page's grid reads it: the search [TimelineSource], the "paged server search" kind, which a page
 * shows in place of its own photos while it is searched. Every photo is a row of its server id, which no row of the database has
 * (theirs have no high half), so a photo this phone has not synced shows as one it has.
 *
 * - A browse answer (months) has its whole length at once: a month is a run of stand-ins of its count, at its first day, until it is
 *   read, which happens where the grid asks for its pictures and nowhere else, [MONTHS] at a time. Above [HELD] photos read, the
 *   months read longest ago go back to stand-ins.
 * - A paged answer (smart or metadata search) reads its pages [AHEAD] beyond the furthest row the grid reached. Metadata pages have
 *   no months, so their rows stand in the order of their days, keeping the server's order within a day; relevance keeps the
 *   server's order, so its days are in none, and the grid shows one group without headings.
 * - A photo named twice shows once. A photo's day is the wall clock where it was taken, else the instant in this phone's zone, and
 *   the day it came for an answer by upload. Its colour, until its picture is drawn, is its thumbhash's average.
 * - A new snapshot comes at most every [PACE_MS] while answers land. Reading again ([refresh]) never shows a shorter list than the
 *   last until it is through.
 *
 * [scope] is the page's whose grid it stands in.
 */
class ResultsIndex(
  results: Results,
  work: CoroutineScope,
  override val scope: TimelineScope = TimelineScope.Other(SEARCH, ""),
  private val zone: ZoneId = ZoneId.systemDefault(),
  /** A page of a paged answer, asked as its first page was. */
  private val page: suspend (Int) -> SearchPage = { SearchPage(emptyList(), null) },
  /** A month of a browse answer, asked as its months were. */
  private val month: suspend (String) -> List<SearchHit>,
) : TimelineSource {
  private val hits = ConcurrentHashMap<RowKey, SearchHit>()
  private val months: List<Month>
  private val loading = Semaphore(MONTHS)
  private val own = CoroutineScope(work.coroutineContext + SupervisorJob(work.coroutineContext[Job]))
  private var version = 0L
  /** Months read, in the order they were: the first to go back to stand-ins. */
  private var readOrder = 0L

  /** The answer this index shows. */
  val results: Results = results

  /** [shown]: the rows the last snapshot had of it, stand-ins or photos; what takes their places next succeeds them. */
  private class Month(
    val month: String, val count: Int, var hits: List<SearchHit>? = null, var asked: Boolean = false, var readAt: Long = 0, var shown: List<RowKey> = emptyList(),
  ) {
    var reading: Job? = null

    /** The first day of the month. */
    val day: Int get() = runCatching { LocalDate.parse(month.take(10)).toEpochDay().toInt() }.getOrDefault(0)
  }

  /** The rows of a paged answer so far, in their order: one per photo. */
  private val paged = ArrayList<SearchHit>()
  private val seen = HashSet<RowKey>()
  private var nextPage: Int? = null
  private var reading: Job? = null
  /** The furthest position the grid reached. */
  private var reached = 0
  /** Positions of the read rows of the last snapshot. */
  @Volatile private var positions: Map<RowKey, Int> = emptyMap()
  /** Rows shown last: reading again shows nothing shorter until it is through. */
  private var shownSize = 0
  /** A paged answer read again: its rows, until they are as many as those shown. */
  private var rereading: Rebuild? = null

  private class Rebuild(val rows: ArrayList<SearchHit> = ArrayList(), val seen: HashSet<RowKey> = HashSet())

  private var cooling: Job? = null
  private var dirty = false

  private val _state = MutableStateFlow<TimelineState>(TimelineState.Loading)
  override val state: StateFlow<TimelineState> = _state.asStateFlow()

  /** The last snapshot, for whoever only draws it. */
  val snapshot: IndexSnapshot? get() = (_state.value as? TimelineState.Ready)?.snapshot

  /** Where the order is not by date: the grid has no days to show. */
  val isRanked: Boolean get() = results.order == SearchOrder.Relevance

  private val isPaged: Boolean get() = results.source != ResultsSource.Timeline

  override val capabilities: Set<TimelineCapability> =
    (if (isRanked) emptySet() else setOf(TimelineCapability.Days)) + (if (isPaged) setOf(TimelineCapability.LoadsMore) else emptySet())

  override val changes: Flow<RowChange> = emptyFlow()

  init {
    months = if (!isPaged) results.buckets.orEmpty().filter { it.count > 0 }.map { Month(it.month, it.count) } else emptyList()
    if (isPaged) {
      synchronized(this) {
        add(results.hits.orEmpty(), paged, seen)
        nextPage = results.nextPage?.takeIf { results.hits.orEmpty().isNotEmpty() }
      }
    }
    changed()
    // The first months, before anybody asks.
    months.take(2).forEach(::read)
    readAhead()
  }

  /** Where a grid opens this answer, once [open] found it; null: at the top. */
  var opensAt: TimelineAnchor? = null
    private set

  /**
   * Reads what is around [place] and finds the photo there, or the closest in time, before anybody shows this answer: the months next
   * to it, or the pages down to it, at most [FAR]. Beyond them, and by relevance, which has no dates, the answer opens at its top.
   */
  suspend fun open(place: PagePlace) {
    val day = place.anchor.day
    if (isRanked) return
    if (isPaged) {
      if (!readDownTo(day)) return
    } else {
      val closest = months.indices.minByOrNull { abs(months[it].day - day) } ?: return
      // The day may be closer to a photo of the month before or after.
      val around = (closest - 1..closest + 1).mapNotNull(months::getOrNull)
      around.forEach(::read)
      around.mapNotNull { it.reading }.joinAll()
    }
    synchronized(this) {
      cooling?.cancel()
      cooling = null
      dirty = false
      publish()
    }
    opensAt = snapshot?.let { nearest(it, place) }
  }

  /** The rows read reach past [day], or are all there are. */
  private suspend fun readDownTo(day: Int): Boolean {
    while (true) {
      val before = synchronized(this) {
        val last = paged.lastOrNull()?.let(::dayOf) ?: return nextPage == null
        if (nextPage == null || (if (results.order == SearchOrder.Oldest) last > day else last < day)) return true
        if (paged.size >= FAR * SearchServer.PAGE) return false
        reached = maxOf(reached, paged.size)
        paged.size
      }
      readAhead()
      reading?.join()
      // Nothing came: the page failed.
      if (synchronized(this) { paged.size == before && nextPage != null }) return false
    }
  }

  private fun nearest(list: IndexSnapshot, place: PagePlace): TimelineAnchor? {
    val same = place.photo?.ref?.remote?.let { list.positionOf(RowKey(it.high, it.low)) } ?: list.positionOf(place.anchor.row)
    if (same >= 0) return list.anchorAt(same, place.anchor.offset)
    val time = place.photo?.let { if (results.byUpload) it.uploadedAt else it.localDateTime ?: it.createdAt }
    fun away(i: Int): Long = timeOf(hits[list.key(i)])?.let { at -> time?.let { abs(at - it) } } ?: 0
    val at = (0 until list.size).filter { hits.containsKey(list.key(it)) }.minWithOrNull(compareBy({ abs(list.days[it] - place.anchor.day) }, ::away))
      ?: list.positionOfDay(place.anchor.day)
    return if (at < 0) null else list.anchorAt(at, TimelineAnchor.UNDER_HEADER)
  }

  private fun timeOf(hit: SearchHit?): Long? = if (results.byUpload) hit?.uploadedAt else hit?.localTime ?: hit?.takenAt

  /** Of those of [rows] that are read. Asks for the months of the others, and the pages beyond the furthest of them. */
  override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> = rows.mapNotNull { row ->
    hits[row]?.let { hit ->
      positions[row]?.let(::reach)
      details(hit)
    } ?: run {
      // Its own month alone. Reading the next one too made a chain: each month read is a new snapshot, whose new photos the grid
      // asks for ahead, which read the month after, and so on through all of them, a new list and a redraw for every one.
      if (row.high == STAND_IN) months.getOrNull((row.low ushr 32).toInt())?.let(::read)
      null
    }
  }

  /** As far as the answer says: no stacks and no spaces. The grid asks again with each snapshot. */
  override fun marks(rows: List<RowKey>): Flow<List<TileMarks>> = flowOf(
    rows.mapNotNull { row ->
      val hit = hits[row] ?: return@mapNotNull null
      TileMarks(row, if (hit.isVideo) hit.durationMs else null, !hit.isVideo && hit.livePhoto == null && hit.durationMs != null, 0, 0, null)
    },
  )

  /** The grid shows [position]: pages are read until some lie beyond it. */
  fun reach(position: Int) {
    synchronized(this) {
      if (position <= reached) return
      reached = position
    }
    readAhead()
  }

  override suspend fun loadMore() = reach(shownSize)

  /** The photos read so far, in the answer's order: what the viewer swipes through. */
  fun shownIds(): List<RemoteId> = snapshot?.let { list -> (0 until list.size).mapNotNull { idOf(list.key(it)) } }.orEmpty()

  /** The server's id of [row]. */
  fun idOf(row: RowKey): RemoteId? = hits[row]?.let { RemoteId.parse(it.id) }

  /**
   * Reads again what was read: the months that were, or the pages from the first. What is shown stays until the new reading is as
   * long, or through.
   */
  override fun refresh() {
    if (!isPaged) return rereadMonths()
    synchronized(this) {
      reading?.cancel()
      reading = null
      rereading = Rebuild()
      nextPage = 1
    }
    readAhead()
  }

  private fun rereadMonths() {
    val read = synchronized(this) { months.filter { it.hits != null } }
    own.launch {
      try {
        val again = read.map { at -> async { loading.withPermit { month(at.month) } } }.awaitAll()
        synchronized(this@ResultsIndex) { read.zip(again).forEach { (at, hits) -> at.hits = hits } }
        changed()
      } catch (_: AppException) {
        // What was read stays.
      }
    }
    synchronized(this) { months.forEach { if (it.hits == null) it.asked = false } }
  }

  private fun read(at: Month) {
    synchronized(at) {
      if (at.asked) return
      at.asked = true
      at.reading = own.launch(start = CoroutineStart.LAZY) { readMonth(at) }
    }
    at.reading?.start()
  }

  private suspend fun readMonth(at: Month) {
    try {
      val read = loading.withPermit { month(at.month) }
      synchronized(this) {
        at.hits = read
        at.readAt = ++readOrder
        forgetOldMonths(keep = at)
      }
      changed()
    } catch (_: AppException) {
      // Asked again when the grid asks again.
      synchronized(at) { at.asked = false }
    }
  }

  /** Above [HELD] photos read, the months read longest ago go back to stand-ins, to be read again where the grid asks. */
  private fun forgetOldMonths(keep: Month) {
    var held = months.sumOf { it.hits?.size ?: 0 }
    if (held <= HELD) return
    for (old in months.filter { it.hits != null && it !== keep }.sortedBy { it.readAt }) {
      if (held <= HELD) break
      held -= old.hits!!.size
      old.hits!!.forEach { hit -> keyOf(hit)?.let(hits::remove) }
      old.hits = null
      synchronized(old) { old.asked = false }
    }
  }

  /** The next page, while the rows read reach fewer than [AHEAD] pages beyond the furthest the grid reached. */
  private fun readAhead() {
    if (!isPaged) return
    val job = synchronized(this) {
      val number = nextPage ?: return
      val built = rereading?.rows?.size ?: paged.size
      if (reading?.isActive == true || rereading == null && built >= reached + AHEAD * SearchServer.PAGE) return
      own.launch(start = CoroutineStart.LAZY) { readPage(number) }.also { reading = it }
    }
    job.start()
  }

  private suspend fun readPage(number: Int) {
    val me = currentCoroutineContext()[Job]
    val read = try {
      page(number)
    } catch (_: AppException) {
      // Asked again when the grid reaches further, or the user asks again: this reading has ended.
      return
    }
    synchronized(this) {
      // Read again meanwhile: what this reading brought belongs to the one before, and another reads now.
      if (reading !== me) return
      val again = rereading
      add(read.hits, again?.rows ?: paged, again?.seen ?: seen)
      nextPage = read.nextPage?.takeIf { read.hits.isNotEmpty() }
      if (again != null && (nextPage == null || again.rows.size >= shownSize)) {
        paged.clear()
        paged.addAll(again.rows)
        seen.clear()
        seen.addAll(again.seen)
        rereading = null
      }
      reading = null
    }
    if (rereading == null) changed()
    readAhead()
  }

  /** Each photo once; pages say no months, so their rows go in the order of their days, the server's order within a day. */
  private fun add(read: List<SearchHit>, into: ArrayList<SearchHit>, seen: HashSet<RowKey>) {
    for (hit in read) {
      val key = keyOf(hit) ?: continue
      if (!seen.add(key)) continue
      hits[key] = hit
      into += hit
    }
    if (!isRanked) {
      val newest = results.order != SearchOrder.Oldest
      // Stable: the server's order stays within a day.
      into.sortWith(compareBy<SearchHit> { dayOf(it) }.let { if (newest) it.reversed() else it })
    }
  }

  /** A new snapshot now, then none for [PACE_MS]; what changed meanwhile comes after it. */
  private fun changed() {
    synchronized(this) {
      if (cooling?.isActive == true) {
        dirty = true
        return
      }
      publish()
      dirty = false
      cooling = own.launch {
        delay(PACE_MS)
        val again = synchronized(this@ResultsIndex) {
          cooling = null
          dirty
        }
        if (again) changed()
      }
    }
  }

  private fun publish() {
    val all = ArrayList<Pair<RowKey, SearchHit?>>()
    val days = ArrayList<Int>()
    val placed = HashSet<RowKey>()
    val successors = ArrayList<Pair<RowKey, RowKey>>()
    if (isPaged) {
      for (hit in paged) {
        val key = keyOf(hit) ?: continue
        all += key to hit
        days += dayOf(hit)
      }
    } else {
      months.forEachIndexed { m, at ->
        val from = all.size
        val read = at.hits
        if (read != null) {
          for (hit in read) {
            val key = keyOf(hit) ?: continue
            if (!placed.add(key)) continue
            hits[key] = hit
            all += key to hit
            days += dayOf(hit)
          }
        } else {
          val first = at.day
          repeat(at.count) { i ->
            all += RowKey(STAND_IN, (m.toLong() shl 32) or i.toLong()) to null
            days += first
          }
        }
        // A month read (or forgotten) since the last snapshot: each of its rows is succeeded by the one in its place, so that whatever
        // held a stand-in, the grid's anchor above all, goes on with the photo that took its place, not with the next month.
        val now = (from until all.size).map { all[it].first }
        val before = at.shown
        if (before.isNotEmpty() && now.isNotEmpty() && before.first() != now.first()) {
          before.forEachIndexed { i, key -> successors += key to now[minOf(i, now.size - 1)] }
        }
        at.shown = now
      }
    }
    val size = all.size
    val high = LongArray(size) { all[it].first.high }
    val low = LongArray(size) { all[it].first.low }
    val day = days.toIntArray()
    val flags = IntArray(size) { i -> all[i].second?.let(::flagsOf) ?: 0 }
    val colors = IntArray(size) { i -> thumbhashColor(all[i].second?.thumbHash) }
    val shapes = ShortArray(size) { i -> all[i].second?.ratio?.let(::shapeOf) ?: 0 }
    val sections = ArrayList<Int>()
    for (i in 0 until size) if (i == 0 || day[i] != day[i - 1]) sections += i
    val order = when {
      isRanked -> TimelineOrder.Ranked
      results.byUpload -> TimelineOrder.LastAddedFirst
      results.order == SearchOrder.Oldest -> TimelineOrder.OldestFirst
      else -> TimelineOrder.NewestFirst
    }
    positions = HashMap<RowKey, Int>(size).also { map -> all.forEachIndexed { i, (key, hit) -> if (hit != null) map[key] = i } }
    shownSize = size
    _state.value = TimelineState.Ready(
      IndexSnapshot(
        ++version, size, high, low, day, colors, flags, sections.toIntArray(), order,
        successors = if (successors.isEmpty()) RowSuccessors.None else RowSuccessors(
          LongArray(successors.size) { successors[it].first.low }, LongArray(successors.size) { successors[it].second.low },
          LongArray(successors.size) { successors[it].first.high }, LongArray(successors.size) { successors[it].second.high },
        ),
        shapes = shapes.takeIf { s -> s.any { it != 0.toShort() } },
      ),
    )
  }

  /** Under the day it was taken where it was taken, as the timeline shows it; by upload, under the day it came. */
  private fun dayOf(hit: SearchHit): Int {
    if (results.byUpload) hit.uploadedAt?.let { return inZone(it) }
    hit.localTime?.let { return Math.floorDiv(it, DAY_MS).toInt() }
    return hit.takenAt?.let(::inZone) ?: 0
  }

  private fun inZone(ms: Long): Int = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toEpochDay().toInt()

  override fun close() = own.cancel()

  companion object {
    /** The high half of a stand-in's key; a real one is a server id. */
    const val STAND_IN = 0x5EA4C4L

    /** Months read at once. */
    const val MONTHS = 3

    /** Pages read beyond the furthest row the grid reached. */
    const val AHEAD = 2

    /** Pages read at most to open an answer where the user is. */
    const val FAR = 10

    /** A new snapshot no sooner than this after the last while answers land: each one is work for the screen. */
    const val PACE_MS = 120L

    /** Photos of a browse answer held at most. */
    const val HELD = 60_000

    /** [TimelineScope.Other]'s kind of an index that stands alone. */
    const val SEARCH = "search"

    private const val DAY_MS = 86_400_000L

    fun keyOf(hit: SearchHit): RowKey? = RemoteId.parse(hit.id)?.let { RowKey(it.high, it.low) }?.takeIf { it.high != 0L && it.high != STAND_IN }

    private fun flagsOf(hit: SearchHit): Int =
      TileFlags.ON_SERVER or (if (hit.isVideo) TileFlags.VIDEO else 0) or (if (hit.isFavorite) TileFlags.FAVORITE else 0) or (if (hit.livePhoto != null) TileFlags.MOTION else 0)

    /** Height over width from width over height. */
    private fun shapeOf(ratio: Float): Short = if (ratio > 0f) IndexSnapshot.Shape.encode((ratio * SHAPE_SIDE).toLong(), SHAPE_SIDE) else 0

    private const val SHAPE_SIDE = 10_000L

    /** What a tile and the viewer need, as far as the answer says. */
    fun details(hit: SearchHit): AssetDetails? {
      val id = RemoteId.parse(hit.id) ?: return null
      val ref = AssetRef(RowKey(id.high, id.low), id)
      return AssetDetails(
        ref = ref, owner = hit.owner?.let(RemoteId::parse), kind = if (hit.isVideo) AssetKind.Video else AssetKind.Image, name = hit.name.orEmpty(),
        createdAt = hit.takenAt ?: hit.localTime ?: 0, localDateTime = hit.localTime, width = null, height = null, durationMs = hit.durationMs,
        isFavorite = hit.isFavorite, isEdited = false, motionVideo = hit.livePhoto?.let(RemoteId::parse), isMotion = hit.livePhoto != null,
        isAnimated = false, visibility = when (hit.visibility) {
          "archive" -> AssetVisibility.Archive
          "timeline" -> AssetVisibility.Timeline
          else -> null
        },
        deletedAt = null, uploadedAt = hit.uploadedAt, stack = null, library = null, thumbHash = hit.thumbHash, deviceVersion = null, orientation = 0,
      )
    }
  }
}
