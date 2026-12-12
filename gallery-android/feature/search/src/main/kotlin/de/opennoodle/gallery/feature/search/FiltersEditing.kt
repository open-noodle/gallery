package de.opennoodle.gallery.feature.search

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.rest.search.Autoscroll
import de.opennoodle.gallery.core.rest.search.GapChooser
import de.opennoodle.gallery.core.rest.search.GridGeometry
import de.opennoodle.gallery.core.rest.search.GridPoint
import de.opennoodle.gallery.core.rest.search.PackedWidget
import de.opennoodle.gallery.core.rest.search.SearchLayout
import de.opennoodle.gallery.core.rest.search.SearchWidgetId
import de.opennoodle.gallery.core.rest.search.WidgetEntry
import de.opennoodle.gallery.core.rest.search.WidgetSize
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.GroupHeading
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlin.math.hypot

// The Filters page's edit mode (search spec 4.3, 5.3, 6.1, A1, A2, A7; iOS `FiltersEditing.swift`): what a finger does to a widget,
// a handle or a quick filter, every frame while it holds one. The rules are `SearchLayout`'s; this follows the finger, scrolls, and
// tells the [LayoutEditor] the result once the finger lets go.

/** 6.1's numbers, in dp and ms. */
internal object EditNumbers {
  /** Lifting inside edit mode: a hold of 150 ms that moves less than 10 dp. */
  const val HOLD_MS = 150L
  val SLOP = 10.dp
  /** The gap moves once a new place is 16 dp nearer and has stayed nearest for 100 ms. */
  val GAP_LEAD = 16.dp
  const val GAP_DELAY_MS = 100.0
  /** Autoscroll: min(600, depth × 10) dp/s within 60 dp of an edge. */
  val EDGE_ZONE = 60.dp
  val EDGE_SPEED = 600.dp
  /** A handle near the grid's right edge, moved half a column, asks for every column. */
  val RIGHT_EDGE = 24.dp
  const val SIZE_BIAS = .45
  /** The lifted copy (A2). */
  const val LIFT = 1.05f
  val LIFT_SHADOW = 8.dp
  /** Every widget in edit mode, drawn at 97 % with its frame (A1). */
  const val INSET = .97f
}

/** What a finger is doing in edit mode, and where the page stands for it, in the window's pixels. */
@Stable
internal class EditGestures(private val density: Density, private val haptics: Haptics) {
  /** A widget held up and carried: its copy follows the finger; its place is the gap. */
  class Lift(
    val id: SearchWidgetId,
    /** Its size, and where the finger took it, from its top start. */
    val width: Float,
    val height: Float,
    val grab: Offset,
    val finger: Offset,
    /** The widgets with this one where the gap is: what the page shows, and what a drop keeps. */
    val order: List<WidgetEntry>,
    val gap: GapChooser,
    /** Where the copy flies to after the finger let go; null while it is held. */
    val landing: Offset? = null,
  ) {
    fun with(finger: Offset = this.finger, order: List<WidgetEntry> = this.order, landing: Offset? = this.landing) =
      Lift(id, width, height, grab, finger, order, gap, landing)
  }

  /** A handle dragged: the size follows the finger, measured from where the touch began. */
  class Resize(val id: SearchWidgetId, val start: WidgetSize, val size: WidgetSize, val from: Offset, val fromGridY: Float, val finger: Offset, val moved: Boolean)

  var lift by mutableStateOf<Lift?>(null)
    private set
  var resize by mutableStateOf<Resize?>(null)
    private set

  /** The grid and the page, as laid out now (live). */
  var grid: LayoutCoordinates? = null
  var scroll: ScrollState? = null
  /** The scroll area, in the window. */
  var viewport: Rect = Rect.Zero
  var columns = 4
  var cell = 64.dp
  /** The empty room the grid leaves around its widgets, for the badges. */
  var inset = 0.dp
  /** What the page does with the outcome. */
  var dropped: (List<WidgetEntry>) -> Unit = {}
  var resized: (SearchWidgetId, WidgetSize) -> Unit = { _, _ -> }
  var stepped: (SearchWidgetId) -> Unit = {}

  val isBusy: Boolean get() = lift != null || resize != null

  private fun px(dp: Dp) = with(density) { dp.toPx() }

