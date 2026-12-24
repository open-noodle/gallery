package de.opennoodle.gallery.core.model.viewer

import kotlin.math.max

/**
 * The page of a picture and its details, which scrolls as one piece: the picture in the middle of the window, its details right below it.
 * [window] and [picture] are their heights, the picture's as it fits the window, in a unit of which [dp] make one dp. The numbers are the
 * Flutter app's (`asset_page.widget.dart`, `scroll_extensions.dart`); `fixtures/details_page` holds both native apps to them.
 */
data class DetailsPage(val window: Float, val picture: Float, val dp: Float = 1f) {
  /** The details lie over this much of the picture's lower edge, so that no black shows in their round corners. */
  val overlap: Float get() = OVERLAP * dp

  /** Where the details begin on the page. */
  val begin: Float = (window + picture) / 2 - overlap

  /** How far the page is scrolled where it rests with its details open: they begin a third of the way down the window. */
  val stop: Float = max(begin - window / 3, LEAST_STOP * dp)

  /** The least height of the details, so that the page can be scrolled to [stop]. */
  val least: Float = window - begin + stop

  /**
   * Where the page comes to rest when it is let go at [at] with [speed], a second, above 0 further into the details: 0 the picture, or
   * [stop]. Null: it goes on like any list, which would come to rest at [end].
   */
  fun rest(at: Float, speed: Float, end: Float): Float? = when {
    isOpen(at) && isOpen(end) -> null
    speed > FAST * dp -> stop
    speed < -FAST * dp -> if (isOpen(at)) stop else 0f
    at < NEAR * dp -> 0f
    else -> stop
  }

  /** At its stop or further. A position is whole pixels, so it may be a little less than the stop itself. */
  fun isOpen(at: Float): Boolean = at > stop - dp

  private companion object {
    const val OVERLAP = 24f
    const val LEAST_STOP = 60f
    const val FAST = 700f
    const val NEAR = 30f
  }
}
