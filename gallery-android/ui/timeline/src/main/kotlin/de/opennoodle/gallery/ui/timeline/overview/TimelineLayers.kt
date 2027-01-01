package de.opennoodle.gallery.ui.timeline.overview

import android.view.View
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import de.opennoodle.gallery.ui.timeline.LocalFrameHooks
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.layout
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import de.opennoodle.gallery.ui.timeline.scrub.ScrubColors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** What lies over the cards: the system's bars, and [head] and [foot], the page's header and dock without them. */
data class OverviewRoom(val topInset: Dp = 0.dp, val bottomInset: Dp = 0.dp, val head: Dp = 0.dp, val foot: Dp = 0.dp)

/** What the layers tell the page. */
interface OverviewListener {
  /** As for `DockFold.scrolled`. */
  fun onScrolled(by: Float, offset: Float, atEnd: Boolean) = Unit
}

private object NoListener : OverviewListener

/**
 * Told when a finger begins to scroll the photos, or their months or years, by hand. Never told of a tap, a long press that selects,
 * or a scroll the app makes. App lends it: while a page is searched the keyboard makes way.
 */
val LocalTimelineDrag = staticCompositionLocalOf<() -> Unit> { {} }

/** Watches the finger without taking anything from what lies under it. */
@Composable
private fun Modifier.toldOfDrags(): Modifier {
  val told by rememberUpdatedState(LocalTimelineDrag.current)
  return pointerInput(Unit) {
    awaitEachGesture {
      val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
      while (true) {
        val changes = awaitPointerEvent(PointerEventPass.Initial).changes
        val finger = changes.firstOrNull { it.id == down.id } ?: break
        // Two fingers zoom, and one held still selects.
        if (!finger.pressed || changes.size > 1 || finger.uptimeMillis - down.uptimeMillis > viewConfiguration.longPressTimeoutMillis) break
        if (abs(finger.position.y - down.position.y) > viewConfiguration.touchSlop) {
          told()
          break
        }
      }
    }
  }
}

/** Months and years of [snapshot], made off the main thread. The last one stays until the next is there. */
@Composable
fun rememberOverviewIndex(snapshot: IndexSnapshot?, dispatcher: CoroutineDispatcher = Dispatchers.Default): OverviewIndex? {
  val index by produceState<OverviewIndex?>(null, snapshot) {
    value = if (snapshot == null) null else if (value?.snapshot === snapshot) value else withContext(dispatcher) { OverviewIndex.of(snapshot) }
  }
  return index
}

/**
 * Years, Months and All over one list. They lie on each other: the upper one swells and fades, the lower one settles from where the
 * finger was. What is covered is not drawn, and asks for nothing.
 *
 * [all] draws the photos, and is told when it is covered. It registers how to find its place with [state], through the [AllPhotos] it
 * is handed. [list] names the list: another one starts at the top.
 */
@Composable
fun TimelineLayers(
  state: OverviewState,
  index: OverviewIndex?,
  years: OverviewTiles,
  months: OverviewTiles,
  list: Any,
  modifier: Modifier = Modifier,
  room: OverviewRoom = OverviewRoom(),
  flags: OverviewFlags = OverviewFlags(),
  listener: OverviewListener = NoListener,
  isShown: Boolean = true,
  frameHook: CardsFrameHook? = LocalFrameHooks.current?.cards,
  allPhotos: AllPhotos? = null,
  all: @Composable (isCovered: Boolean) -> Unit,
) {
  val policy = LocalMotionPolicy.current
  var shownList by remember { mutableStateOf(list) }
  if (shownList != list) {
    shownList = list
    state.startOver()
  }
  // Before anything below is composed: what is read is known by then.
  remember(state, index) { index.also { state.submit(it?.snapshot) } }
  DisposableEffect(state, allPhotos) {
    state.attach(allPhotos)
    onDispose { state.attach(null) }
  }
  LaunchedEffect(state.current, policy) {
    val speed = state.set(state.current)
    val to = state.depthOf(state.current)
    // Reduced, nothing swells: the same number only fades.
    if (policy.reduced) policy.fading { state.depth.animateTo(to, policy.fade(Duration.Base)) }
    else state.depth.animateTo(to, policy.movement(Spring.Depth), speed)
    state.arrived()
  }
  val isMoving by remember(state) { derivedStateOf { state.depth.value != state.depth.targetValue || state.depth.value != state.depthOf(state.current) } }
  val isAllCovered by remember(state) { derivedStateOf { state.depth.value <= state.depthOf(Grouping.All) - 1 + UNSEEN } }
  Box(modifier.toldOfDrags()) {
    Layer(state, Grouping.All, policy, isMoving, !isAllCovered) { all(isAllCovered) }
    for (grouping in listOf(Grouping.Months, Grouping.Years)) key(grouping) {
      val isSeen by remember(state) { derivedStateOf { abs(state.depth.value - state.depthOf(grouping)) < 1 - UNSEEN && !(state.isDirect && grouping == Grouping.Months) || state.current == grouping } }
      Layer(state, grouping, policy, isMoving, isSeen) {
        CardsLayer(
          state, grouping, index, if (grouping == Grouping.Years) years else months, shownList, room, flags, listener,
          isOpen = isShown && state.current == grouping, isSeen = isSeen, frameHook = frameHook,
        )
      }
    }
  }
}

