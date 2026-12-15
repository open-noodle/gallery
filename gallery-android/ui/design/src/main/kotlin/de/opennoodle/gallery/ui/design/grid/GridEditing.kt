package de.opennoodle.gallery.ui.design.grid

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.gestures.ScrollableState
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
import androidx.compose.ui.semantics.testTagsAsResourceId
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
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.grid.Autoscroll
import de.opennoodle.gallery.core.model.grid.GapChooser
import de.opennoodle.gallery.core.model.grid.GridEntry
import de.opennoodle.gallery.core.model.grid.GridGeometry
import de.opennoodle.gallery.core.model.grid.GridId
import de.opennoodle.gallery.core.model.grid.GridPoint
import de.opennoodle.gallery.core.model.grid.GridSpacing
import de.opennoodle.gallery.core.model.grid.HandleReach
import de.opennoodle.gallery.core.model.grid.PackedGridItem
import de.opennoodle.gallery.core.model.grid.WidgetGridLayout
import de.opennoodle.gallery.core.model.grid.WidgetSize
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

// Edit mode of a page of widgets (the widget grid's engine, #1425; moved from the Filters page's `FiltersEditing.kt`, iOS
// `UIWidgetGrid`): what a finger does to a widget or a handle, every frame while it holds one, and the parts every such page draws in
// edit mode. The rules are `core:model`'s `WidgetGridLayout`; this follows the finger, scrolls, and tells the page's [GridEditor] the
// result once the finger lets go. A page's words and test tags come through [GridWords].

/** Edit mode's numbers, in dp and ms. */
object EditNumbers {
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
  /** The lifted copy. */
  const val LIFT = 1.05f
  val LIFT_SHADOW = 8.dp
  /** Every widget in edit mode, drawn at 97 % with its frame. */
  const val INSET = .97f
  /** A handle also takes touches this much further in, where no − does (`HandleReach`). */
  val HANDLE_REACH = 16.dp
  /** A − and a handle take touches in this square. */
  val BADGE_TOUCH = 48.dp
  /** How far a −'s centre stands inside its widget's corner. */
  val BADGE_INSIDE = 4.dp
}

/** What a finger is doing in edit mode, and where the page stands for it, in the window's pixels. */
@Stable
class EditGestures<ID : GridId>(private val density: Density, private val haptics: Haptics) {
  /** A widget held up and carried: its copy follows the finger; its place is the gap. */
  inner class Lift(
    val id: ID,
    /** Its size, and where the finger took it, from its top start. */
    val width: Float,
    val height: Float,
    val grab: Offset,
    val finger: Offset,
    /** The widgets with this one where the gap is: what the page shows, and what a drop keeps. */
    val order: List<GridEntry<ID>>,
    val gap: GapChooser,
    /** Where the copy flies to after the finger let go; null while it is held. */
    val landing: Offset? = null,
  ) {
    fun with(finger: Offset = this.finger, order: List<GridEntry<ID>> = this.order, landing: Offset? = this.landing) =
      Lift(id, width, height, grab, finger, order, gap, landing)
  }

  /** A handle dragged: the size follows the finger, measured from where the touch began. */
  inner class Resize(val id: ID, val start: WidgetSize, val size: WidgetSize, val from: Offset, val fromGridY: Float, val finger: Offset, val moved: Boolean)

  var lift by mutableStateOf<Lift?>(null)
    private set
  var resize by mutableStateOf<Resize?>(null)
    private set

  /** The grid and the page, as laid out now (live). */
  var grid: LayoutCoordinates? = null
  var scroll: ScrollableState? = null
  /** The scroll area, in the window. */
  var viewport: Rect = Rect.Zero
  var columns = 4
  var cell = 64.dp
  /** Between two cells, across and down. */
  var gap = 8.dp
  /** The empty room the grid leaves around its widgets, for the badges. */
  var inset = 0.dp
  /**
   * A page that spaces its rows and sides itself (the Collections page), in pixels: the grid then fills the box's whole width, and a
   * band's row is as tall as [bandHeights] says. Null: the Filters page's uniform rows inside [inset].
   */
  var spacing: GridSpacing? = null
  var bandHeights: Map<ID, Double> = emptyMap()
  /** What the page does with the outcome. */
  var dropped: (List<GridEntry<ID>>) -> Unit = {}
  var resized: (ID, WidgetSize) -> Unit = { _, _ -> }
  var stepped: (ID) -> Unit = {}

