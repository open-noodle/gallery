package de.opennoodle.gallery.testing

import de.opennoodle.gallery.core.model.create.CollageSize
import de.opennoodle.gallery.core.model.create.CreationLook
import de.opennoodle.gallery.core.model.create.CreationMake
import de.opennoodle.gallery.core.model.create.CreationPicture
import de.opennoodle.gallery.core.model.create.CreationWhen
import de.opennoodle.gallery.core.model.create.Flipbook
import de.opennoodle.gallery.core.model.create.Gif
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.Base64

/** Replays `fixtures/creations`, which the web exports: how a creation is laid out and coloured. */
object CreationsRunner : SuiteRunner {
  override val suite = "creations"
  override val functions = setOf("applyLook", "designOf", "encodeGif", "flipbookOrder", "flipbookSize", "makesFor")
  override val supportedTags = setOf("fork")

  private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.contentOrNull

  private fun sizes(input: JsonObject) = input.getValue("photos").jsonArray.map { photo ->
    val (width, height) = photo.jsonArray.map { it.jsonPrimitive.double }
    CollageSize(width, height)
  }

  private fun numbers(values: List<Int>) = JsonArray(values.map(::JsonPrimitive))

  override fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "applyLook" -> {
      // The cases hold red, green, blue and alpha; Android packs them with the alpha first.
      val pixels = input.getValue("pixels").jsonArray.map { it.jsonPrimitive.int }.chunked(4)
        .map { (red, green, blue, alpha) -> (alpha shl 24) or (red shl 16) or (green shl 8) or blue }.toIntArray()
      CreationLook.entries.first { it.id == input.text("look") }.apply(pixels)
      numbers(pixels.flatMap { listOf(it shr 16 and 0xFF, it shr 8 and 0xFF, it and 0xFF, it ushr 24) })
    }
    "designOf" -> {
      val make = CreationMake.entries.first { it.id == input.text("make") }
      val (design, order) = checkNotNull(CreationPicture(make, CreationLook.None, emptyList(), input.text("place")).design(sizes(input)))
      buildJsonObject {
        put("layout", design.layout.id)
        put("ratio", Math.round(design.ratio * 1000))
        put("gap", design.gap.toInt())
        put("background", "#%06x".format(design.background))
        put("title", design.title)
        put("order", numbers(order))
      }
    }
    "encodeGif" -> {
      val width = input.getValue("width").jsonPrimitive.int
      val frames = input.getValue("frames").jsonArray.map { frame ->
        val pixels = frame.jsonArray.map { it.jsonPrimitive.int }.toIntArray()
        Gif.Image(width, pixels.size / width, pixels)
      }
      JsonPrimitive(Base64.getEncoder().encodeToString(Gif.file(frames, Flipbook.order(frames.size), input.getValue("delay").jsonPrimitive.int)))
    }
    "flipbookOrder" -> numbers(Flipbook.order(input.getValue("count").jsonPrimitive.int))
    "flipbookSize" -> JsonArray(sizes(input).map { size -> numbers(Flipbook.size(size).toList()) })
    "makesFor" -> JsonArray(CreationMake.of(CreationWhen.entries.first { it.id == input.text("when") }).map { JsonPrimitive(it.id) })
    else -> error("unknown function $fn")
  }
}
