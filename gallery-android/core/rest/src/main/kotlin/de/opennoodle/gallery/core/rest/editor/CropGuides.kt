package de.opennoodle.gallery.core.rest.editor

import kotlin.math.max

/** The lines that can lie over a crop (`web/src/lib/gallery/edit/crop-guides.ts`). */
enum class CropGuide(val wire: String) {
  Thirds("thirds"), Golden("golden"), Squares("squares"), Center("center"), Diagonal("diagonal"), Triangle("triangle"), Spiral("spiral"),
  None("none"),
  ;

  /** The guides that look different when they are turned over. */
  val canTurn: Boolean get() = this == Triangle || this == Spiral

  /** This guide on a crop of that size. */
  fun steps(width: Double, height: Double): List<GuideStep> = if (width <= 0 || height <= 0) emptyList() else when (this) {
    None -> emptyList()
    Thirds -> both(width, height, 1.0 / 3, 2.0 / 3)
    Golden -> both(width, height, 1 - SECTION, SECTION)
    Center -> both(width, height, 0.5)
    Squares -> buildList {
      // Counted from the middle, so that a horizon in the centre meets a line.
      val side = max(width, height) / 12
      var x = (width / 2) % side
      while (x < width) {
        addAll(line(x, 0.0, x, height))
        x += side
      }
      var y = (height / 2) % side
      while (y < height) {
        addAll(line(0.0, y, width, y))
        y += side
      }
    }
    Diagonal -> line(0.0, 0.0, width, height) + line(width, 0.0, 0.0, height) + listOf(
      GuideStep.Move(width / 2, 0.0), GuideStep.Line(width, height / 2), GuideStep.Line(width / 2, height), GuideStep.Line(0.0, height / 2),
      GuideStep.Close,
    )
    Triangle -> {
      // Where a line from the other corners meets the diagonal at a right angle.
      val part = width * width / (width * width + height * height)
      line(0.0, height, width, 0.0) + line(0.0, 0.0, (1 - part) * width, part * height) + line(width, height, part * width, (1 - part) * height)
    }
    Spiral -> spiral(width, height)
  }

  private companion object {
    const val SECTION = 0.618

    fun line(x1: Double, y1: Double, x2: Double, y2: Double) = listOf(GuideStep.Move(x1, y1), GuideStep.Line(x2, y2))

    /** Lines across and down at some parts of the crop. */
    fun both(width: Double, height: Double, vararg parts: Double) =
      parts.flatMap { line(it * width, 0.0, it * width, height) + line(0.0, it * height, width, it * height) }

    /** Stretched to the crop: each quarter turn fills the larger part of what is left. */
    fun spiral(width: Double, height: Double): List<GuideStep> = buildList {
      val rest = 1 - SECTION
      var x = 0.0
      var y = 0.0
      var across = width
      var down = height
      add(GuideStep.Move(0.0, height))
      repeat(2) {
        add(GuideStep.Arc(x + across * SECTION, y))
        x += across * SECTION
        across *= rest
        add(GuideStep.Arc(x + across, y + down * SECTION))
        y += down * SECTION
        down *= rest
        add(GuideStep.Arc(x + across * rest, y + down))
        across *= rest
        add(GuideStep.Arc(x, y + down * rest))
        down *= rest
      }
    }
  }
}

sealed interface GuideStep {
  data class Move(val x: Double, val y: Double) : GuideStep

  data class Line(val x: Double, val y: Double) : GuideStep

  /** A quarter of an ellipse, clockwise. The first of a guide leaves upwards, the next one sideways, and so on in turn. */
  data class Arc(val x: Double, val y: Double) : GuideStep

  data object Close : GuideStep
}

/** Which guide somebody likes and how it lies, kept on the device. [turn] is 0 to 3: mirrored across with an odd one, down from two on. */
data class CropGuideChoice(val guide: CropGuide = CropGuide.Thirds, val turn: Int = 0) {
  val text: String get() = "${guide.wire} $turn"

  fun turned() = copy(turn = (turn + 1) % 4)

  /** The lines over a crop: thirds only while it is moved, and squares to compare with while the photo is straightened. */
  fun shown(isMoving: Boolean, isStraightening: Boolean): CropGuide = when {
    guide != CropGuide.Thirds && guide != CropGuide.None -> guide
    isStraightening -> CropGuide.Squares
    guide == CropGuide.Thirds && isMoving -> CropGuide.Thirds
    else -> CropGuide.None
  }

  companion object {
    /** What cannot be read, as from a later version, is the default. */
    fun of(text: String?): CropGuideChoice {
      val parts = text.orEmpty().split(' ')
      val guide = CropGuide.entries.firstOrNull { it.wire == parts.first() } ?: return CropGuideChoice()
      return CropGuideChoice(guide, parts.getOrNull(1)?.toIntOrNull()?.takeIf { it in 0..3 } ?: 0)
    }
  }
}
