package de.opennoodle.gallery.ui.timeline

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max

/** The densities of the grid, the largest photos first. */
object Levels {
  // The furthest has tiles half the size of the one before, as on iOS (`Density.cells`).
  private val cellDp = floatArrayOf(190f, 132f, 100f, 60f, 36f, 22f, 11f)
  private val periods = arrayOf(Period.Day, Period.Day, Period.Day, Period.Month, Period.Month, Period.Year, Period.Year)

  /** Headings above small photos are small, or there is more heading than photos. */
  private val dayHeadings = floatArrayOf(58f, 58f, 58f, 48f, 38f, 34f, 34f)

  val count: Int get() = cellDp.size
  val last: Int get() = cellDp.size - 1

  /** From here on whole blocks of rows are one picture: a texture per photo is more than a GPU has time for. */
  const val PAGED = 3

  /** Where nobody has chosen. */
  const val START = 2

  /** Photos this large are touched one by one, and found one by one by a screen reader. */
  const val TOUCHED = 3

  /**
   * Always odd, so that zooming in and out keeps the middle column in the middle (owner, 2026-12-04): on a phone 1, 3, 5, 7, 11,
   * 15 and 37; a wider window has as many more as it is wider, rounded to the nearest odd number.
   */
  fun columns(level: Int, width: Int, dp: Float): Int {
    val phone = phoneColumns[level]
    val wider = phone * max(1f, width / dp / PHONE_WIDTH_DP)
    return max(phone, 2 * floor(wider / 2).toInt() + 1)
  }

  private val phoneColumns = intArrayOf(1, 3, 5, 7, 11, 15, 37)

  /** Up to this width a window is a phone and has the phone's columns. */
  private const val PHONE_WIDTH_DP = 430f

  /**
   * Where a tap zooms to from a level whose photos are too small to open (iOS `GridView.tapZooms`): the densest goes one level in,
   * to fifteen a row on a phone, and that one to three a row. Null where a tap opens the photo.
   */
  fun tapZooms(level: Int): Int? = when (level) {
    last -> last - 1
    last - 1 -> 1
    else -> null
  }

  fun gap(level: Int, dp: Float): Float = if (level >= 4) dp else 2.5f * dp

  /** The corners of a photo [cell] pixels wide: square when small, 8 dp from 108 dp. */
  fun radius(cell: Float, dp: Float): Float = ((cell / dp - 48f) / 60f).coerceIn(0f, 1f) * 8 * dp

  fun period(level: Int): Period = periods[level]

  fun headingHeight(level: Int, period: Period, dp: Float): Float = when (period) {
    Period.Day -> dayHeadings[level]
    Period.Month -> 64f
    Period.Year -> 92f
  } * dp

  const val YEAR_GAP_DP = 68f

  /** The density "tiles per row" (2 to 6) means, on the phone width the setting was made for. */
  fun of(tilesPerRow: Int): Int {
    val cell = ln(PHONE_DP / tilesPerRow)
    return (0..PAGED).minBy { abs(ln(cellDp[it]) - cell) }
  }

  private const val PHONE_DP = 400f
}

/**
 * The density a grid opens at (iOS `TimelineModel.openingDensity`): the one last settled on in any grid while the app runs, or
 * before any, the one kept in the settings (owner, 2026-12-06: albums and spaces opened far out after Photos had been zoomed in).
 */
object OpeningLevel {
  @Volatile private var last: Int? = null

  fun of(kept: Int?): Int? = last ?: kept

  /** A grid came to rest at [level] after a zoom. */
  fun settled(level: Int) {
    last = level
  }

  /** As at the start of the app. For tests. */
  fun forget() {
    last = null
  }
}

/** What the user chose about the grid. */
data class GridStyle(
  /** Days have headings at the levels with large photos. Otherwise the grid is filled. */
  val dayHeadings: Boolean = false,
  /** A photo here and there reads better by month than as one row per day. */
  val sparse: Boolean = false,
)

/**
 * The size of the view and what lies over it, in pixels. [head] is room for a header and what belongs above the first photo: of
 * it [lane] rides on the photos, the rest is the header's.
 */
data class GridMetrics(
  val width: Int,
  val height: Int,
  val dp: Float,
  val topInset: Float = 0f,
  val bottomInset: Float = 0f,
  val head: Float = 0f,
  val foot: Float = 0f,
  val rtl: Boolean = false,
  /** Headings have room for text this much larger. */
  val textScale: Float = 1f,
  val lane: Float = 0f,
) {
  /** Where the header ends, and the photos begin once they are scrolled under it. */
  val photosFrom: Float get() = topInset + head - lane

  /** Where the bar begins. */
  val photosTo: Float get() = height - bottomInset - foot

  /** Photos are read from below the header, not from behind it. */
  val readFrom: Float get() = topInset + minOf(head, 84 * dp)
}
