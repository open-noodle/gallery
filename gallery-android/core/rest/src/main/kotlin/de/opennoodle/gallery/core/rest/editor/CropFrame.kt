package de.opennoodle.gallery.core.rest.editor

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** The shapes a crop may be held to, width to height as the photo is seen (`aspect_ratios.dart`, in its order). */
@Serializable
enum class CropRatio(val width: Int = 0, val height: Int = 0) {
  Free, Original, Square(1, 1), Wide16x9(16, 9), Wide3x2(3, 2), Wide7x5(7, 5), Wide4x3(4, 3), Tall9x16(9, 16), Tall2x3(2, 3), Tall5x7(5, 7),
  Tall3x4(3, 4),
  ;

  /** Width over height as seen, null when free. [shown] is the photo's own as seen. */
  fun value(shown: Double): Double? = when (this) {
    Free -> null
    Original -> shown
    else -> width.toDouble() / height
  }

  /** The same shape after a quarter turn. */
  val turned: CropRatio get() = entries.firstOrNull { it.width == height && it.height == width && it != Free && it != Original } ?: this
}

/** A rectangle in pixels of the photo as it is seen. */
data class Frame(val left: Double, val top: Double, val right: Double, val bottom: Double) {
  val width get() = right - left
  val height get() = bottom - top
  val centerX get() = (left + right) / 2
  val centerY get() = (top + bottom) / 2
}

/** What a finger holds: a corner, a side, or the whole frame. In the photo as seen, so left is left on the screen. */
enum class Grip(val moveLeft: Boolean = false, val moveTop: Boolean = false, val moveRight: Boolean = false, val moveBottom: Boolean = false) {
  TopLeft(moveLeft = true, moveTop = true), Top(moveTop = true), TopRight(moveTop = true, moveRight = true), Right(moveRight = true),
  BottomRight(moveRight = true, moveBottom = true), Bottom(moveBottom = true), BottomLeft(moveLeft = true, moveBottom = true), Left(moveLeft = true),
  Whole,
  ;

  val isCorner: Boolean get() = (moveLeft || moveRight) && (moveTop || moveBottom)
}

/**
 * The crop as it is seen and moved: [crop] of the unedited photo of [size], seen in [orientation], [ratio] its shape. Everything
 * here is in pixels of the photo as seen, so a frame dragged by a finger is the same in every orientation. Pure.
 */
data class CropFrame(val size: PhotoSize, val orientation: Orientation, val crop: CropBox, val ratio: CropRatio) {
  val shownWidth: Double get() = (if (orientation.isTurnedSideways) size.height else size.width).toDouble()
  val shownHeight: Double get() = (if (orientation.isTurnedSideways) size.width else size.height).toDouble()

  /** The smallest side a crop may have: some pixels, and never more than the photo has. */
  val minSide: Double get() = min(MIN_SIDE_PX, min(shownWidth, shownHeight))

  val frame: Frame
    get() = crop.shown(orientation).let { Frame(it.left * shownWidth, it.top * shownHeight, it.right * shownWidth, it.bottom * shownHeight) }

  fun with(frame: Frame): CropBox =
    CropBox(frame.left / shownWidth, frame.top / shownHeight, frame.right / shownWidth, frame.bottom / shownHeight).unedited(orientation)

  /** [grip] moved by ([dx], [dy]) pixels from [start], within the photo, never smaller than [minSide], and of [ratio]. */
  fun dragged(start: Frame, grip: Grip, dx: Double, dy: Double): CropBox {
    if (grip == Grip.Whole) {
      val x = (start.left + dx).coerceIn(0.0, shownWidth - start.width)
      val y = (start.top + dy).coerceIn(0.0, shownHeight - start.height)
      return with(Frame(x, y, x + start.width, y + start.height))
    }
    val shape = ratio.value(shownWidth / shownHeight) ?: return with(free(start, grip, dx, dy))
    return with(if (grip.isCorner) corner(start, grip, dx, dy, shape) else side(start, grip, dx, dy, shape))
  }

  /** The box between two places a finger was at, in any direction and at least [least] pixels each way, within the photo. */
  fun drawn(fromX: Double, fromY: Double, toX: Double, toY: Double, least: Double): CropBox {
    fun side(from: Double, to: Double, all: Double): Pair<Double, Double> {
      val start = from.coerceIn(0.0, all)
      val end = to.coerceIn(0.0, all)
      val length = max(abs(end - start), max(least, minSide)).coerceAtMost(all)
      return (if (end < start) start - length else start).coerceIn(0.0, all - length) to length
    }
    val (left, width) = side(fromX, toX, shownWidth)
    val (top, height) = side(fromY, toY, shownHeight)
    return with(Frame(left, top, left + width, top + height))
  }