  val geometry: GridGeometry
    get() = GridGeometry(((grid?.size?.width ?: 0) - 2 * px(inset)).toDouble(), columns, px(cell).toDouble(), px(GAP).toDouble())

  /** The first cell's top start in the window. */
  val origin: Offset get() = grid?.takeIf { it.isAttached }?.localToRoot(Offset(px(inset), px(inset))) ?: Offset.Zero

  /** The widgets as the page draws them now: the lifted order, or the size a handle is at. */
  fun entries(base: List<WidgetEntry>): List<WidgetEntry> {
    lift?.let { return it.order }
    val r = resize ?: return base
    return base.map { if (it.id == r.id) WidgetEntry(it.id, r.size) else it }
  }

  /** The widget under a point of the grid's box, in its pixels. */
  fun widgetAt(entries: List<WidgetEntry>, point: Offset): SearchWidgetId? {
    val at = point - Offset(px(inset), px(inset))
    val g = geometry
    return SearchLayout.pack(entries, columns).firstOrNull { p ->
      val o = g.origin(p)
      val s = g.size(p)
      at.x >= o.x && at.x <= o.x + s.x && at.y >= o.y && at.y <= o.y + s.y
    }?.id
  }

  // ---- Lifting and moving

  fun began(entries: List<WidgetEntry>, id: SearchWidgetId, finger: Offset) {
    if (isBusy) return
    val at = entries.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
    val g = geometry
    val packed = SearchLayout.pack(entries, columns)[at]
    val o = g.origin(packed)
    val s = g.size(packed)
    val grid = origin
    haptics.play(Haptic.DragStart)
    lift = Lift(
      id, s.x.toFloat(), s.y.toFloat(), Offset(finger.x - grid.x - o.x.toFloat(), finger.y - grid.y - o.y.toFloat()), finger, entries,
      GapChooser(at, px(EditNumbers.GAP_LEAD).toDouble(), EditNumbers.GAP_DELAY_MS),
    )
  }

  fun moved(finger: Offset) {
    lift?.let { if (it.landing == null) lift = it.with(finger = finger) }
    resize?.let { handleMoved(finger) }
  }

  /** The finger let go: the copy flies into the gap ([land] once it is there), and the order the gap showed is kept. */
  fun drop() {
    val now = lift ?: return
    if (now.landing != null) return
    val at = now.order.indexOfFirst { it.id == now.id }
    val o = geometry.origin(SearchLayout.pack(now.order, columns)[at])
    haptics.play(Haptic.End)
    lift = now.with(landing = origin + Offset(o.x.toFloat(), o.y.toFloat()) + now.grab)
  }

  /** The copy is in its place. */
  fun land() {
    val now = lift ?: return
    lift = null
    dropped(now.order)
  }

  /** The system took the touch: the order from before the drag. */
  fun cancel() {
    lift = null
    resize = null
  }

  private fun updateGap(now: Double) {
    val l = lift ?: return
    if (l.landing != null) return
    val at = l.order.indexOfFirst { it.id == l.id }
    val grid = origin
    val cx = l.finger.x - grid.x - l.grab.x + l.width / 2
    val cy = l.finger.y - grid.y - l.grab.y + l.height / 2
    val distances = geometry.landedCentres(l.order, at).map { hypot(it.x - cx, it.y - cy) }
    if (!l.gap.update(distances, now)) return
    haptics.play(Haptic.FastTick)
    lift = l.with(order = SearchLayout.inserting(l.order, at, l.gap.index))
  }

  // ---- Resizing by the handle

  fun grabbed(id: SearchWidgetId, size: WidgetSize, finger: Offset) {
    if (isBusy) return
    resize = Resize(id, size, size, finger, finger.y - origin.y, finger, moved = false)
  }

  /** Once the finger has moved the slop it is a drag; until then a tap. */
  fun handleMoved(finger: Offset) {
    val r = resize ?: return
    val moved = r.moved || hypot(finger.x - r.from.x, finger.y - r.from.y) >= px(EditNumbers.SLOP)
    resize = Resize(r.id, r.start, r.size, r.from, r.fromGridY, finger, moved)
  }

