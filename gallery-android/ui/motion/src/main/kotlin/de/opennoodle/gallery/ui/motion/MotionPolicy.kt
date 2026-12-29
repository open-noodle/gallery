package de.opennoodle.gallery.ui.motion

import android.provider.Settings
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.infiniteRepeatable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * Decides what moves. With Android's "Remove animations" movement ends at once and fades stay, as [Duration.Quick].
 * Tracking a finger is not an animation and always stays.
 */
class MotionPolicy(val reduced: Boolean) {
  /**
   * Position, size, rotation, and anything else that travels. [visible] is the smallest difference that is seen, such as a pixel: that near
   * to its goal the movement is over. Without it, a spring goes on for hundredths of one.
   */
  fun <T> movement(spring: Spring, visible: T? = null): FiniteAnimationSpec<T> = if (reduced) snap() else spring.spec(visible)

  fun <T> movement(duration: Duration): FiniteAnimationSpec<T> = if (reduced) snap() else duration.spec()

  /** Opacity and color. Run it in [fading], or the system's animation scale of 0 removes it. */
  fun <T> fade(): FiniteAnimationSpec<T> = if (reduced) Duration.Quick.spec() else Spring.Fade.spec()

  /** A fade of a given length: [Duration.PageFade], [Duration.Wave]. */
  fun <T> fade(duration: Duration): FiniteAnimationSpec<T> =
    (if (reduced && duration > Duration.Quick) Duration.Quick else duration).spec()

  /**
   * The Gallery mark swirling into the Library's dates and back (iOS `Motion.swirl`), eased in and out. With less motion it is
   * a fade. Run it in [fading].
   */
  fun <T> swirl(): FiniteAnimationSpec<T> = if (reduced) Duration.Quick.spec() else tween(SWIRL_MILLIS, easing = EaseInOut)

  /**
   * The mark coming back at the top, which has to be at once (an ease-in made it wait about half a second
   * before a petal showed): shorter, and fast at the start. With less motion the same fade.
   */
  fun <T> swirlHome(): FiniteAnimationSpec<T> = if (reduced) Duration.Quick.spec() else tween(SWIRL_HOME_MILLIS, easing = EaseOutCubic)

  /**
   * A band of light passing over a loading grid, again and again ([SHIMMER_MILLIS], linear: the grid eases it). None under
   * reduced motion.
   */
  fun <T> shimmer(): InfiniteRepeatableSpec<T>? = if (reduced) null else infiniteRepeatable(tween(SHIMMER_MILLIS, easing = LinearEasing))

  /** Compose multiplies every duration by the system's animation scale, which is 0 here; this puts it back to 1. */
  suspend fun <T> fading(block: suspend CoroutineScope.() -> T): T =
    if (reduced) withContext(FullSpeed, block) else coroutineScope(block)

  private object FullSpeed : MotionDurationScale {
    override val scaleFactor get() = 1f
  }

  companion object {
    val Full = MotionPolicy(reduced = false)
    val Reduced = MotionPolicy(reduced = true)
  }
}

val LocalMotionPolicy = compositionLocalOf { MotionPolicy.Full }

/** Provides the policy and follows the system setting while the screen is up. */
@Composable
fun ProvideMotionPolicy(content: @Composable () -> Unit) {
  val context = LocalContext.current
  val resolver = context.contentResolver
  fun read() = MotionPolicy(Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f)
  var policy by remember { mutableStateOf(read()) }
  DisposableEffect(resolver) {
    val observer = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
      override fun onChange(selfChange: Boolean) {
        policy = read()
      }
    }
    resolver.registerContentObserver(
      Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
      false,
      observer,
    )
    onDispose { resolver.unregisterContentObserver(observer) }
  }
  CompositionLocalProvider(LocalMotionPolicy provides policy, content = content)
}
