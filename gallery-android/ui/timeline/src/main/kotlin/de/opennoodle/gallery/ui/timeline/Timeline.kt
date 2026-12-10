package de.opennoodle.gallery.ui.timeline

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import de.opennoodle.gallery.core.api.GridPlace
import de.opennoodle.gallery.core.api.TimelineOrder
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TimelineAnchor
import de.opennoodle.gallery.core.api.anchorAt
import de.opennoodle.gallery.core.api.positionOf
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.timeline.overview.AllPhotos
import de.opennoodle.gallery.ui.timeline.overview.CardsFrameHook
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * What a benchmark host wraps around each frame a grid draws, and the cards of Years and Months, below it: the app's own pages, unchanged,
 * counted as drawn. Null in the app, where nobody counts.
 */
val LocalFrameHooks = staticCompositionLocalOf<FrameHooks?> { null }

/** See [LocalFrameHooks]. */
class FrameHooks(val grid: FrameHook, val cards: CardsFrameHook)

/** Where a page's grid tells where it stands; what it returns lets go of it. Null: nobody asks. */
val LocalGridPlace = compositionLocalOf<((GridPlace) -> AutoCloseable)?> { null }

/** What lies over a grid. [head] is room for the page's header, below [topInset]; [foot] for the bar, above [bottomInset]. */
data class GridRoom(val topInset: Dp = 0.dp, val bottomInset: Dp = 0.dp, val head: Dp = 0.dp, val foot: Dp = 0.dp)

/**
 * A grid's place, kept when the window turns, the page is left for a while or the process is killed: the density and the photo
 * that was read, not a scroll position.
 */
@Stable
class TimelineState internal constructor(level: Int?, private var anchor: TimelineAnchor?, internal var wasSeen: Boolean) : AllPhotos {
  constructor() : this(null, null, false)

  internal var view: TimelineView? = null
    private set

  /** The density at rest; null until somebody says which. */
  var level by mutableStateOf(level)
    internal set

  /** Positions on screen, -1 before there are any. */
  var first by mutableIntStateOf(-1)
    internal set
  var last by mutableIntStateOf(-1)
    internal set

  /** Where what is above the photos ends, in pixels. Read it where it is drawn. */
  var edge by mutableFloatStateOf(0f)
    internal set

  /** For the header. The grid is scrolled to within 24 dp of its top, as on iOS, or nothing is there yet. */
  var isAtTop by mutableStateOf(true)
    internal set

  /** For the header. Photos are scrolled under its title (more than a pixel): it stands on them, see-through where asked. */
  var photosUnderTitle by mutableStateOf(false)
    internal set

  /** For the header. The density at rest has dates on the photos, month or year chips (`settled >= PAGED`): the title says none. */
  val datesOnPhotos: Boolean get() = (level ?: Levels.START) >= Levels.PAGED

  /** Where photos are, for what flies out of them. */
  val places: PhotoPlaces? get() = view

  val canZoomIn: Boolean get() = (level ?: Levels.START) > 0
  val canZoomOut: Boolean get() = (level ?: Levels.START) < Levels.last

  fun zoomIn() = view?.zoomIn() ?: Unit
  fun zoomOut() = view?.zoomOut() ?: Unit
  /** Without motion: the user chose it elsewhere. */
  fun snapTo(level: Int) {
    this.level = level
    view?.snapTo(level)
  }

  fun zoomTo(level: Int) = view?.zoomTo(level) ?: Unit
  /** What tiles say changed. */
  fun redraw() = view?.invalidate() ?: Unit
  fun scrollToTop() = view?.scrollToTop() ?: Unit
  fun jumpTo(row: RowKey): Boolean {
    val grid = view ?: return false
    val position = grid.model.snapshot?.positionOf(row) ?: -1
    if (position >= 0) grid.jumpTo(position)
    return position >= 0
  }

  override fun position(): TimelineAnchor? {
    val grid = view?.model?.takeIf { it.hasPhotos } ?: return anchor
    return grid.snapshot!!.anchorAt(grid.topPosition(), 0)
  }

