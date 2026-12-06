package de.opennoodle.gallery.ui.timeline

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** For tests: the density a loading grid draws its squares at, and whether light passes over them. Not read out. */
val SkeletonLevel = SemanticsPropertyKey<Int>("SkeletonLevel")
val SkeletonLight = SemanticsPropertyKey<Boolean>("SkeletonLight")

/**
 * Where photos will be, while nothing is known of them yet (iOS `GridSkeleton`): squares at [level], the density the photos will
 * come at, with the grid's columns, gaps and corners, from [head] down. A slanted band of light passes over them from the leading
 * top to the trailing bottom, again and again, so that a long load does not look stuck (owner, 2026-12-06). Still under reduced
 * motion. A start that takes a moment shows nothing first, rather than two things.
 */
@Composable
fun GridSkeleton(level: Int, modifier: Modifier = Modifier, head: Dp = 0.dp) {
  val policy = LocalMotionPolicy.current
  var isOn by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    delay(Duration.Slow.millis / 2L)
    isOn = true
  }
  val shown = animateFloatAsState(if (isOn) 1f else 0f, policy.fade(Duration.Base), label = "skeleton")
  val shimmer = policy.shimmer<Float>()
  val phase = if (shimmer == null) null else rememberInfiniteTransition("shimmer").animateFloat(0f, 1f, shimmer, "light")
  SkeletonCells(level, head, phase?.let { { it.value } }, modifier.graphicsLayer { alpha = shown.value })
}

/** The squares, and the light at [light] of its way across (0 to 1), read where drawn; none without it. */
@Composable
internal fun SkeletonCells(level: Int, head: Dp, light: (() -> Float)?, modifier: Modifier = Modifier) {
  val ground = MaterialTheme.colorScheme.surfaceContainerHigh
  // Lighter than the squares in light and in dark.
  val glow = MaterialTheme.colorScheme.surfaceBright.copy(alpha = .9f)
  val none = glow.copy(alpha = 0f)
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  Spacer(
    modifier.fillMaxSize()
      .clearAndSetSemantics {
        this[SkeletonLevel] = level
        this[SkeletonLight] = light != null
      }
      .drawWithCache {
        val dp = density
        val width = size.width
        val columns = Levels.columns(level, width.roundToInt(), dp)
        val gap = Levels.gap(level, dp)
        val cell = (width - gap * (columns - 1)) / columns
        val corner = CornerRadius(Levels.radius(cell, dp))
        val top = head.toPx()
        val squares = Path()
        var y = top
        while (y < size.height) {
          for (k in 0 until columns) {
            val x = k * (cell + gap)
            squares.addRoundRect(RoundRect(x, y, x + cell, y + cell, corner))
          }
          y += cell + gap
        }
        onDrawBehind {
          drawPath(squares, ground)
          val t = light?.invoke() ?: return@onDrawBehind
          // Eased in and out, from before the first square to past the last.
          val e = t * t * (3 - 2 * t)
          val mid = -BAND + e * (1 + 2 * BAND)
          fun at(x: Float) = x.coerceIn(0f, 1f)
          val brush = Brush.linearGradient(
            0f to none, at(mid - BAND / 2) to none, at(mid) to glow, at(mid + BAND / 2) to none, 1f to none,
            start = Offset(if (rtl) width else 0f, top), end = Offset(if (rtl) 0f else width, top + width),
          )
          drawPath(squares, brush)
        }
      },
  )
}

/** The width of the band of light, of the way across. */
private const val BAND = .35f
