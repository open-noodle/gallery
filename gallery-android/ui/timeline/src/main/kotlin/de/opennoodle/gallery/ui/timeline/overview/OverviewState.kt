package de.opennoodle.gallery.ui.timeline.overview

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TimelineAnchor
import de.opennoodle.gallery.core.api.anchorAt
import de.opennoodle.gallery.core.api.positionOf
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.shell.GroupingControl

/**
 * What D6 leaves open, as the prototype has it now. Not settings: the owner decides and they go.
 *
 * @property pinchInForMore fingers that close in make more cards in a row, as they make more photos in All
 * @property backSteps back goes from Years to Months to All before it leaves
 * @property yearColumns at most so many years beside each other, where there is room (a tablet lying down)
 * @property daysPanel a month too wide for its photos shows its days
 */
data class OverviewFlags(val pinchInForMore: Boolean = true, val backSteps: Boolean = false, val yearColumns: Int = 3, val daysPanel: Boolean = true)

/** All, as far as Years and Months need to know it. The grid's own state behind it. */
interface AllPhotos {
  /** The photo at the top, below the header. Null before there is one. */
  fun position(): TimelineAnchor?

  /** Puts a photo at the top, without motion; [day] finds the place when it is gone. */
  fun show(row: RowKey, day: Int)
}

/**
 * Years, Months or All, and the photo that is read, which the three share. It is a photo and not a scroll position, so it survives
 * another list, another window and the end of the process.
 *
 * Only the user moves it. A switch to another view takes it along, and coming back without having moved finds everything as it was:
 * All does not jump to the start of the month it was in.
 */