  override fun show(row: RowKey, day: Int) {
    val to = TimelineAnchor(row, day, GridModel.UNDER_HEADER)
    val grid = view
    val position = grid?.model?.takeIf { it.hasPhotos }?.snapshot?.positionOf(to) ?: -1
    if (position >= 0) grid!!.jumpTo(position) else if (grid?.land(to) != true) wanted = to
  }

  /** Where it goes once there are photos. */
  private var wanted: TimelineAnchor? = null

  internal val isWanted get() = wanted != null

  /** Puts [row] at the top once the next list is shown, not in this one: a search shown in the grid's place, or ended. */
  fun showNext(row: RowKey, day: Int) = showNext(TimelineAnchor(row, day, GridModel.UNDER_HEADER))

  /** Puts [anchor]'s photo where it stood, its offset kept, once the next list is shown. */
  fun showNext(anchor: TimelineAnchor) {
    wanted = anchor
  }

  /** Where the grid stands to the pixel, to be put back there by [showNext]: at the very top, its first photo under the header. */
  fun standing(): TimelineAnchor? {
    val grid = view?.model?.takeIf { it.hasPhotos } ?: return anchor
    return grid.anchor() ?: grid.snapshot!!.anchorAt(0, GridModel.UNDER_HEADER)
  }

  /** Goes where it was asked to while another list was shown, now that its photos are there. */
  internal fun landWanted() {
    val to = wanted ?: return
    if (view?.stand(to) == true) wanted = null
  }

  internal fun attach(view: TimelineView) {
    anchor = anchorNow()
    this.view = view
  }

  internal fun detach(view: TimelineView) {
    if (this.view !== view) return
    anchor = anchorNow()
    this.view = null
  }

  internal fun takeAnchor(): TimelineAnchor? = (wanted ?: anchor).also {
    wanted = null
    anchor = null
  }

  private fun anchorNow(): TimelineAnchor? = view?.anchor ?: anchor

  internal fun save(): LongArray {
    val at = wanted ?: anchorNow()
    return longArrayOf(level?.toLong() ?: -1, if (wasSeen) 1 else 0, if (at == null) 0 else 1, at?.row?.high ?: 0, at?.row?.low ?: 0, at?.day?.toLong() ?: 0, at?.offset?.toLong() ?: 0)
  }

  internal companion object {
    val saver = Saver<TimelineState, LongArray>(
      save = { it.save() },
      restore = {
        TimelineState(
          it[0].toInt().takeIf { level -> level in 0..Levels.last },
          if (it[2] == 1L) TimelineAnchor(RowKey(it[3], it[4]), it[5].toInt(), it[6].toInt()) else null, it[1] == 1L,
        )
      },
    )
  }
}

@Composable
fun rememberTimelineState(): TimelineState = rememberSaveable(saver = TimelineState.saver) { TimelineState() }

/** What a page wants to know of its grid, and how its photos look. */
@Stable
class TimelineOptions(
  val level: Int = Levels.START,
  val style: GridStyle = GridStyle(),
  val rules: MarkRules = MarkRules(),
  val smoothScrubbing: Boolean = false,
  /** The list is ordered by day. */
  val hasScrubber: Boolean = true,
  val isSelectable: Boolean = true,
)

/**
 * The photos of [snapshot]; a skeleton while it is null. Another [list] starts at the top, the same one moves to where its photos
 * are now. [lane] is pinned above the first photo.
 */
