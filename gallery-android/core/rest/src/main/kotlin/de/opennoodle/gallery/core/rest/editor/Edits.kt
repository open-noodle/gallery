package de.opennoodle.gallery.core.rest.editor

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * How the photo is turned and mirrored, as one of its eight orientations: first mirrored left to right when [mirrored], then
 * turned clockwise by [quarterTurns] quarters. Every list of mirrors and turns comes to one of these, whatever its order, so two
 * lists that look the same compare equal (`editor.utils.dart` `normalizeTransformEdits`).
 */
@Serializable
data class Orientation(val quarterTurns: Int = 0, val mirrored: Boolean = false) {
  init {
    require(quarterTurns in 0..3)
  }

  val isTurnedSideways: Boolean get() = quarterTurns % 2 == 1

  fun turned(quarters: Int) = copy(quarterTurns = Math.floorMod(quarterTurns + quarters, 4))

  /** Mirrored left to right as the photo is seen now, turned or not. */
  fun flippedHorizontally() = Orientation(Math.floorMod(-quarterTurns, 4), !mirrored)

  /** Mirrored top to bottom as the photo is seen now: a horizontal mirror and half a turn. */
  fun flippedVertically() = Orientation(Math.floorMod(2 - quarterTurns, 4), !mirrored)

  /** Where the point ([x], [y]) of the unedited photo, from 0 to 1 each, is seen. */
  fun shown(x: Double, y: Double): Pair<Double, Double> {
    var px = if (mirrored) 1 - x else x
    var py = y
    repeat(quarterTurns) {
      val nx = 1 - py
      py = px
      px = nx
    }
    return px to py
  }

  /** The point of the unedited photo that is seen at ([x], [y]). */
  fun unedited(x: Double, y: Double): Pair<Double, Double> {
    var px = x
    var py = y
    repeat(quarterTurns) {
      val nx = py
      py = 1 - px
      px = nx
    }
    return (if (mirrored) 1 - px else px) to py
  }

  companion object {
    val None = Orientation()
  }
}

/** A part of the unedited photo, each side from 0 to 1. */
@Serializable
data class CropBox(val left: Double = 0.0, val top: Double = 0.0, val right: Double = 1.0, val bottom: Double = 1.0) {
  val width: Double get() = right - left
  val height: Double get() = bottom - top
  val isWhole: Boolean get() = abs(left) < EPSILON && abs(top) < EPSILON && abs(right - 1) < EPSILON && abs(bottom - 1) < EPSILON

  /** The same part, as it is seen in [orientation]. */
  fun shown(orientation: Orientation): CropBox = fromCorners(orientation.shown(left, top), orientation.shown(right, bottom))

  /** The part of the unedited photo that [orientation] shows as this. */
  fun unedited(orientation: Orientation): CropBox = fromCorners(orientation.unedited(left, top), orientation.unedited(right, bottom))

  companion object {
    val Whole = CropBox()
    internal const val EPSILON = 1e-9

    private fun fromCorners(a: Pair<Double, Double>, b: Pair<Double, Double>) =
      CropBox(minOf(a.first, b.first), minOf(a.second, b.second), maxOf(a.first, b.first), maxOf(a.second, b.second))
  }
}

/** The unedited photo's size in pixels, upright: the server's `getDimensions`, which swaps the sides of a photo the EXIF turns. */
data class PhotoSize(val width: Int, val height: Int) {
  companion object {
    /** Null where the server does not know the size, which it then refuses to edit with. */
    fun of(exifWidth: Int?, exifHeight: Int?, orientation: String?): PhotoSize? {
      if (exifWidth == null || exifHeight == null || exifWidth <= 0 || exifHeight <= 0) return null
      val turned = orientation?.trim()?.toDoubleOrNull()?.let { it in TURNED } ?: false
      return if (turned) PhotoSize(exifHeight, exifWidth) else PhotoSize(exifWidth, exifHeight)
    }

    private val TURNED = setOf(5.0, 6.0, 7.0, 8.0, -90.0, 90.0)
  }
}

/** One of the server's edits (`AssetEditActionItemDto`). A kind this app does not know is kept as it came. */
sealed interface EditAction {
  data class Crop(val x: Int, val y: Int, val width: Int, val height: Int) : EditAction

  data class Rotate(val angle: Int) : EditAction

  data class Mirror(val horizontal: Boolean) : EditAction

  /** Of a newer server. Saving would replace it, so the photo's orientation and crop are not offered (see [TransformEdits]). */
  data class Unknown(val action: String) : EditAction

