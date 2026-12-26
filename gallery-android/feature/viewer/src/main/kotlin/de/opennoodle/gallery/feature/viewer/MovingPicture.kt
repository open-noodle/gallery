package de.opennoodle.gallery.feature.viewer

import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.graphics.withSave
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import kotlin.math.max
import kotlin.math.roundToInt

/** A photo that moves by itself, a GIF or an animated WebP, drawn in place of its still picture once it is there. */
@Stable
internal class MovingPicture : Drawable.Callback {
  private val main = Handler(Looper.getMainLooper())
  private val frame = mutableIntStateOf(0)

  var drawable by mutableStateOf<AnimatedImageDrawable?>(null)
    private set

  fun show(new: AnimatedImageDrawable) {
    // The drawable holds on to this weakly; the page has it.
    new.callback = this
    new.setBounds(0, 0, new.intrinsicWidth, new.intrinsicHeight)
    drawable = new
  }

  /** It covers [dst], cut to its shape like the still picture. False while there is none. Drawn again for each of its frames. */
  fun draw(canvas: Canvas, dst: RectF, alpha: Float): Boolean {
    val picture = drawable ?: return false
    frame.intValue
    val opacity = (255 * alpha).roundToInt()
    // Setting it asks to be drawn again.
    if (picture.alpha != opacity) picture.alpha = opacity
    val scale = max(dst.width() / picture.intrinsicWidth, dst.height() / picture.intrinsicHeight)
    canvas.withSave {
      clipRect(dst)
      translate(dst.centerX() - picture.intrinsicWidth * scale / 2, dst.centerY() - picture.intrinsicHeight * scale / 2)
      scale(scale, scale)
      picture.draw(this)
    }
    return true
  }

  override fun invalidateDrawable(who: Drawable) {
    frame.intValue++
  }

  override fun scheduleDrawable(who: Drawable, what: Runnable, at: Long) {
    main.postAtTime(what, who, at)
  }

  override fun unscheduleDrawable(who: Drawable, what: Runnable) = main.removeCallbacks(what, who)
}

/**
 * Loaded when its page has come to rest ([isAtRest]), and playing while it is: the ones beside it stand still where they were. Who
 * wants less motion sees the still picture, as the web shows it.
 */
@Composable
internal fun rememberMovingPicture(pictures: ViewerPictures, photo: AssetDetails?, side: () -> Int, isAtRest: Boolean, online: Boolean): MovingPicture {
  val moving = remember(photo?.ref, photo?.contentVersion) { MovingPicture() }
  val plays = isAtRest && photo?.isAnimated == true && !LocalMotionPolicy.current.reduced
  // One that could not be had is tried again when the network comes.
  if (photo != null && plays && moving.drawable == null) LaunchedEffect(moving, online) { orNull { pictures.animation(photo, side()) }?.let(moving::show) }
  val drawable = moving.drawable
  if (plays && drawable != null) DisposableEffect(drawable) {
    drawable.start()
    onDispose { drawable.stop() }
  }
  return moving
}
