package de.opennoodle.gallery.ui.timeline

/**
 * The rows on screen between three photos a row and one a row at its own shape (iOS `MorphRows`). Each row is one frame. While
 * they stretch, every row is as tall as the pinched photo's; then the photo in the pinched photo's column gives way to the one
 * that one a row has there, inside that frame, which does not change; and only after that does the frame go to where one a row
 * has that photo, at its shape. So no photo is ever seen behind another one's edges.
 */
class MorphRows {
  var count = 0
    private set

  /** The row of the three-a-row grid; the section is -1 where that has no row any more. */
  val section = IntArray(MOST)
  val row = IntArray(MOST)

  /** The photo one a row has there, or -1. */
  val photo = IntArray(MOST)

  /** The row's frame down the screen. */
  val top = FloatArray(MOST)
  val tall = FloatArray(MOST)

  /** How far the photos that come have faded in, 0 to 1. */
  var fade = 0f
    private set

  /** [f]: 0 at one a row, 1 at three. Down the screen a level's content is at its y + content * its scale. */
  fun set(near: GridLayout, far: GridLayout, anchor: Int, f: Float, nearY: Double, nearScale: Float, farY: Double, farScale: Float, height: Int) {
    count = 0
    fade = ((HAND_OVER - f) / (HAND_OVER - FADED)).coerceIn(0f, 1f)
    val land = GridModel.smooth((1 - f / FADED).coerceIn(0f, 1f))
    val farTall = far.cell * farScale
    val atSection = far.sectionOf(anchor)
    val atRow = far.slot(anchor) / far.cols
    // Down from the pinched photo, then up.
    for (turn in 0..1) {
      val way = 1 - 2 * turn
      var s = atSection
      var r = atRow
      var p = anchor
      var farTop = farY + far.rowTop(s, r) * farScale
      var nearTop = nearY + near.top(p) * nearScale
      var nearTall = near.cellHeight(p) * nearScale
      while (count < MOST) {
        val y = (farTop + (nearTop - farTop) * land).toFloat()
        val h = farTall + (nearTall - farTall) * land
        if (if (way > 0) y > height else y + h < 0) break
        // The pinched photo's row is met going down.
        if (way > 0 || p != anchor) {
          section[count] = s
          row[count] = r
          photo[count] = if (p in 0 until near.size) p else -1
          top[count] = y
          tall[count] = h
          count++
        }
        if (s >= 0) {
          r += way
          if (r < 0) {
            s--
            if (s >= 0) r = far.rows(s) - 1
          } else if (r >= far.rows(s)) {
            s = if (s + 1 < far.sections) s + 1 else -1
            r = 0
          }
        }
        p += way
        val isPhoto = p in 0 until near.size
        if (s < 0 && !isPhoto) break
        // Past an end of either grid its rows go on as they were.
        farTop = if (s >= 0) farY + far.rowTop(s, r) * farScale else farTop + way * far.pitch * farScale
        val before = nearTop
        val beforeTall = nearTall
        nearTall = (if (isPhoto) near.cellHeight(p) else near.cell) * nearScale
        nearTop = when {
          isPhoto -> nearY + near.top(p) * nearScale
          way > 0 -> before + beforeTall + near.gap * nearScale
          else -> before - near.gap * nearScale - nearTall
        }
      }
    }
  }

  companion object {
    /** The share of the way, at the one-a-row end, in which the photos around the pinched one give way to those of one a row. */
    const val HAND_OVER = .3f

    /** Where they have: from here on the frames go to the shapes of the photos now in them. */
    const val FADED = .12f

    /** More rows than any screen has. */
    private const val MOST = 128
  }
}