  /** Letting go keeps the size; a touch that never moved steps to the next size. */
  fun released() {
    val r = resize ?: return
    resize = null
    if (!r.moved) {
      haptics.play(Haptic.FastTick)
      stepped(r.id)
    } else if (r.size != r.start) {
      resized(r.id, r.size)
    }
  }

  private fun updateSize() {
    val r = resize ?: return
    if (!r.moved) return
    val g = geometry
    val grid = origin
    val width = geometry.width.toFloat()
    val moved = GridPoint((r.finger.x - r.from.x).toDouble(), ((r.finger.y - grid.y) - r.fromGridY).toDouble())
    val size = r.id.descriptor.resized(
      r.start, r.size, moved, GridPoint(g.pitchX, g.pitchY), columns, nearRightEdge = r.finger.x >= grid.x + width - px(EditNumbers.RIGHT_EDGE),
      bias = EditNumbers.SIZE_BIAS, room = (viewport.right - r.from.x).toDouble(),
    )
    if (size == r.size) return
    haptics.play(Haptic.FastTick)
    resize = Resize(r.id, r.start, size, r.from, r.fromGridY, r.finger, r.moved)
  }

  /** "Medium · 4×2" while a handle is dragged. */
  val sizeLabel: WidgetSize? get() = resize?.takeIf { it.moved }?.size

  // ---- Every frame: autoscroll, the gap, the size

  /** One frame of a drag: [dt] seconds since the last, [now] in ms. False once nothing is held. */
  fun frame(dt: Float, now: Double): Boolean {
    val finger = lift?.takeIf { it.landing == null }?.finger ?: resize?.takeIf { it.moved }?.finger ?: return isBusy
    autoscroll(finger.y, dt)
    if (lift != null) updateGap(now) else updateSize()
    return true
  }

  private fun autoscroll(y: Float, dt: Float) {
    val scroll = scroll ?: return
    val speed = Autoscroll.speed(px(EditNumbers.EDGE_ZONE).toDouble(), px(EditNumbers.EDGE_SPEED).toDouble(), y.toDouble(), viewport.top.toDouble(), viewport.bottom.toDouble())
    if (speed != 0.0) scroll.dispatchRawDelta((speed * dt).toFloat())
  }
}

/** Runs [EditGestures.frame] every frame while a finger holds something. */
@Composable
internal fun EditFrames(gestures: EditGestures) {
  val busy = gestures.isBusy
  LaunchedEffect(busy) {
    if (!busy) return@LaunchedEffect
    var last = withFrameNanos { it }
    while (true) {
      val going = withFrameNanos { now ->
        val dt = ((now - last) / 1e9f).coerceIn(.004f, .05f)
        last = now
        gestures.frame(dt, now / 1e6)
      }
      if (!going) break
    }
  }
}

/**
 * The grid's own gesture in edit mode (6.1 "Holds"): a widget held 150 ms within 10 dp is lifted and follows the finger until it lets
 * go; a quicker move is the page's scroll; a tap on a widget does nothing (and does not leave edit mode).
 */
internal fun Modifier.liftingWidgets(gestures: EditGestures, entries: () -> List<WidgetEntry>, isEditing: () -> Boolean): Modifier =
  pointerInput(gestures) {
    awaitEachGesture {
      val down = awaitFirstDown(requireUnconsumed = false)
      if (!isEditing() || down.isConsumed || gestures.isBusy) return@awaitEachGesture
      val id = gestures.widgetAt(entries(), down.position) ?: return@awaitEachGesture
      val grid = gestures.grid ?: return@awaitEachGesture
      val slop = EditNumbers.SLOP.toPx()
      var last = down.position
      var tapped = false
      val early = withTimeoutOrNull(EditNumbers.HOLD_MS) {
        while (true) {
          val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull true
          last = change.position
          if (!change.pressed) {
            tapped = true
            change.consume()
            return@withTimeoutOrNull true
          }
          if ((change.position - down.position).getDistance() > slop || change.isConsumed) return@withTimeoutOrNull true
        }
        @Suppress("UNREACHABLE_CODE")
        true
      }
      if (early != null || tapped) return@awaitEachGesture
      gestures.began(entries(), id, grid.localToRoot(last))
      while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
        if (change == null) {
          gestures.cancel()
          return@awaitEachGesture
        }
        change.consume()
        if (!change.pressed) {
          gestures.drop()
          return@awaitEachGesture
        }
        gestures.moved(grid.localToRoot(change.position))
      }
    }
  }