  private fun free(start: Frame, grip: Grip, dx: Double, dy: Double): Frame {
    val min = minSide
    var (l, t, r, b) = listOf(start.left, start.top, start.right, start.bottom)
    if (grip.moveLeft) l = (l + dx).coerceIn(0.0, r - min)
    if (grip.moveRight) r = (r + dx).coerceIn(l + min, shownWidth)
    if (grip.moveTop) t = (t + dy).coerceIn(0.0, b - min)
    if (grip.moveBottom) b = (b + dy).coerceIn(t + min, shownHeight)
    return Frame(l, t, r, b)
  }

  /** The opposite corner stays; the larger of the two movements decides the size. */
  private fun corner(start: Frame, grip: Grip, dx: Double, dy: Double, shape: Double): Frame {
    val anchorX = if (grip.moveLeft) start.right else start.left
    val anchorY = if (grip.moveTop) start.bottom else start.top
    val x = (if (grip.moveLeft) start.left else start.right) + dx
    val y = (if (grip.moveTop) start.top else start.bottom) + dy
    val roomX = if (grip.moveLeft) anchorX else shownWidth - anchorX
    val roomY = if (grip.moveTop) anchorY else shownHeight - anchorY
    val wanted = max(abs(x - anchorX), abs(y - anchorY) * shape)
    val width = fitted(wanted, shape, roomX, roomY)
    val height = width / shape
    val left = if (grip.moveLeft) anchorX - width else anchorX
    val top = if (grip.moveTop) anchorY - height else anchorY
    return Frame(left, top, left + width, top + height)
  }

  /** The opposite side stays, and the frame grows to both sides along it, around its middle. */
  private fun side(start: Frame, grip: Grip, dx: Double, dy: Double, shape: Double): Frame {
    return if (grip.moveLeft || grip.moveRight) {
      val anchor = if (grip.moveLeft) start.right else start.left
      val wanted = abs((if (grip.moveLeft) start.left + dx else start.right + dx) - anchor)
      val roomY = 2 * min(start.centerY, shownHeight - start.centerY)
      val width = fitted(wanted, shape, if (grip.moveLeft) anchor else shownWidth - anchor, roomY)
      val left = if (grip.moveLeft) anchor - width else anchor
      Frame(left, start.centerY - width / shape / 2, left + width, start.centerY + width / shape / 2)
    } else {
      val anchor = if (grip.moveTop) start.bottom else start.top
      val wanted = abs((if (grip.moveTop) start.top + dy else start.bottom + dy) - anchor) * shape
      val roomX = 2 * min(start.centerX, shownWidth - start.centerX)
      val width = fitted(wanted, shape, roomX, if (grip.moveTop) anchor else shownHeight - anchor)
      val height = width / shape
      val top = if (grip.moveTop) anchor - height else anchor
      Frame(start.centerX - width / 2, top, start.centerX + width / 2, top + height)
    }
  }

  /** A width of [shape] that is at least the smallest and fits [roomX] by [roomY]. */
  private fun fitted(wanted: Double, shape: Double, roomX: Double, roomY: Double): Double {
    val most = min(roomX, roomY * shape)
    val least = min(max(minSide, minSide * shape), most)
    return wanted.coerceIn(least, most)
  }

  /**
   * Held to [to] from now on (`EditorProvider.setAspectRatio`): the largest frame of that shape around the same middle that is no
   * longer than the frame was on its longer side, moved into the photo where it would leave it.
   */
  fun shaped(to: CropRatio): CropFrame {
    val shape = to.value(shownWidth / shownHeight) ?: return copy(ratio = to)
    val now = frame
    val longest = max(now.width, now.height)
    var width = min(longest, longest * shape)
    // Within the photo.
    width = min(width, min(shownWidth, shownHeight * shape))
    val height = width / shape
    val left = (now.centerX - width / 2).coerceIn(0.0, shownWidth - width)
    val top = (now.centerY - height / 2).coerceIn(0.0, shownHeight - height)
    return CropFrame(size, orientation, with(Frame(left, top, left + width, top + height)), to)
  }

  companion object {
    const val MIN_SIDE_PX = 32.0
  }
}