@Composable
fun Timeline(
  state: TimelineState,
  snapshot: IndexSnapshot?,
  pictures: GridPictures,
  list: Any,
  modifier: Modifier = Modifier,
  room: GridRoom = GridRoom(),
  options: TimelineOptions = TimelineOptions(),
  facts: FactsLoader? = null,
  selection: GridSelection = GridSelection.None,
  selectionVersion: Long = selection.version,
  uploads: TileUploads = TileUploads.Nothing,
  uploadsVersion: Any? = null,
  listener: GridListener = NoListener,
  hold: Boolean = false,
  frameHook: FrameHook? = LocalFrameHooks.current?.grid,
  /** Scrolled, the photos show blurred and darkened under the title, which then stands in white on them. */
  seeThroughTop: Boolean = false,
  lane: (@Composable () -> Unit)? = null,
) {
  val colors = MaterialTheme.colorScheme
  val gridColors = GridColors(colors.onSurface.toArgb(), colors.surface.toArgb(), colors.primary.toArgb(), colors.onPrimary.toArgb(), colors.surfaceContainerHigh.toArgb(), colors.surfaceContainerHigh.toArgb(), colors.onSurfaceVariant.toArgb())
  val density = LocalDensity.current
  val policy = LocalMotionPolicy.current
  val haptics = LocalHaptics.current
  val strings = LocalStrings.current
  val words = remember(strings) { AppGridWords(strings) }
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val parent = rememberCompositionContext()
  var laneHeight by remember { mutableIntStateOf(0) }
  val shown = remember { Shown() }
  var host by remember { mutableStateOf<TimelineHost?>(null) }

  // Text in the grid has the size it was made with.
  key(density.fontScale) {
    AndroidView(
      factory = { context ->
        TimelineHost(context, density.fontScale).also { made ->
          host = made
          shown.snapshot = null
          shown.styled = false
          shown.list = null
          made.grid.snapTo(state.level ?: options.level)
          state.level = made.grid.model.settled
          state.attach(made.grid)
        }
      },
      modifier = modifier.clipToBounds(),
      onRelease = { made ->
        state.detach(made.grid)
        made.grid.pictures = null
      },
      update = { made ->
        val grid = made.grid
        grid.isRtl = rtl
        made.onLaneHeight = { laneHeight = it }
        made.onEdge = { state.edge = it }
        grid.listener = Relay(listener, state, made)
        grid.frameHook = frameHook
        grid.play = haptics::play
        grid.policy = policy
        grid.colors = gridColors
        if (grid.words !== words) grid.words = words
        grid.pictures = pictures
        grid.facts = facts
        grid.selection = selection
        grid.uploads = uploads
        grid.rules = options.rules
        grid.isSelectable = options.isSelectable
        grid.isSmoothScrubbing = options.smoothScrubbing
        // Ranked photos have a scrubber too, which says where in them it is (search spec 21d).
        grid.hasScrubber = options.hasScrubber
        grid.hold = hold
        grid.seeThroughTop = seeThroughTop
        with(density) { grid.setRoom(room.topInset.toPx(), room.bottomInset.toPx(), room.head.toPx(), room.foot.toPx(), laneHeight.toFloat()) }
        // Turned on where days have no headings (months and years are chips), they take the grid to the nearest level that has
        // them, so that the switch shows what it did (owner, 2026-12-06).
        val headingsCame = shown.styled && options.style.dayHeadings && !grid.model.style.dayHeadings
        grid.setStyle(options.style)
        shown.styled = true
        if (headingsCame && grid.model.settled >= Levels.PAGED) {
          if (grid.model.hasPhotos) grid.zoomTo(Levels.START)
          else {
            grid.snapTo(Levels.START)
            state.level = Levels.START
          }
        }
        made.setLane(parent, lane)
        if (shown.list != list || shown.snapshot !== snapshot) {
          val afresh = shown.list != null && shown.list != list
          val isFirst = snapshot != null && snapshot.size > 0 && !state.wasSeen
          // A place asked for while another list was shown (a search began or ended, search spec 4.1): the new list is laid out
          // there at once, not swapped in where the last one stood and moved on the next frame, which would draw, and ask pictures
          // for, photos nobody is going to see.
          val going = snapshot != null && snapshot.size > 0 && !afresh && state.isWanted && grid.model.snapshot.let { it != null && it.size > 0 }
          grid.submit(snapshot, if (afresh || snapshot == null || snapshot.size == 0) null else state.takeAnchor(), afresh || going, wave = isFirst, fit = isFirst)
          if (snapshot != null) shown.list = list
          shown.snapshot = snapshot
          if (isFirst) state.wasSeen = true
          // A search ended or answered anew (search spec 4.1): the place asked for, in the photos now shown.
          if (!afresh) state.landWanted()
        }
      },
    )
  }
  // The page's grid, for a search shown in its place to put it back where it stood (search spec 4.1).
  val sink = LocalGridPlace.current
  if (sink != null) DisposableEffect(state, sink) {
    val held = sink(
      object : GridPlace {
        override fun position() = state.standing()
        override fun show(anchor: TimelineAnchor) = state.showNext(anchor)
      },
    )
    onDispose { held.close() }
  }
  LaunchedEffect(host, selectionVersion) { host?.grid?.selectionMoved() }
  LaunchedEffect(host, uploadsVersion) { host?.grid?.invalidate() }
}