  companion object {
    fun read(action: String, parameters: JsonObject): EditAction = try {
      when (action) {
        "crop" -> Crop(parameters.int("x"), parameters.int("y"), parameters.int("width"), parameters.int("height"))
        "rotate" -> Rotate(parameters.int("angle"))
        "mirror" -> when (parameters["axis"]?.jsonPrimitive?.content) {
          "horizontal" -> Mirror(true)
          "vertical" -> Mirror(false)
          else -> Unknown(action)
        }
        else -> Unknown(action)
      }
    } catch (_: IllegalArgumentException) {
      Unknown(action)
    }

    private fun JsonObject.int(name: String): Int = (get(name) as? JsonPrimitive)?.int ?: throw IllegalArgumentException(name)
  }
}

/** What goes over the wire, in the order the server wants: crop first. Only Immich's three kinds are ever sent. */
fun EditAction.wire(): JsonObject = buildJsonObject {
  when (val edit = this@wire) {
    is EditAction.Crop -> {
      put("action", "crop")
      put("parameters", buildJsonObject { put("x", edit.x); put("y", edit.y); put("width", edit.width); put("height", edit.height) })
    }
    is EditAction.Rotate -> {
      put("action", "rotate")
      put("parameters", buildJsonObject { put("angle", edit.angle) })
    }
    is EditAction.Mirror -> {
      put("action", "mirror")
      put("parameters", buildJsonObject { put("axis", if (edit.horizontal) "horizontal" else "vertical") })
    }
    is EditAction.Unknown -> error("an edit of a kind this app does not know is never sent")
  }
}

/** Crop, mirror and turn of a photo, as the editor holds them. */
@Serializable
data class TransformEdits(val crop: CropBox = CropBox.Whole, val orientation: Orientation = Orientation.None) {
  val isNone: Boolean get() = crop.isWhole && orientation == Orientation.None

  /** The server's list for these, in [size]: crop first, then the mirror, then the turn. Empty: no edits, which is a removal. */
  fun actions(size: PhotoSize): List<EditAction> = buildList {
    val crop = cropOf(crop, size)
    if (crop.width != size.width || crop.height != size.height) add(crop)
    if (orientation.mirrored) add(EditAction.Mirror(horizontal = true))
    if (orientation.quarterTurns != 0) add(EditAction.Rotate(orientation.quarterTurns * 90))
  }

  companion object {
    /**
     * What a list of the server's edits comes to. A crop applies to the unedited photo; mirrors and turns are taken in their order.
     * Null where one is of a kind this app does not know: replacing the list would lose it.
     */
    fun of(actions: List<EditAction>, size: PhotoSize?): TransformEdits? {
      var orientation = Orientation.None
      var crop = CropBox.Whole
      for (action in actions) {
        when (action) {
          is EditAction.Unknown -> return null
          is EditAction.Rotate -> orientation = orientation.turned(Math.floorDiv(action.angle, 90))
          // A mirror applies to what the turns before it have made: horizontal is left to right there.
          is EditAction.Mirror -> orientation = if (action.horizontal) orientation.flippedHorizontally() else orientation.flippedVertically()
          is EditAction.Crop -> crop = size?.let { boxOf(action, it) } ?: crop
        }
      }
      return TransformEdits(crop, orientation)
    }
  }
}

/** The pixels of [box] in [size], within it and at least one wide (`convertRectToCropParameters`, but rounded to the nearest). */
fun cropOf(box: CropBox, size: PhotoSize): EditAction.Crop {
  val x = floor(box.left * size.width + 1e-6).toInt().coerceIn(0, size.width - 1)
  val y = floor(box.top * size.height + 1e-6).toInt().coerceIn(0, size.height - 1)
  val right = (box.right * size.width).roundToInt().coerceIn(x + 1, size.width)
  val bottom = (box.bottom * size.height).roundToInt().coerceIn(y + 1, size.height)
  return EditAction.Crop(x, y, right - x, bottom - y)
}

/** The part of the photo a crop of the server's keeps. */
fun boxOf(crop: EditAction.Crop, size: PhotoSize) = CropBox(
  (crop.x.toDouble() / size.width).coerceIn(0.0, 1.0), (crop.y.toDouble() / size.height).coerceIn(0.0, 1.0),
  ((crop.x + crop.width).toDouble() / size.width).coerceIn(0.0, 1.0), ((crop.y + crop.height).toDouble() / size.height).coerceIn(0.0, 1.0),
)

/**
 * [edits] turned clockwise by [degrees] more (web `mergeRotation`): the crop stays as it was sent, the mirror and the turns become
 * one of each, and a turn that comes to nothing goes. Unlike the web's, a turn listed before a mirror keeps its meaning. Null where
 * one of them is of a kind this app does not know.
 */
fun rotated(edits: List<EditAction>, degrees: Int): List<EditAction>? {
  val orientation = TransformEdits.of(edits, null)?.orientation?.turned(Math.floorDiv(degrees, 90)) ?: return null
  return buildList {
    edits.firstOrNull { it is EditAction.Crop }?.let(::add)
    if (orientation.mirrored) add(EditAction.Mirror(horizontal = true))
    if (orientation.quarterTurns != 0) add(EditAction.Rotate(orientation.quarterTurns * 90))
  }
}
