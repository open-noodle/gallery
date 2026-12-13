package de.opennoodle.gallery.ui.design.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp

/**
 * The Gallery mark, the same in light and dark, at the start of every tab's first page. At [shown] 1 it is whole; towards 0 it
 * swirls into its centre, petal after petal, turning as it goes (iOS `SwirlingMark`). [turns] false, for less motion: the
 * petals only fade. Decoration: a screen reader hears what stands beside it.
 */
@Composable
fun GalleryMark(modifier: Modifier = Modifier, shown: Float = 1f, turns: Boolean = true) {
  Canvas(modifier.clearAndSetSemantics { }) { drawGalleryMark(shown, turns) }
}

/** The mark in the middle of the draw scope, as large as it fits. */
fun DrawScope.drawGalleryMark(shown: Float = 1f, turns: Boolean = true) {
  val p = shown.coerceIn(0f, 1f)
  if (p <= 0f) return
  val side = minOf(size.width, size.height)
  val centre = Offset(Logo.SIZE / 2, Logo.SIZE / 2)
  withTransform({
    translate((size.width - side) / 2, (size.height - side) / 2)
    scale(side / Logo.SIZE, pivot = Offset.Zero)
  }) {
    rotate(Swirl.turn(p, turns), centre) {
      Logo.petals.forEachIndexed { i, petal ->
        val pose = Swirl.petal(i, p, turns)
        if (pose.alpha > 0f) rotate(pose.degrees, centre) { scale(pose.scale, centre) { drawPath(petal.path, petal.color, pose.alpha) } }
      }
    }
  }
}

/** One side of the mark wherever it stands. */
val GalleryMarkSide = 32.dp

/** How the mark swirls, and what stands in its place: iOS `GalleryMark.swift` and `LogoOrDates`, value for value. */
object Swirl {
  class Pose(val scale: Float, val degrees: Float, val alpha: Float)

  /** Each petal goes a little after the one before it, and all are gone at 0. */
  fun petal(index: Int, shown: Float, turns: Boolean = true): Pose {
    val p = shown.coerceIn(0f, 1f)
    val lag = index * .08f
    val q = ((p - lag * (1 - p)) / (1 - lag * (1 - p))).coerceIn(0f, 1f)
    val eased = smooth(q)
    return if (turns) Pose(.05f + .95f * eased, (1 - eased) * (140 + index * 25), minOf(1f, eased * 2.2f)) else Pose(1f, 0f, eased)
  }

  /** The whole mark turns as it goes. */
  fun turn(shown: Float, turns: Boolean = true): Float = if (turns) (1 - shown.coerceIn(0f, 1f)) * 120 else 0f

  /** Of one value from the mark (1) to the dates (0): the mark plays over the upper part, from [MARK_FROM]. */
  fun mark(shown: Float): Float = ((shown - MARK_FROM) / (1 - MARK_FROM)).coerceIn(0f, 1f)

  /** The dates over the lower part, to [DATES_TO], eased out: visible at once, settling slowly. */
  fun dates(shown: Float): Float {
    val d = ((DATES_TO - shown) / DATES_TO).coerceIn(0f, 1f)
    return 1 - (1 - d) * (1 - d)
  }

  /** The tab's name leaves first, the way the dates do, while the petals still turn in. */
  fun name(shown: Float): Float = smooth(((mark(shown) - .3f) / .7f).coerceIn(0f, 1f))

  /** The last petals are too small and faint to see before the mark's part ends, so the dates come in just inside it. */
  const val MARK_FROM = .4f
  const val DATES_TO = .66f

  private fun smooth(t: Float) = t * t * (3 - 2 * t)
}
