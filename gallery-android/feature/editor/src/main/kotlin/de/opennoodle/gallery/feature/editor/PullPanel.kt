package de.opennoodle.gallery.feature.editor

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Pulled up, the panel is as high as the details of a photo in the viewer. */
internal const val PULLED_UP = .56f

/** Pulled up this far of the way, or this fast in dp a second, it stays up, as the details do. */
private const val STAYS_AT = .35f
private const val FLING = 600f

/**
 * The panel of the tools, which can be pulled up as the details of a photo can: the photo gets smaller above it and stays whole. It
 * follows a finger on its handle and tabs, and on what scrolls in it: up before that scrolls, and down from its top.
 */
@Stable
internal class PanelPull(private val scope: CoroutineScope, private val policy: MotionPolicy, private val haptics: Haptics, isUp: Boolean, private val fling: Float) {
  var isUp by mutableStateOf(isUp)
    private set
  var height by mutableFloatStateOf(0f)
    private set
  private var low = 0f
  private var tall = 0f
  private var isHeld = false
  private var running: Job? = null

  fun fits(low: Float, tall: Float) {
    this.low = low
    this.tall = maxOf(low, tall)
    running?.cancel()
    height = if (isUp) this.tall else low
  }

  private fun share(at: Float) = if (tall > low) (at - low) / (tall - low) else 0f

  /** By how much it moved. */
  private fun move(delta: Float): Float {
    running?.cancel()
    isHeld = true
    val before = height
    height = (before - delta).coerceIn(low, tall)
    val was = share(before) >= STAYS_AT
    val now = share(height) >= STAYS_AT
    if (was != now) haptics.play(if (now) Haptic.ThresholdOn else Haptic.ThresholdOff)
    return before - height
  }

  fun settle(velocity: Float) {
    isHeld = false
    go(velocity < -fling || share(height) > STAYS_AT && velocity < fling, velocity)
  }

  fun go(up: Boolean, velocity: Float = 0f) {
    isUp = up
    running?.cancel()
    running = scope.launch { animate(height, if (up) tall else low, -velocity, policy.movement(Spring.Photo)) { value, _ -> height = value } }
  }

  val drags = DraggableState { move(it) }

  val scrolls = object : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
      if (source != NestedScrollSource.UserInput) return Offset.Zero
      val isBetween = isHeld && height > low && height < tall
      return if (available.y < 0 && height < tall || isBetween) Offset(0f, move(available.y)) else Offset.Zero
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
      if (source == NestedScrollSource.UserInput && available.y > 0 && height > low) Offset(0f, move(available.y)) else Offset.Zero

    override suspend fun onPreFling(available: Velocity): Velocity {
      if (!isHeld) return Velocity.Zero
      settle(available.y)
      return available
    }
  }
}

@Composable
internal fun rememberPanelPull(low: Dp, tall: Dp): PanelPull {
  val scope = rememberCoroutineScope()
  val policy = LocalMotionPolicy.current
  val haptics = LocalHaptics.current
  val density = LocalDensity.current
  var wasUp by rememberSaveable { mutableStateOf(false) }
  val pull = remember(policy, haptics) { PanelPull(scope, policy, haptics, wasUp, with(density) { FLING.dp.toPx() }) }
  LaunchedEffect(pull.isUp) { wasUp = pull.isUp }
  remember(pull, low, tall, density) { with(density) { pull.fits(low.toPx(), tall.toPx()) } }
  return pull
}

@Composable
internal fun PanelHandle(pull: PanelPull) {
  val label = tr(if (pull.isUp) S.collapse else S.expand)
  Box(
    Modifier.fillMaxWidth().clickable { pull.go(!pull.isUp) }.semantics { contentDescription = label }.testTag("editor-handle").padding(top = 8.dp, bottom = 6.dp),
    Alignment.Center,
  ) { Spacer(Modifier.size(32.dp, 4.dp).background(OnPhoto.content.copy(alpha = .4f), CircleShape)) }
}

/** Something to know that takes one line: a tap shows the [whole] of it, and a swipe to either side puts it away. */
@Composable
internal fun ShortNote(short: String, whole: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
  val policy = LocalMotionPolicy.current
  val scope = rememberCoroutineScope()
  var isOpen by rememberSaveable { mutableStateOf(false) }
  var aside by remember { mutableFloatStateOf(0f) }
  var width by remember { mutableFloatStateOf(1f) }
  val fling = with(LocalDensity.current) { FLING.dp.toPx() }
  val drag = rememberDraggableState { aside += it }
  val close = tr(S.close)
  Row(
    modifier.fillMaxWidth().onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
      .offset { IntOffset(aside.roundToInt(), 0) }.alpha(1f - (abs(aside) / width).coerceAtMost(1f))
      .draggable(drag, Orientation.Horizontal, onDragStopped = { velocity ->
        val isAway = abs(aside) > width * .4f || abs(velocity) > fling && velocity * aside > 0
        scope.launch {
          animate(aside, if (!isAway) 0f else if (aside < 0) -width else width, velocity, policy.movement(Spring.Photo)) { value, _ -> aside = value }
          if (isAway) onDismiss()
        }
      })
      .clickable { isOpen = !isOpen }
      .semantics(mergeDescendants = true) {
        contentDescription = whole
        liveRegion = LiveRegionMode.Polite
        customActions = listOf(CustomAccessibilityAction(close) { onDismiss(); true })
      }
      .heightIn(min = 40.dp).padding(vertical = 8.dp).then(if (policy.reduced) Modifier else Modifier.animateContentSize()),
    Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
  ) {
    Icon(StatusIcons.Info, null, Modifier.size(18.dp), tint = OnPhoto.content.copy(alpha = .7f))
    Text(
      if (isOpen) whole else short, Modifier.weight(1f), color = OnPhoto.content, style = MaterialTheme.typography.bodyMedium,
      maxLines = if (isOpen) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
    )
    Icon(StatusIcons.ExpandMore, null, Modifier.size(18.dp).rotate(if (isOpen) 180f else 0f), tint = OnPhoto.content.copy(alpha = .7f))
  }
}
