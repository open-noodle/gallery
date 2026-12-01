package de.opennoodle.gallery.ui.timeline.overview

import android.graphics.Bitmap
import de.opennoodle.gallery.core.image.Tiles

/**
 * The photos on the cards of Years or of Months: one per list, because each lets go of what itself no longer shows. Outlives the
 * view, which comes and goes with the window; whoever made it closes it. Main thread.
 */
class OverviewTiles(budget: Long = BUDGET, make: (onReady: () -> Unit) -> Tiles<Bitmap>) : AutoCloseable {
  /** Any thread. */
  @Volatile internal var onReady: () -> Unit = {}
  internal val tiles: Tiles<Bitmap> = make { onReady() }.also { it.budget = budget }

  override fun close() = tiles.close()

  companion object {
    /** A screen of cards and what comes next, at the most columns there are. */
    const val BUDGET = 64L shl 20
  }
}
