package de.opennoodle.gallery.ui.design.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** How far a thing gives under the finger (6.3). */
enum class Press(val scale: Float) { Tile(.95f), Card(.96f), Control(.86f) }

/**
 * Gives while held and springs back. A tap too short to see still dips. Inside a scroller a press starts only once the finger
 * rests, which the clickable decides.
 */
@Composable
fun Modifier.pressed(source: InteractionSource, press: Press): Modifier {
  val policy = LocalMotionPolicy.current
  val scale = remember { Animatable(1f) }
  LaunchedEffect(source, policy) {
    var dip: Job? = null
    source.interactions.collect { interaction ->
      when (interaction) {
        is PressInteraction.Press -> dip = launch { if (!policy.reduced) scale.animateTo(press.scale, policy.movement(Duration.Instant)) }
        is PressInteraction.Release -> dip.let { before ->
          dip = launch {
            before?.join()
            scale.animateTo(1f, policy.movement(Spring.Bouncy))
          }
        }
        is PressInteraction.Cancel -> {
          dip?.cancel()
          dip = launch { scale.animateTo(1f, policy.movement(Spring.Bouncy)) }
        }
      }
    }
  }
  return graphicsLayer {
    scaleX = scale.value
    scaleY = scale.value
  }
}
