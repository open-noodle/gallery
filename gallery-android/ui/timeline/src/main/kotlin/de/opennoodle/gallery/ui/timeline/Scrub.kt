package de.opennoodle.gallery.ui.timeline

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TimelineOrder
import de.opennoodle.gallery.ui.timeline.overview.Shades
import de.opennoodle.gallery.ui.timeline.scrub.ScrubMark
import de.opennoodle.gallery.ui.timeline.scrub.ScrubYear
import de.opennoodle.gallery.ui.timeline.scrub.Scrubbed
import java.time.LocalDate
import kotlin.math.max

/**
 * The scrubber's arithmetic: where in the library a place on the track is. Places are fractions of the whole height, 0 to 1.
 */
class ScrubTrack(private val layout: GridLayout, private val snapshot: IndexSnapshot, private val maxScroll: Double) {
  /** The first photos of the months, for the steps of the scrubber. */
  private val months = if (layout.period == Period.Month) (if (layout.isFlow) layout.marks else layout.starts) else periodStarts(snapshot, Period.Month)

  /** Below this many months there is nothing to snap to (`kMinMonthsToEnableScrubberSnap`). */
  val snaps: Boolean get() = months.size >= MIN_MONTHS

  /** The scroll position of the month whose start is nearest to [fraction], just under the header of [readFrom] pixels. */
  fun snapped(fraction: Float, readFrom: Float): Double {
    val want = fraction * maxScroll
    var low = 0
    var high = months.size - 1
    while (low < high) {
      val middle = (low + high) / 2
      if (place(months[middle], readFrom) < want) low = middle + 1 else high = middle
    }
    if (low > 0 && want - place(months[low - 1], readFrom) < place(months[low], readFrom) - want) low--
    return if (low == 0) 0.0 else place(months[low], readFrom).coerceIn(0.0, maxScroll)
  }

  private fun place(position: Int, readFrom: Float) = layout.top(position) - layout.header - readFrom

  /** The scroll position one month before or after [scroll], for keys and screen readers. */
  fun month(scroll: Double, readFrom: Float, steps: Int): Double {
    // The last photo of the row: of months that start in it, the one the rows below belong to.
    var k = months.binarySearch(layout.at(if (layout.rtl) 0f else layout.width - 1f, scroll + readFrom + layout.header + 1, false))
    if (k < 0) k = max(0, -k - 2)
    val to = (k + steps).coerceIn(0, months.size - 1)
    return if (to == 0) 0.0 else place(months[to], readFrom).coerceIn(0.0, maxScroll)
  }

  /** First photo of each year and its place, the years in order. */
  fun years(): List<Pair<Int, Float>> {
    val out = ArrayList<Pair<Int, Float>>()
    for (start in months) {
      val year = LocalDate.ofEpochDay(snapshot.days[start].toLong()).year
      if (out.lastOrNull()?.first != year) out += year to ((layout.top(start) - layout.header - layout.first) / max(1.0, maxScroll)).toFloat().coerceIn(0f, 1f)
    }
    return out
  }

  /**
   * The strongest color of each of [count] parts. The parts are of the scroll range, as the places of the [years] are: the photos
   * at a place of the track are those read when the handle is there. The last part runs to the end.
   */
  fun ribbon(count: Int, strength: (Int) -> Float): IntArray = IntArray(count) { k ->
    val range = max(1.0, maxScroll)
    val from = layout.at(0f, layout.first + range * k / count, false)
    val to = layout.at(layout.width.toFloat(), if (k == count - 1) layout.height else layout.first + range * (k + 1) / count, false)
    var best = 0
    var score = -1f
    for (i in from..max(from, to) step max(1, (to - from) / 24)) {
      val color = snapshot.colors[i]
      if (color == 0) continue
      val s = strength(color)
      if (s > score) {
        score = s
        best = color
      }
    }
    best
  }

  private companion object {
    const val MIN_MONTHS = 12
  }
}

/** The grid as something to scrub. */
internal class GridScrubbed(private val model: GridModel, private val words: () -> GridWords?, private val scrollTo: (Double) -> Unit) : Scrubbed {
  /** Photos ranked by relevance (search spec 21d): no dates, so the scrubber says where in them it is, "38 of 412", and moves smoothly. */
  private val isRanked: Boolean get() = model.snapshot?.order == TimelineOrder.Ranked

  /** Photos are ordered by the day they were taken. */
  var isOffered = true

  /** Anywhere, instead of from month to month. */
  var isSmooth = false

  private var track: ScrubTrack? = null
  private var trackOf: IndexSnapshot? = null
  private var trackIn: GridLayout? = null
  private var said: ScrubMark? = null

  private fun track(): ScrubTrack? {
    val snapshot = model.snapshot ?: return null
    val layout = model.layout()
    track?.let { if (trackOf === snapshot && trackIn === layout) return it }
    trackOf = snapshot
    trackIn = layout
    return ScrubTrack(layout, snapshot, model.maxScroll()).also { track = it }
  }

  /** Words, the layout or the list are others. */
  fun forget() {
    track = null
    said = null
  }

  override val isScrubbable get() = isOffered && model.hasPhotos && model.maxScroll() >= model.metrics.height * 2
  override val isFree get() = !model.isZooming
  override val fraction: Float get() = model.maxScroll().let { if (it > 0) (model.scroll / it).toFloat().coerceIn(0f, 1f) else 0f }

  override val mark: ScrubMark?
    get() {
      val snapshot = model.snapshot?.takeIf { it.size > 0 } ?: return null
      val words = words() ?: return null
      if (isRanked) {
        val at = model.topPosition().coerceIn(0, snapshot.size - 1)
        said?.let { if (it.key == -1 - at) return it }
        return ScrubMark(-1 - at, 0, words.position(at + 1, snapshot.size)).also { said = it }
      }
      val day = snapshot.days[model.monthPosition().coerceIn(0, snapshot.size - 1)]
      val month = periodOf(day, Period.Month)
      said?.let { if (it.key == month) return it }
      val date = LocalDate.ofEpochDay(day.toLong())
      return ScrubMark(month, Math.floorDiv(month, 12), words.month(date), words.year(date)).also { said = it }
    }

  override fun scrubTo(fraction: Float) {
    val track = track() ?: return
    scrollTo(if (isSmooth || isRanked || !track.snaps) fraction * model.maxScroll() else track.snapped(fraction, model.metrics.readFrom))
  }

  override fun step(by: Int) {
    if (isRanked) return scrollTo((model.scroll + by * model.maxScroll() * RANKED_STEP).coerceIn(0.0, model.maxScroll()))
    scrollTo((track() ?: return).month(model.scroll, model.metrics.readFrom, by))
  }

  override fun ribbon(parts: Int): IntArray = track()?.ribbon(parts, Shades::strength)?.also {
    for (k in it.indices) if (it[k] != 0) it[k] = Shades.ribbon(it[k])
  } ?: IntArray(parts)

  override fun years(): List<ScrubYear> = if (isRanked) emptyList() else
    words()?.let { words -> track()?.years()?.map { (year, at) -> ScrubYear(words.year(LocalDate.of(year, 1, 1)), at) } }.orEmpty()
}

/** A step of a ranked list, for keys and screen readers: a twentieth of it. */
private const val RANKED_STEP = .05