/** Keeps the touches from what is inside a widget in edit mode: its values and its tap do nothing there (4.3). */
internal fun Modifier.inert(): Modifier = pointerInput(Unit) {
  awaitPointerEventScope { while (true) awaitPointerEvent() }
}

/** The gap where the lifted widget will land: a dashed `outline` frame in `shapes.medium` (10.4: 1.5 dp, 16 corners). */
@Composable
internal fun Gap(modifier: Modifier = Modifier, round: androidx.compose.ui.graphics.Shape? = null) {
  val color = MaterialTheme.colorScheme.outline
  Box(
    modifier.fillMaxSize().testTag("filters-gap").drawBehind {
      val w = 1.5.dp.toPx()
      val corner = if (round != null) size.minDimension / 2 else 16.dp.toPx()
      drawRoundRect(
        color, Offset(w / 2, w / 2), size.copy(width = size.width - w, height = size.height - w), CornerRadius(corner),
        style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))),
      )
    },
  )
}

/**
 * A widget's − at its top start (A7: `RemoveCircle` 24 in `error` on a `surface` disc, at −8, −8), taking touches in 48 dp: placed at
 * the corner of a slot 20 dp larger than the widget on every side.
 */
@Composable
internal fun HideBadge(name: String, id: SearchWidgetId, onHide: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  val hide = tr(S.search_edit_hide)
  Box(
    Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = hide, onClick = onHide)
      .semantics { contentDescription = "$hide $name" }.testTag("hide-${id.wire}"),
    Alignment.Center,
  ) {
    Box(Modifier.size(24.dp).clip(CircleShape).background(colors.surface), Alignment.Center) {
      Icon(Icons.RemoveCircle, null, Modifier.size(24.dp), tint = colors.error)
    }
  }
}

/**
 * The resize handle at the bottom end (10.4: a 12 dp `primary` dot with a 2.5 dp `surface` ring, its box at −8, −8 from the corner),
 * taking touches in 48 dp. Dragged, the size follows the finger; tapped, it steps to the next size. TalkBack adjusts it, stepping
 * through the sizes and saying "Medium, 4 by 2" (5.3).
 */
@Composable
internal fun ResizeHandle(
  gestures: EditGestures, entry: WidgetEntry, columns: Int, words: Words, onSize: (WidgetSize) -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val widget = entry.id.descriptor
  val sizes = widget.sizes
  val at = sizes.indexOf(entry.size).coerceAtLeast(0)
  var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
  val current by rememberUpdatedState(entry)
  val label = "${words.key(widget.name)}, ${tr(S.size)}"
  val spoken = words.sizeSpoken(entry.size, columns)
  Box(
    Modifier.size(48.dp).onGloballyPositioned { coordinates = it }
      .pointerInput(entry.id) {
        awaitEachGesture {
          val down = awaitFirstDown()
          down.consume()
          val place = coordinates ?: return@awaitEachGesture
          gestures.grabbed(current.id, current.size, place.localToRoot(down.position))
          while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
            if (change == null) {
              gestures.cancel()
              return@awaitEachGesture
            }
            change.consume()
            if (!change.pressed) {
              gestures.released()
              return@awaitEachGesture
            }
            gestures.handleMoved(place.localToRoot(change.position))
          }
        }
      }
      .semantics {
        contentDescription = label
        stateDescription = spoken
        progressBarRangeInfo = ProgressBarRangeInfo(at.toFloat(), 0f..(sizes.size - 1).toFloat(), (sizes.size - 2).coerceAtLeast(0))
        setProgress { target ->
          val next = sizes[target.toInt().coerceIn(0, sizes.size - 1)]
          if (next != current.size) onSize(next)
          true
        }
      }
      .testTag("resize-${entry.id.wire}"),
    Alignment.Center,
  ) {
    Box(Modifier.size(17.dp).clip(CircleShape).background(colors.surface).padding(2.5.dp).clip(CircleShape).background(colors.primary))
  }
}