@Composable
private fun Layer(state: OverviewState, grouping: Grouping, policy: MotionPolicy, isMoving: Boolean, isSeen: Boolean, content: @Composable () -> Unit) {
  val isCurrent = state.current == grouping
  Box(
    // Clipped outside the layer, so that swelling never reaches what is beside the page.
    Modifier.fillMaxSize().clipToBounds()
      .graphicsLayer {
        sink(state.depth.value - state.depthOf(grouping), state.focus, policy)
        // While it fades it is drawn once, into a buffer, and then only moved.
        compositingStrategy = if (isMoving && alpha > 0f && alpha < 1f) CompositingStrategy.Offscreen else CompositingStrategy.Auto
      }
      // Nobody touches what lies under another view, or what fades above it.
      .then(if (isCurrent) Modifier else LetsThroughElement)
      // Measured also while it is not seen, so that it is there at once.
      .layout { measurable, constraints ->
        val content = measurable.measure(constraints)
        layout(content.width, content.height) { if (isSeen) content.place(0, 0) }
      },
  ) {
    // Nor reads it. Not on the box: that would be something in front of the other views, and hide them from a screen reader.
    Box(if (isCurrent) Modifier.fillMaxSize() else Modifier.fillMaxSize().clearAndSetSemantics { }) { content() }
  }
}

/** A touch here is also one of what lies underneath: layers on the way out, or not there, are still in front. */
private data object LetsThroughElement : ModifierNodeElement<LetsThrough>() {
  override fun create() = LetsThrough()
  override fun update(node: LetsThrough) = Unit
}

private class LetsThrough : Modifier.Node(), PointerInputModifierNode {
  override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) = Unit
  override fun onCancelPointerInput() = Unit
  override fun sharePointerInputWithSiblings() = true
}

/** [past] more than 0: this layer has been gone through and swells away. Less: it waits underneath, a little smaller. */
internal fun GraphicsLayerScope.sink(past: Float, focus: Offset, policy: MotionPolicy) {
  if (focus.isSpecified && size.width > 0f && size.height > 0f) {
    transformOrigin = TransformOrigin((focus.x / size.width).coerceIn(0f, 1f), (focus.y / size.height).coerceIn(0f, 1f))
  }
  val scale = layerScale(past, policy.reduced)
  scaleX = scale
  scaleY = scale
  alpha = layerAlpha(past)
}

internal fun layerScale(past: Float, reduced: Boolean): Float = if (reduced) 1f else if (past > 0f) 1 + SWELL * past else 1 + SINK * past

internal fun layerAlpha(past: Float): Float = when {
  past > 0f -> (1 - past * FADE).coerceIn(0f, 1f)
  // Wholly under another one.
  past < -1 + UNSEEN -> 0f
  else -> 1f
}

@Composable
private fun CardsLayer(
  state: OverviewState, grouping: Grouping, index: OverviewIndex?, tiles: OverviewTiles, list: Any, room: OverviewRoom, flags: OverviewFlags,
  listener: OverviewListener, isOpen: Boolean, isSeen: Boolean, frameHook: CardsFrameHook?,
) {
  val yearly = grouping == Grouping.Years
  val colors = MaterialTheme.colorScheme
  val density = LocalDensity.current
  val policy = LocalMotionPolicy.current
  val haptics = LocalHaptics.current
  val strings = LocalStrings.current
  val words = remember(strings) { AppOverviewWords(strings) }
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val current by rememberUpdatedState(listener)
  val relay = remember(state, grouping) {
    object : CardsListener {
      override fun onOpen(position: Int, x: Float, y: Float) = state.open(position, Offset(x, y))
      override fun onMoved(span: Span) = state.moved(span)
      override fun onScrolled(by: Float, offset: Float, atEnd: Boolean) = current.onScrolled(by, offset, atEnd)
      override fun onColumns(columns: Int) {
        if (yearly) state.yearColumns = columns else state.monthColumns = columns
      }
      override fun onPlace(place: CardAnchor?) {
        if (yearly) state.yearsPlace = place else state.monthsPlace = place
      }
      override fun onOffset(offset: Float) {
        if (yearly) state.yearsOffset = offset else state.monthsOffset = offset
      }
    }
  }
  var view by remember { mutableStateOf<CardsView?>(null) }
  // Text in the cards has the size they were made with; another list begins anew.
  key(density.fontScale, list) {
    AndroidView(
      { context ->
        CardsView(context, yearly, density.fontScale).also { made ->
          view = made
          if (yearly) state.years = made else state.months = made
        }
      },
      Modifier.fillMaxSize().testTag(if (yearly) "years" else "months"),
      onRelease = { made ->
        if (state.years === made) state.years = null
        if (state.months === made) state.months = null
        made.covers = null
      },
      update = { made ->
        made.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        made.listener = relay
        made.frameHook = frameHook
        made.play = haptics::play
        made.policy = policy
        made.words = words
        made.covers = tiles
        made.flags = flags
        made.colors = CardColors(colors.onSurface.toArgb(), colors.onSurfaceVariant.toArgb(), colors.surface.toArgb(), colors.surfaceContainerHigh.toArgb())
        made.scrubColors = ScrubColors(colors.onSurface.toArgb(), colors.surface.toArgb(), colors.surfaceContainerHigh.toArgb(), colors.onSurfaceVariant.toArgb())
        with(density) {
          val top = room.topInset.toPx()
          val bottom = room.bottomInset.toPx()
          made.setRoom(top, bottom, top + room.head.toPx() + 4.dp.toPx(), bottom + room.foot.toPx())
        }
        made.chosenColumns = if (yearly) state.yearColumns else state.monthColumns
        made.submit(index, if (yearly) state.yearsPlace else state.monthsPlace, state.positionIn(index?.snapshot))
        made.hold = !isOpen
        made.isEnabled = isOpen
        // Not even recorded while nobody can see it.
        made.visibility = if (isSeen) View.VISIBLE else View.INVISIBLE
      },
    )
  }
  SideEffect { if (!isOpen) view?.clearFocus() }
}

private const val SWELL = .7f
private const val SINK = .12f
private const val FADE = 1.25f

/** This close to being covered it is. */
private const val UNSEEN = .005f
