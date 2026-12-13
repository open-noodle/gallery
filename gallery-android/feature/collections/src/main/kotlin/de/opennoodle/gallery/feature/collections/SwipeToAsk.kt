package de.opennoodle.gallery.feature.collections

import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A row that is pulled aside to be deleted. It is under the finger, asks when let go beyond [threshold] of its width, and comes back
 * either way: it leaves when the server has deleted it. [both]: to either side, else only towards the start.
 */
@Composable
internal fun SwipeToAsk(enabled: Boolean, shape: Shape, threshold: Float, both: Boolean, onAsk: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
  val policy = LocalMotionPolicy.current
  val haptics = LocalHaptics.current
  val scope = rememberCoroutineScope()
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val ask by rememberUpdatedState(onAsk)
  // Set as the finger moves; a recoil moves it on from there.
  var pull by remember { mutableFloatStateOf(0f) }
  var recoil by remember { mutableStateOf<Job?>(null) }
  var width by remember { mutableIntStateOf(0) }
  var beyond by remember { mutableStateOf(false) }
  val toLeft by remember { derivedStateOf { pull < 0 } }
  fun bounded(x: Float) = when {
    both -> x
    rtl -> x.coerceAtLeast(0f)
    else -> x.coerceAtMost(0f)
  }
  val drag = rememberDraggableState { by ->
    pull = bounded(pull + by)
    val now = width > 0 && abs(pull) > width * threshold
    if (now != beyond) {
      beyond = now
      haptics.play(if (now) Haptic.ThresholdOn else Haptic.ThresholdOff)
    }
  }
  Box(modifier.onSizeChanged { width = it.width }) {
    Box(
      Modifier.matchParentSize().graphicsLayer { alpha = if (pull == 0f) 0f else 1f }.clip(shape).background(MaterialTheme.colorScheme.errorContainer).padding(horizontal = 24.dp),
      // Where the row has made room.
      if (toLeft != rtl) Alignment.CenterEnd else Alignment.CenterStart,
    ) { Icon(CollectionIcons.Delete, null, tint = MaterialTheme.colorScheme.onErrorContainer) }
    Box(
      Modifier.absoluteOffset { IntOffset(pull.roundToInt(), 0) }.draggable(
        drag, Orientation.Horizontal, enabled,
        onDragStarted = { recoil?.cancel() },
        onDragStopped = { velocity ->
          if (beyond) ask()
          beyond = false
          recoil = scope.launch { animate(pull, 0f, velocity, policy.movement(Spring.Recoil)) { x, _ -> pull = x } }
        },
      ),
    ) { content() }
  }
}