/** The size label while a handle is dragged (10.4: Cleanup's hint pill, `inverseSurface`, 32 from the bottom). */
@Composable
internal fun SizePill(text: String, modifier: Modifier = Modifier) {
  val colors = MaterialTheme.colorScheme
  Text(
    text, modifier.clip(CircleShape).background(colors.inverseSurface).padding(horizontal = 14.dp, vertical = 8.dp).testTag("filters-size-label"),
    color = colors.inverseOnSurface, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
  )
}

/** The lifted copy under the finger (A2: 1.05×, an 8 dp shadow, its own surface), flying into the gap once let go. */
@Composable
internal fun LiftedCopy(gestures: EditGestures, page: Offset, content: @Composable () -> Unit) {
  val lift = gestures.lift ?: return
  val policy = LocalMotionPolicy.current
  val density = LocalDensity.current
  val at = remember(lift.id) { Animatable(lift.finger, Offset.VectorConverter) }
  val landing = lift.landing
  LaunchedEffect(lift.finger, landing) {
    if (landing == null) {
      at.snapTo(lift.finger)
    } else {
      at.animateTo(landing, policy.movement(Spring.Snappy))
      gestures.land()
    }
  }
  val scale = if (landing != null) 1f else EditNumbers.LIFT
  val card = MaterialTheme.shapes.medium
  Box(
    Modifier.offset { IntOffset((at.value.x - lift.grab.x - page.x).toInt(), (at.value.y - lift.grab.y - page.y).toInt()) }
      .size(with(density) { lift.width.toDp() }, with(density) { lift.height.toDp() })
      .graphicsLayer {
        scaleX = scale
        scaleY = scale
        shadowElevation = EditNumbers.LIFT_SHADOW.toPx()
        shape = card
        clip = true
      }
      .semantics { }.testTag("filters-lifted"),
  ) { content() }
}

// ---- The quick filters, Hidden and Reset in edit mode (BarScreen's rows, 4.3)

/** A heading of edit mode (10.4: `GroupHeading`, 4 above for the first). */
@Composable
internal fun EditHeading(text: String, first: Boolean = false) {
  val lift = with(LocalDensity.current) { 18.dp.roundToPx() }
  GroupHeading(
    text,
    if (!first) Modifier else Modifier.layout { measurable, constraints ->
      val p = measurable.measure(constraints)
      layout(p.width, p.height - lift) { p.place(0, -lift) }
    },
  )
}

/**
 * The search bar's quick filters (10.4 "Quick row"): the Filters symbol fixed first at half alpha, then each icon, 40 dp on
 * `surfaceContainerHigh`, with a 20 dp red − (A7). An icon held 150 ms is carried along the row, by the same gap rule as the widgets;
 * its place shows the dashed gap.
 */