private val NoListener = object : GridListener {}

private class Shown {
  var list: Any? = null
  var snapshot: IndexSnapshot? = null

  /** The page's style has been given to the grid once: a change after it is the user's. */
  var styled = false
}

/** Keeps [state] and passes on. */
private class Relay(private val to: GridListener, private val state: TimelineState, private val host: TimelineHost) : GridListener by to {
  override fun onRange(first: Int, last: Int) {
    state.first = first
    state.last = last
    to.onRange(first, last)
  }

  override fun onLevel(level: Int) {
    state.level = level
    OpeningLevel.settled(level)
    to.onLevel(level)
  }

  override fun onOpenedAt(level: Int) {
    state.level = level
    to.onOpenedAt(level)
  }

  override fun onEdge(edge: Float) {
    host.moveEdge(edge)
    to.onEdge(edge)
  }

  override fun onTop(isAtTop: Boolean, isUnder: Boolean) {
    state.isAtTop = isAtTop
    state.photosUnderTitle = isUnder
    to.onTop(isAtTop, isUnder)
  }
}

/**
 * The time on screen, for a header. It changes at most about once a second, and only once the list has held still or been
 * scrolled for long.
 */
@Composable
fun rememberTimeOnScreen(state: TimelineState, snapshot: IndexSnapshot?, dayHeadings: Boolean): TimeOnScreen? =
  rememberPacedTime(state, snapshot?.takeIf { it.order != TimelineOrder.Ranked }, dayHeadings) { first, last, level, words ->
    // Where days have headings, those say the day.
    val period = if (dayHeadings && level < Levels.PAGED) Period.Month else Levels.period(level)
    TimeOnScreen.of(first, last, period, words)
  }

/**
 * What [dates] says of the days of the first and last photo on screen, at the density at rest, paced as [rememberTimeOnScreen] is:
 * not faster than it can be read. [dates] is read again when [dayHeadings] or the list changes.
 */
@Composable
fun rememberPacedTime(
  state: TimelineState,
  snapshot: IndexSnapshot?,
  dayHeadings: Boolean,
  dates: (firstDay: Int, lastDay: Int, level: Int, words: DateWords) -> TimeOnScreen,
): TimeOnScreen? {
  val strings = LocalStrings.current
  val words = remember(strings) { AndroidDateWords(strings.locale.locale) }
  var told by remember(words) { mutableStateOf<TimeOnScreen?>(null) }
  val of by rememberUpdatedState(dates)
  LaunchedEffect(state, snapshot, words, dayHeadings) {
    val list = snapshot?.takeIf { it.size > 0 }
    if (list == null) {
      told = null
      return@LaunchedEffect
    }
    val pace = TitlePace()
    val begun = System.nanoTime()
    fun now() = (System.nanoTime() - begun) / 1_000_000
    snapshotFlow { Triple(state.first, state.last, state.level) }.collectLatest { (first, last, level) ->
      if (first !in 0 until list.size || last !in 0 until list.size) return@collectLatest
      val next = of(list.days[first], list.days[last], level ?: Levels.START, words)
      val value = next.hashCode().toLong()
      if (told == null || told == next) pace.show(value, now() - SHOWN_LONG_AGO)
      while (true) {
        val wait = pace.due(value, now())
        if (wait < 0) break
        if (wait == 0L) {
          pace.show(value, now())
          told = next
          break
        }
        delay(wait)
      }
      if (told == null) told = next
    }
  }
  return told
}

private const val SHOWN_LONG_AGO = 10_000L
