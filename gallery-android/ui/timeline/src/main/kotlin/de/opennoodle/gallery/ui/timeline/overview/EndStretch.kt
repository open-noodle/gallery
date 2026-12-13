package de.opennoodle.gallery.ui.timeline.overview

import android.content.Context
import android.graphics.Canvas
import android.graphics.RenderNode
import android.os.Build
import android.widget.EdgeEffect
import androidx.annotation.RequiresApi
import kotlin.math.E
import kotlin.math.exp

/**
 * Android's stretch at an end of a list: its pull, its release, its spring. Only how it is drawn is ours: the platform draws the
 * whole page into a buffer and bends that, which takes the phone's GPU about two frames, and large photos show the bending no better
 * than a scale of the drawing that is there anyway. Before Android 12 it is the platform's glow.
 */
internal class EndStretch(context: Context) {
  val effect = EdgeEffect(context)
  private val aside = RenderNode("stretch")
  private var width = 0
  private var height = 0

  val isFinished: Boolean get() = effect.isFinished

  fun size(width: Int, height: Int) {
    this.width = width
    this.height = height
    effect.setSize(width, height)
  }

  /** What the content is scaled by, away from this end. Call it once a frame: it moves the effect on. 1 where it glows instead. */
  fun advance(): Float {
    if (effect.isFinished || Build.VERSION.SDK_INT < Build.VERSION_CODES.S || width == 0 || height == 0) return 1f
    return stretched()
  }

  @RequiresApi(Build.VERSION_CODES.S)
  private fun stretched(): Float {
    // It moves on when it is drawn, so it is drawn into something nobody sees.
    val canvas = aside.beginRecording(1, 1)
    try {
      effect.draw(canvas)
    } finally {
      aside.endRecording()
    }
    return scale(effect.distance)
  }

  /** True while it has to be drawn again. */
  fun paintGlow(canvas: Canvas): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S && !effect.isFinished && effect.draw(canvas)

  companion object {
    /** The platform's own curve (`EdgeEffect.dampStretchVector`). */
    fun scale(distance: Float): Float = 1 + LINEAR * distance + EXPONENTIAL * (1 - exp(-distance * (E / REACH)).toFloat())

    private const val LINEAR = .016f
    private const val EXPONENTIAL = .016f
    private const val REACH = .33
  }
}