  val isBusy: Boolean get() = lift != null || resize != null

  private fun px(dp: Dp) = with(density) { dp.toPx() }

  val geometry: GridGeometry
    get() = spacing?.let { GridGeometry((grid?.size?.width ?: 0).toDouble(), columns, it.cell, it.gap, spacing = it) }
      ?: GridGeometry(((grid?.size?.width ?: 0) - 2 * px(inset)).toDouble(), columns, px(cell).toDouble(), px(gap).toDouble())

  /** [geometry] with the rows [packed] makes. */
  private fun geometry(packed: List<PackedGridItem<ID>>): GridGeometry = geometry.rows(packed, bandHeights)

  /** The first cell's top start in the window. */
  val origin: Offset
    get() = grid?.takeIf { it.isAttached }?.localToRoot(if (spacing != null) Offset.Zero else Offset(px(inset), px(inset))) ?: Offset.Zero

  /** The widgets as the page draws them now: the lifted order, or the size a handle is at. */
  fun entries(base: List<GridEntry<ID>>): List<GridEntry<ID>> {
    lift?.let { return it.order }
    val r = resize ?: return base
    return base.map { if (it.id == r.id) GridEntry(it.id, r.size) else it }
  }

  /** The widget under a point of the grid's box, in its pixels. */
  fun widgetAt(entries: List<GridEntry<ID>>, point: Offset): ID? {
    val at = if (spacing != null) point else point - Offset(px(inset), px(inset))
    val packed = WidgetGridLayout.pack(entries, columns)
    val g = geometry(packed)
    return packed.firstOrNull { p ->
      val o = g.origin(p)
      val s = g.size(p)
      at.x >= o.x && at.x <= o.x + s.x && at.y >= o.y && at.y <= o.y + s.y
    }?.id
  }

  // ---- Lifting and moving

  fun began(entries: List<GridEntry<ID>>, id: ID, finger: Offset) {
    if (isBusy) return
    val at = entries.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
    val all = WidgetGridLayout.pack(entries, columns)
    val g = geometry(all)
    val packed = all[at]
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
    val packed = WidgetGridLayout.pack(now.order, columns)
    val o = geometry(packed).origin(packed[at])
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
    val distances = geometry.landedCentres(l.order, at, bandHeights).map { hypot(it.x - cx, it.y - cy) }
    if (!l.gap.update(distances, now)) return
    haptics.play(Haptic.FastTick)
    lift = l.with(order = WidgetGridLayout.inserting(l.order, at, l.gap.index))
  }

  // ---- Resizing by the handle