@Composable
internal fun QuickEditRow(editor: LayoutEditor, words: Words, announce: (String) -> Unit) {
  val colors = MaterialTheme.colorScheme
  val haptics = LocalHaptics.current
  val density = LocalDensity.current
  val pitchDp = ICON + 4.dp
  val pitch = with(density) { pitchDp.toPx() }
  var lifted by remember { mutableStateOf<SearchWidgetId?>(null) }
  var order by remember { mutableStateOf<List<SearchWidgetId>?>(null) }
  var dx by remember { mutableStateOf(0f) }
  var from by remember { mutableStateOf(0) }
  var gap by remember { mutableStateOf<GapChooser?>(null) }
  val shown = order ?: editor.quick
  // Every frame while an icon is held, as the widgets' gap: it moves once a place has stayed nearest long enough, finger moving or not.
  val held = lifted
  LaunchedEffect(held) {
    if (held == null) return@LaunchedEffect
    while (true) {
      withFrameNanos { now ->
        val chooser = gap ?: return@withFrameNanos
        val line = order ?: return@withFrameNanos
        val centre = from * pitch + dx
        val distances = line.indices.map { kotlin.math.abs(centre - it * pitch).toDouble() }
        if (chooser.update(distances, now / 1e6)) {
          haptics.play(Haptic.FastTick)
          order = line.toMutableList().apply { remove(held); add(chooser.index, held) }
        }
      }
    }
  }
  val current by rememberUpdatedState(editor.quick)
  Box(
    Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(MaterialTheme.shapes.medium).background(colors.surfaceContainer)
      .pointerInput(Unit) {
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          // The Filters symbol stands first; a − takes its own taps.
          val start = ((down.position.x - SIDE.toPx()) / pitch).toInt() - 1
          val ids = current
          if (start !in ids.indices) return@awaitEachGesture
          val slop = EditNumbers.SLOP.toPx()
          val early = withTimeoutOrNull(EditNumbers.HOLD_MS) {
            while (true) {
              val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull true
              if (!change.pressed || (change.position - down.position).getDistance() > slop) return@withTimeoutOrNull true
            }
            @Suppress("UNREACHABLE_CODE")
            true
          }
          if (early != null) return@awaitEachGesture
          val id = ids[start]
          haptics.play(Haptic.DragStart)
          lifted = id
          order = ids
          from = start
          dx = 0f
          gap = GapChooser(start, EditNumbers.GAP_LEAD.toPx().toDouble(), EditNumbers.GAP_DELAY_MS)
          while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            change.consume()
            if (!change.pressed) break
            dx = change.position.x - down.position.x
          }
          haptics.play(Haptic.End)
          val to = (order ?: ids).indexOf(id)
          lifted = null
          order = null
          gap = null
          if (to != start) editor.moveQuick(id, to)
        }
      }
      .testTag("filters-quick"),
  ) {
    Row(Modifier.padding(horizontal = SIDE, vertical = 12.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
      Box(Modifier.size(ICON).alpha(.5f), Alignment.Center) { Icon(Icons.FilterList, null, Modifier.size(24.dp), tint = colors.onSurfaceVariant) }
      for (id in shown) key(id) {
        val widget = id.descriptor
        val name = words.key(widget.name)
        if (lifted == id) {
          Box(Modifier.size(ICON)) { Gap(Modifier, CircleShape) }
        } else {
          Box(
            Modifier.size(ICON).clip(CircleShape).background(colors.surfaceContainerHigh)
              .semantics {
                contentDescription = name
                customActions = listOf(
                  CustomAccessibilityAction(words.moveEarlier) { editor.quickEarlier(id)?.let { announce(words.position(name, it)) } != null },
                  CustomAccessibilityAction(words.moveLater) { editor.quickLater(id)?.let { announce(words.position(name, it)) } != null },
                  CustomAccessibilityAction(words.moveToStart) { editor.quickToStart(id)?.let { announce(words.position(name, it)) } != null },
                  CustomAccessibilityAction(words.moveToEnd) { editor.quickToEnd(id)?.let { announce(words.position(name, it)) } != null },
                  CustomAccessibilityAction(words.removeWord) { editor.removeQuick(id); true },
                )
              }
              .testTag("quick-edit-${id.wire}"),
            Alignment.Center,
          ) { Icon(widget.symbol.icon(), null, Modifier.size(24.dp), tint = colors.onSurfaceVariant) }
        }
      }
    }
    // The − of each icon, over the row so that its touches reach it outside the icon (10.4: 20 dp at −6, −6).
    if (lifted == null) {
      shown.forEachIndexed { k, id ->
        key(id) {
          Box(
            Modifier.offset(SIDE + pitchDp * (k + 1) - 6.dp - 6.dp, 12.dp - 6.dp - 6.dp).size(32.dp).clip(CircleShape)
              .clickable(role = Role.Button) {
                haptics.play(Haptic.Tick)
                editor.removeQuick(id)
              }
              .semantics { contentDescription = "${words.removeWord} ${words.key(id.descriptor.name)}" }.testTag("quick-remove-${id.wire}"),
            Alignment.Center,
          ) {
            Box(Modifier.size(20.dp).clip(CircleShape).background(colors.surface), Alignment.Center) {
              Icon(Icons.RemoveCircle, null, Modifier.size(20.dp), tint = colors.error)
            }
          }
        }
      }
    }
    // The lifted icon, under the finger along the row (A2).
    lifted?.let { id ->
      Box(
        Modifier.offset { IntOffset((SIDE.toPx() + pitch * (from + 1) + dx).toInt(), 12.dp.roundToPx()) }.size(ICON)
          .graphicsLayer {
            scaleX = EditNumbers.LIFT
            scaleY = EditNumbers.LIFT
            shadowElevation = EditNumbers.LIFT_SHADOW.toPx()
            shape = CircleShape
            clip = true
          }
          .background(colors.surfaceContainerHigh),
        Alignment.Center,
      ) { Icon(id.descriptor.symbol.icon(), null, Modifier.size(24.dp), tint = colors.onSurfaceVariant) }
    }
  }
}