@Stable
class OverviewState internal constructor(
  grouping: Grouping, shared: TimelineAnchor?, private var hasNews: Boolean, years: Int, months: Int,
  internal var yearsPlace: CardAnchor?, internal var monthsPlace: CardAnchor?,
) : GroupingControl {
  constructor() : this(Grouping.All, null, false, 0, 0, null, null)

  override var current by mutableStateOf(grouping)
    private set

  /** Cards in a row, 0: as many as fit the window. */
  var yearColumns by mutableIntStateOf(years)
    internal set
  var monthColumns by mutableIntStateOf(months)
    internal set

  /**
   * How far Years and Months have scrolled from their top, in pixels: for what lies above them and goes with them, such as a cover.
   * Told by whatever draws them.
   */
  var yearsOffset by mutableFloatStateOf(0f)
  var monthsOffset by mutableFloatStateOf(0f)

  /** How far [grouping] has scrolled from its top; All's is the grid's, which knows it. */
  fun offsetOf(grouping: Grouping): Float = when (grouping) {
    Grouping.Years -> yearsOffset
    Grouping.Months -> monthsOffset
    Grouping.All -> 0f
  }

  /** The month and the year that are read, for a header: a position in the snapshot's months, -1 unknown. */
  var month by mutableIntStateOf(NONE)
    internal set

  internal var shared: TimelineAnchor? = shared
    private set

  /** Where the next view grows from, in the pixels of the layers. Unspecified: the middle. */
  internal var focus by mutableStateOf(Offset.Unspecified)

  /** 0 Years, 1 Months, 2 All, and anything between on the way. */
  internal val depth = Animatable(grouping.ordinal.toFloat())

  /** Between Years and All with nothing in between: Months would be a flash of where it was last, without its photos. */
  internal var isDirect by mutableStateOf(false)
    private set

  /** Where a view lies in [depth]. */
  internal fun depthOf(grouping: Grouping): Float = if (isDirect && grouping == Grouping.All) Grouping.Months.ordinal.toFloat() else grouping.ordinal.toFloat()

  /** Before [depth] goes to [to]. Interrupted on the way it stays on it, unless Months is wanted now. Returns its speed. */
  internal suspend fun set(to: Grouping): Float {
    var speed = depth.velocity
    val from = depth.value
    val isAcross = !isDirect && (to == Grouping.Years && from == Grouping.All.ordinal.toFloat() || to == Grouping.All && from == Grouping.Years.ordinal.toFloat())
    if (isAcross) {
      isDirect = true
      depth.snapTo(from / 2)
    } else if (isDirect && to == Grouping.Months) {
      isDirect = false
      depth.snapTo(from * 2)
      speed *= 2
    }
    return speed
  }

  /** [depth] is where it was to go. */
  internal suspend fun arrived() {
    if (!isDirect) return
    isDirect = false
    depth.snapTo(current.ordinal.toFloat())
  }

  internal var all: AllPhotos? = null
  internal var years: CardsView? = null
  internal var months: CardsView? = null
  private var snapshot: IndexSnapshot? = null

  /** Where [shared] is in [snapshot]. */
  private var sharedPosition = -1

  override fun choose(grouping: Grouping) = go(grouping, Offset.Unspecified)

  private fun go(to: Grouping, from: Offset) {
    if (to == current) return
    if (current == Grouping.All) take(all?.position())
    focus = from
    current = to
    arrive(to)
  }

  /** A card of Years opens Months, one of Months opens All, both there. Nothing is left out. */
  internal fun open(position: Int, at: Offset) {
    val list = snapshot ?: return
    if (position !in 0 until list.size || current == Grouping.All) return
    // A bar or a day says more than the card: its photo is the one.
    if (position != sharedPosition) take(list.anchorAt(position, 0), news = true)
    go(if (current == Grouping.Years) Grouping.Months else Grouping.All, at)
  }

  /** The user is at another card. A finer place that lies in it already is kept. */
  internal fun moved(span: Span) {
    val list = snapshot ?: return
    tell(span.start)
    if (sharedPosition in span || span.start >= list.size) return
    take(list.anchorAt(span.start, 0), news = true)
  }

  private fun take(anchor: TimelineAnchor?, news: Boolean = false) {
    if (anchor == null) return
    if (anchor.row != shared?.row) sharedPosition = snapshot?.positionOf(anchor) ?: -1
    shared = anchor
    hasNews = news
    tell(sharedPosition)
  }

  private fun tell(position: Int) {
    if (position >= 0) month = position
  }

  private fun arrive(at: Grouping) {
    val to = shared
    when (at) {
      Grouping.All -> if (hasNews && to != null) {
        all?.show(to.row, to.day)
        hasNews = false
      }
      Grouping.Months -> months?.let(::arrive)
      Grouping.Years -> years?.let(::arrive)
    }
  }

  private fun arrive(view: CardsView) {
    if (sharedPosition >= 0 && !view.isAt(sharedPosition)) view.showPhoto(sharedPosition)
  }

  /** The list as it is now. What is read stays the same photo, or the one that stands for it, or what came into its place. */
  internal fun submit(list: IndexSnapshot?) {
    if (list === snapshot) return
    val before = snapshot
    snapshot = list
    val anchor = shared
    if (list == null || anchor == null || list.size == 0) {
      sharedPosition = -1
      return
    }
    sharedPosition = list.positionOf(anchor, before)
    if (sharedPosition >= 0) {
      shared = list.anchorAt(sharedPosition, anchor.offset)
      tell(sharedPosition)
    }
  }

  /** Another list, such as another library view: it starts at the top. */
  internal fun startOver() {
    shared = null
    sharedPosition = -1
    hasNews = false
    yearsPlace = null
    monthsPlace = null
    month = NONE
  }

  /** The grid comes, with the place it kept; a place the user went to meanwhile comes first. */
  internal fun attach(all: AllPhotos?) {
    this.all = all
    if (all != null && current == Grouping.All) arrive(Grouping.All)
  }

  internal fun positionIn(list: IndexSnapshot?): Int = if (list != null && list === snapshot) sharedPosition else -1

  /** One view up, for who wants back to do that. False in All. */
  fun stepBack() {
    when (current) {
      Grouping.Years -> choose(Grouping.Months)
      Grouping.Months -> choose(Grouping.All)
      Grouping.All -> Unit
    }
  }

  fun scrollToTop() {
    cards?.scrollToTop()
  }

  /** More or fewer cards in a row, without two fingers. */
  fun canStepColumns(by: Int): Boolean = cards?.let { it.columns + by in 1..it.mostColumns } == true

  fun stepColumns(by: Int) {
    cards?.stepColumns(by)
  }

  /** The list of cards that is shown, for a benchmark. Null in All. */
  val cards: CardsView?
    get() = when (current) {
      Grouping.Years -> years
      Grouping.Months -> months
      Grouping.All -> null
    }

  internal companion object {
    const val NONE = -1

    val saver = Saver<OverviewState, ArrayList<Any?>>(
      save = { state ->
        // All knows where it is better than what was taken from it last.
        val years = state.years?.place ?: state.yearsPlace
        val months = state.months?.place ?: state.monthsPlace
        val at = if (state.current == Grouping.All) null else state.shared
        arrayListOf(
          state.current.ordinal, state.hasNews, state.yearColumns, state.monthColumns,
          at?.row?.high, at?.row?.low, at?.day, at?.offset,
          years?.key, years?.offset, months?.key, months?.offset,
        )
      },
      restore = { saved ->
        val grouping = Grouping.entries[saved[0] as Int]
        val high = saved[4] as Long?
        val yearsKey = saved[8] as Int?
        val monthsKey = saved[10] as Int?
        OverviewState(
          grouping,
          if (high == null) null else TimelineAnchor(RowKey(high, saved[5] as Long), saved[6] as Int, saved[7] as Int),
          saved[1] as Boolean, saved[2] as Int, saved[3] as Int,
          if (yearsKey == null) null else CardAnchor(yearsKey, saved[9] as Float),
          if (monthsKey == null) null else CardAnchor(monthsKey, saved[11] as Float),
        )
      },
    )
  }
}

@Composable
fun rememberOverviewState(): OverviewState = rememberSaveable(saver = OverviewState.saver) { OverviewState() }