  fun grabbed(id: ID, size: WidgetSize, finger: Offset) {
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
    val size = r.id.grid.resized(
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
fun EditFrames(gestures: EditGestures<*>) {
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
 * The grid's own gesture in edit mode: a widget held 150 ms within 10 dp is lifted and follows the finger until it lets
 * go; a quicker move is the page's scroll; a tap on a widget does nothing (and does not leave edit mode).
 */
fun <ID : GridId> Modifier.liftingWidgets(gestures: EditGestures<ID>, entries: () -> List<GridEntry<ID>>, isEditing: () -> Boolean): Modifier =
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

/** Keeps the touches from what is inside a widget in edit mode: its values and its tap do nothing there. */
fun Modifier.inert(): Modifier = pointerInput(Unit) {
  awaitPointerEventScope { while (true) awaitPointerEvent() }
}

/** The gap where the lifted widget will land: a dashed `outline` frame in `shapes.medium` (1.5 dp, 16 corners). [tag]: the page's. */
@Composable
fun Gap(tag: String, modifier: Modifier = Modifier, round: androidx.compose.ui.graphics.Shape? = null) {
  val color = MaterialTheme.colorScheme.outline
  Box(
    modifier.fillMaxSize().testTag(tag).drawBehind {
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
fun HideBadge(name: String, id: GridId, words: GridWords, onHide: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  val hide = words.hide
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
 * The resize handle at the bottom end (a 12 dp `primary` dot with a 2.5 dp `surface` ring, its box at −8, −8 from the corner),
 * taking touches in 48 dp. Dragged, the size follows the finger; tapped, it steps to the next size. TalkBack adjusts it, stepping
 * through the sizes and saying "Medium, 4 by 2".
 */
@Composable
fun <ID : GridId> ResizeHandle(
  gestures: EditGestures<ID>, entry: GridEntry<ID>, columns: Int, words: GridWords, widgetFrame: DpRect? = null, gap: Dp = 8.dp,
  onSize: (WidgetSize) -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val widget = entry.id.grid
  val sizes = widget.sizes
  val at = sizes.indexOf(entry.size).coerceAtLeast(0)
  val current by rememberUpdatedState(entry)
  val label = "${words.name(widget)}, ${words.size}"
  val spoken = words.sizeSpoken(entry.size, columns)
  // Beyond its square, further in and up toward the widget's start where no − takes touches ([widgetFrame]: the widget, in dp from the
  // square's top start). Invisible: the handle is drawn as before.
  val more = widgetFrame?.let { w ->
    HandleReach.more(
      HandleReach.Box(0.0, 0.0, EditNumbers.BADGE_TOUCH.value.toDouble(), EditNumbers.BADGE_TOUCH.value.toDouble()),
      HandleReach.Box(w.left.value.toDouble(), w.top.value.toDouble(), w.right.value.toDouble(), w.bottom.value.toDouble()),
      EditNumbers.HANDLE_REACH.value.toDouble(), EditNumbers.BADGE_TOUCH.value.toDouble(), EditNumbers.BADGE_INSIDE.value.toDouble(), gap.value.toDouble(),
    )
  }
  Box(
    Modifier.size(EditNumbers.BADGE_TOUCH).resizing(gestures, entry.id) { current }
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
    if (more != null) {
      // Laid out at no size, its area placed where `HandleReach` says, outside the square: touches there are the handle's too.
      Box(
        Modifier.layout { measurable, _ ->
          val w = (more.maxX - more.minX).dp.roundToPx()
          val h = (more.maxY - more.minY).dp.roundToPx()
          val p = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(w, h))
          // Centred in the square, as the dot is: from its middle.
          layout(0, 0) { p.place((more.minX.dp - EditNumbers.BADGE_TOUCH / 2).roundToPx(), (more.minY.dp - EditNumbers.BADGE_TOUCH / 2).roundToPx()) }
        }.resizing(gestures, entry.id) { current },
      )
    }
  }
}

/** What a handle's touch does: dragged, the size follows the finger; tapped, it steps to the next size. */
private fun <ID : GridId> Modifier.resizing(gestures: EditGestures<ID>, key: ID, entry: () -> GridEntry<ID>): Modifier {
  var coordinates: LayoutCoordinates? = null
  return onGloballyPositioned { coordinates = it }.pointerInput(key) {
    awaitEachGesture {
      val down = awaitFirstDown()
      down.consume()
      val place = coordinates ?: return@awaitEachGesture
      val now = entry()
      gestures.grabbed(now.id, now.size, place.localToRoot(down.position))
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
}

/** The size label while a handle is dragged (Cleanup's hint pill, `inverseSurface`, 32 from the bottom). */
@Composable
fun SizePill(text: String, words: GridWords, modifier: Modifier = Modifier) {
  val colors = MaterialTheme.colorScheme
  Text(
    text, modifier.clip(CircleShape).background(colors.inverseSurface).padding(horizontal = 14.dp, vertical = 8.dp).testTag("${words.page}-size-label"),
    color = colors.inverseOnSurface, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
  )
}

/** The lifted copy under the finger (A2: 1.05×, an 8 dp shadow, its own surface), flying into the gap once let go. */
@Composable
fun LiftedCopy(gestures: EditGestures<*>, page: Offset, words: GridWords, content: @Composable () -> Unit) {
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
      .semantics { }.testTag("${words.page}-lifted"),
  ) { content() }
}

// ---- The quick filters, Hidden and Reset in edit mode (BarScreen's rows)

/** A heading of edit mode (`GroupHeading`, 4 above for the first). */
@Composable
fun EditHeading(text: String, first: Boolean = false) {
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
 * A row of BarScreen's lists: a leading `AddCircle` 26 (`primary`, `outline` while the bar is full), the widget's
 * symbol 24 and its name; [badge] after the name ("New").
 */
@Composable
fun AddRow(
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

/** "Reset layout…": after a 1 dp divider, a row in `error` with `RestartAlt`. */
@Composable
fun ResetRow(words: GridWords, onReset: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  Column {
    HorizontalDivider(Modifier.padding(vertical = 16.dp), color = colors.outlineVariant)
    Group {
      Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onReset).padding(start = 18.dp, end = 14.dp).testTag("${words.page}-reset"),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(Icons.RestartAlt, null, Modifier.size(24.dp), tint = colors.error)
        Text(words.resetAsk, Modifier.padding(start = 18.dp), color = colors.error, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
      }
    }
  }
}

/**
 * A widget's long-press menu: Edit (the page's word); Size, opening in place into radio rows of its sizes ("Small · 2×2"); the page's
 * own items ([extra], the search bar's on Filters); Hide.
 */
@Composable
fun <ID : GridId> WidgetMenu(
  open: Boolean, onDismiss: () -> Unit, entry: GridEntry<ID>, columns: Int, words: GridWords,
  onEdit: () -> Unit, onSize: (WidgetSize) -> Unit, onHide: () -> Unit, extra: @Composable () -> Unit = {},
) {
  var sizes by remember(open) { mutableStateOf(false) }
  val widget = entry.id.grid
  // A menu is a window of its own: its tags are ids for UiAutomator only when it says so.
  DropdownMenu(open, onDismiss, Modifier.semantics { testTagsAsResourceId = true }.testTag("widget-menu")) {
    DropdownMenuItem({ Text(words.editPage) }, onEdit, Modifier.testTag("menu-edit"), leadingIcon = { Icon(Icons.Edit, null) })
    if (widget.sizes.size > 1) {
      DropdownMenuItem(
        { Text(words.size) }, { sizes = !sizes }, Modifier.testTag("menu-size"), leadingIcon = { Icon(Icons.AspectRatio, null) },
        trailingIcon = { Icon(if (sizes) Icons.ArrowDropUp else Icons.ArrowDropDown, null) },
      )
      if (sizes) for (size in widget.sizes) {
        DropdownMenuItem(
          { Text(words.sizeLabel(size, columns)) }, { onSize(size) }, Modifier.padding(start = 12.dp).testTag("menu-size-${size.wire}"),
          leadingIcon = { RadioButton(size == entry.size, null) },
        )
      }
    }
    extra()
    DropdownMenuItem({ Text(words.hide) }, onHide, Modifier.testTag("menu-hide"), leadingIcon = { Icon(Icons.Hide, null) })
  }
}

/** For the frame of edit mode: every widget at 97 % with a 1 dp `outlineVariant` outline. */
fun Modifier.editFrame(on: Boolean, outline: Color, shape: Shape, resizing: Boolean = false, accent: Color = outline): Modifier =
  // The same modifiers either way, so that a gesture under way goes on when edit mode begins.
  graphicsLayer {
    scaleX = if (on) EditNumbers.INSET else 1f
    scaleY = if (on) EditNumbers.INSET else 1f
  }.border(1.dp, if (on) outline else Color.Transparent, shape)
    // While its handle is dragged: a 2 dp `accent` outline 2 dp outside it.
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

/** What TalkBack and Switch Access have of a widget in edit mode: its size, and the moves and Hide as actions. */
class EditWords(val size: String, val actions: List<CustomAccessibilityAction>)

/**
 * A widget's long press outside edit mode: after the system's timeout its menu opens ([onMenu]) and the press is no tap; a finger
 * that moves on before it lets go closes the menu and carries the widget into edit mode ([onDragOut], then [onMove] and [onUp]), as
 * Android's launcher does. Positions are in the window; [at] is this widget's place, live.
 */
fun Modifier.holdForMenu(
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
fun Modifier.overlapped(top: Dp = 0.dp, bottom: Dp = 0.dp): Modifier = layout { measurable, constraints ->
  val p = measurable.measure(constraints)
  val up = top.roundToPx()
  layout(p.width, (p.height - up - bottom.roundToPx()).coerceAtLeast(0)) { p.place(0, -up) }
}