private val SIDE = 8.dp
private val ICON = 40.dp

/**
 * A row of BarScreen's lists (10.4 "Add rows"): a leading `AddCircle` 26 (`primary`, `outline` while the bar is full), the widget's
 * symbol 24 and its name; [badge] after the name ("New").
 */
@Composable
internal fun AddRow(
  label: String, tag: String, symbol: androidx.compose.ui.graphics.vector.ImageVector?, dim: Boolean, onAdd: () -> Unit, primary: Boolean = false,
  badge: String? = null,
) {
  val colors = MaterialTheme.colorScheme
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClickLabel = tr(S.add), onClick = onAdd).padding(start = 16.dp, end = 18.dp)
      .testTag(tag),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(Icons.AddCircle, null, Modifier.size(26.dp), tint = if (dim) colors.outline else colors.primary)
    if (symbol != null) Icon(symbol, null, Modifier.padding(start = 16.dp).size(24.dp), tint = colors.onSurfaceVariant)
    Text(
      label, Modifier.padding(start = if (symbol != null) 18.dp else 16.dp), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
      color = if (primary) (if (dim) colors.onSurfaceVariant else colors.primary) else colors.onSurface,
    )
    if (badge != null) {
      Text(
        badge, Modifier.padding(start = 8.dp).clip(CircleShape).background(colors.primary.copy(alpha = .15f)).padding(horizontal = 6.dp, vertical = 2.dp)
          .testTag("$tag-new"),
        color = colors.primary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold,
      )
    }
  }
}

/** The five-limit note (10.4): `onSurfaceVariant`, `error` once an add was refused, said again then (polite live region). */
@Composable
internal fun LimitNote(text: String, refused: Boolean) {
  val colors = MaterialTheme.colorScheme
  Text(
    text,
    Modifier.padding(start = 6.dp, end = 6.dp, top = 8.dp).testTag("filters-quick-full").semantics {
      liveRegion = LiveRegionMode.Polite
      if (refused) error(text)
    },
    style = MaterialTheme.typography.bodySmall, color = if (refused) colors.error else colors.onSurfaceVariant,
  )
}

/** "Reset layout…" (10.4): after a 1 dp divider, a row in `error` with `RestartAlt`. */
@Composable
internal fun ResetRow(onReset: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  Column {
    HorizontalDivider(Modifier.padding(vertical = 16.dp), color = colors.outlineVariant)
    Group {
      Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onReset).padding(start = 18.dp, end = 14.dp).testTag("filters-reset"),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(Icons.RestartAlt, null, Modifier.size(24.dp), tint = colors.error)
        Text(tr(S.search_edit_reset_layout_ask), Modifier.padding(start = 18.dp), color = colors.error, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
      }
    }
  }
}

/**
 * A widget's long-press menu (4.3): Edit filters; Size, opening in place into radio rows of its sizes ("Small · 2×2"); Add to search
 * bar or Remove from search bar, Add greyed while the bar is full; Hide.
 */
@Composable
internal fun WidgetMenu(
  open: Boolean, onDismiss: () -> Unit, entry: WidgetEntry, columns: Int, inBar: Boolean, barFull: Boolean, words: Words,
  onEdit: () -> Unit, onSize: (WidgetSize) -> Unit, onBar: () -> Unit, onHide: () -> Unit,
) {
  var sizes by remember(open) { mutableStateOf(false) }
  val widget = entry.id.descriptor
  DropdownMenu(open, onDismiss, Modifier.testTag("widget-menu")) {
    DropdownMenuItem({ Text(tr(S.search_edit_filters)) }, onEdit, Modifier.testTag("menu-edit"), leadingIcon = { Icon(Icons.Edit, null) })
    if (widget.sizes.size > 1) {
      DropdownMenuItem(
        { Text(tr(S.size)) }, { sizes = !sizes }, Modifier.testTag("menu-size"), leadingIcon = { Icon(Icons.AspectRatio, null) },
        trailingIcon = { Icon(if (sizes) Icons.ArrowDropUp else Icons.ArrowDropDown, null) },
      )
      if (sizes) for (size in widget.sizes) {
        DropdownMenuItem(
          { Text(words.sizeLabel(size, columns)) }, { onSize(size) }, Modifier.padding(start = 12.dp).testTag("menu-size-${size.wire}"),
          leadingIcon = { RadioButton(size == entry.size, null) },
        )
      }
    }
    if (inBar) {
      DropdownMenuItem({ Text(tr(S.search_edit_remove_from_bar)) }, onBar, Modifier.testTag("menu-bar"), leadingIcon = { Icon(Icons.RemoveCircle, null) })
    } else {
      DropdownMenuItem(
        { Text(tr(S.search_edit_add_to_bar)) }, onBar, Modifier.testTag("menu-bar"), enabled = !barFull, leadingIcon = { Icon(Icons.AddCircle, null) },
      )
    }
    DropdownMenuItem({ Text(tr(S.search_edit_hide)) }, onHide, Modifier.testTag("menu-hide"), leadingIcon = { Icon(Icons.Hide, null) })
  }
}

/** For the frame of edit mode (A1): every widget at 97 % with a 1 dp `outlineVariant` outline. */
internal fun Modifier.editFrame(on: Boolean, outline: Color, shape: Shape, resizing: Boolean = false, accent: Color = outline): Modifier =
  // The same modifiers either way, so that a gesture under way goes on when edit mode begins.
  graphicsLayer {
    scaleX = if (on) EditNumbers.INSET else 1f
    scaleY = if (on) EditNumbers.INSET else 1f
  }.border(1.dp, if (on) outline else Color.Transparent, shape)
    // While its handle is dragged: a 2 dp `accent` outline 2 dp outside it (10.4 "Resizing").
    .drawWithContent {
      drawContent()
      if (resizing) {
        val w = 2.dp.toPx()
        val out = 2.dp.toPx() + w / 2
        drawRoundRect(
          accent, Offset(-out, -out), size.copy(width = size.width + 2 * out, height = size.height + 2 * out), CornerRadius(16.dp.toPx() + out),
          style = Stroke(w),
        )
      }
    }

/** What TalkBack and Switch Access have of a widget in edit mode (5.3): its size, and the moves and Hide as actions. */
internal class EditWords(val size: String, val actions: List<CustomAccessibilityAction>)

/**
 * A widget's long press outside edit mode (4.3): after the system's timeout its menu opens ([onMenu]) and the press is no tap; a finger
 * that moves on before it lets go closes the menu and carries the widget into edit mode ([onDragOut], then [onMove] and [onUp]), as
 * Android's launcher does. Positions are in the window; [at] is this widget's place, live.
 */
internal fun Modifier.holdForMenu(
  isEditing: () -> Boolean, at: () -> LayoutCoordinates?, onMenu: () -> Unit, onDragOut: (Offset) -> Unit, onMove: (Offset) -> Unit, onUp: () -> Unit,
): Modifier = pointerInput(Unit) {
  awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    if (isEditing()) return@awaitEachGesture
    val slop = viewConfiguration.touchSlop
    val early = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
      while (true) {
        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull true
        if (!change.pressed || change.isConsumed || (change.position - down.position).getDistance() > slop) return@withTimeoutOrNull true
      }
      @Suppress("UNREACHABLE_CODE")
      true
    }
    if (early != null) return@awaitEachGesture
    onMenu()
    var carried = false
    while (true) {
      val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
      // Neither the values inside nor the widget's own tap take it now.
      change.consume()
      val place = at()?.takeIf { it.isAttached }
      if (!change.pressed) {
        if (carried) onUp()
        return@awaitEachGesture
      }
      if (place == null) continue
      val finger = place.localToRoot(change.position)
      if (carried) {
        onMove(finger)
      } else if ((change.position - down.position).getDistance() > slop) {
        carried = true
        onDragOut(finger)
      }
    }
  }
}

/** Laid out [top] higher and [bottom] shorter than it is: what it stands next to has that much empty room. */
internal fun Modifier.overlapped(top: Dp = 0.dp, bottom: Dp = 0.dp): Modifier = layout { measurable, constraints ->
  val p = measurable.measure(constraints)
  val up = top.roundToPx()
  layout(p.width, (p.height - up - bottom.roundToPx()).coerceAtLeast(0)) { p.place(0, -up) }
}
