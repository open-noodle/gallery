package de.opennoodle.gallery.testing

import de.opennoodle.gallery.core.model.create.Collage
import de.opennoodle.gallery.core.model.create.CollageBox
import de.opennoodle.gallery.core.model.create.CollageFrame
import de.opennoodle.gallery.core.model.create.CollageLayout
import de.opennoodle.gallery.core.model.create.CollageLine
import de.opennoodle.gallery.core.model.create.CollagePage
import de.opennoodle.gallery.core.model.create.CollageSize
import de.opennoodle.gallery.core.model.create.CollageTitlePlace
import de.opennoodle.gallery.core.model.create.CollageView
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Replays `fixtures/collage`, which the web exports: lengths in thousandths of a page unit, views in millionths, as whole numbers. */
object CollageRunner : SuiteRunner {
  override val suite = "collage"
  override val functions = setOf("getFrames", "getLines", "titleBox", "cropFor", "dragView", "arrange", "suggestLayout")
  override val supportedTags = setOf("fork")

  private fun JsonObject.numbers(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.double }

  private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.double

  private fun page(input: JsonObject) = input.getValue("page").jsonObject.let {
    CollagePage(
      it.number("ratio"), it.number("gap"), it.getValue("hasTitle").jsonPrimitive.boolean,
      it["titlePlace"]?.jsonPrimitive?.content.let { id -> CollageTitlePlace.entries.find { place -> place.id == id } ?: CollageTitlePlace.Below },
      it["titleSize"]?.jsonPrimitive?.double ?: Collage.TITLE_START,
      it["cuts"]?.jsonObject.orEmpty().mapValues { (_, at) -> at.jsonPrimitive.double },
    )
  }

  // A layout of a later version is drawn as the first one, as on the web.
  private fun layout(input: JsonObject) =
    input.getValue("layout").jsonPrimitive.content.let { id -> CollageLayout.entries.find { it.id == id } ?: CollageLayout.Grid1 }

  private fun size(numbers: List<Double>) = CollageSize(numbers[0], numbers[1])

  private fun sizes(input: JsonObject) =
    input.getValue("photos").jsonArray.map { photo -> size(photo.jsonArray.map { it.jsonPrimitive.double }) }

  private fun frame(input: JsonObject) = input.getValue("frame").jsonObject.let {
    val (x, y, width, height) = it.numbers("box")
    CollageFrame(CollageBox(x, y, width, height), turn = it["turn"]?.jsonPrimitive?.double ?: 0.0)
  }

  private fun view(input: JsonObject) = input.numbers("view").let { (x, y, zoom) -> CollageView(x, y, zoom) }

  private fun whole(scale: Int, vararg values: Double) = JsonArray(values.map { JsonPrimitive(Math.round(it * scale)) })

  private fun wire(box: CollageBox) = whole(1000, box.x, box.y, box.width, box.height)

  private fun wire(order: List<Int>) = JsonArray(order.map(::JsonPrimitive))

  private fun wire(frame: CollageFrame) = buildJsonObject {
    put("box", wire(frame.box))
    if (frame.turn != 0.0) put("turn", frame.turn.toInt())
    if (frame.isRound) put("isRound", true)
    if (frame.isSquare) put("isSquare", true)
    frame.paper?.let { put("paper", whole(1000, it.edge, it.bottom)) }
    frame.outline?.let { put("outline", JsonArray(it.map { point -> whole(1000, point.x, point.y) })) }
    frame.rim?.let { put("rim", Math.round(it * 1000)) }
  }

  private fun wire(line: CollageLine) = buildJsonObject {
    put("id", line.id)
    put("axis", line.axis.id)
    put("parts", whole(1_000_000, line.at, line.start, line.min, line.max))
    put("length", Math.round(line.length * 1000))
    put("box", wire(line.box))
  }

  override fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "getFrames" -> JsonArray(Collage.frames(layout(input), input.getValue("count").jsonPrimitive.int, page(input)).map(::wire))
    "getLines" -> JsonArray(Collage.lines(layout(input), input.getValue("count").jsonPrimitive.int, page(input)).map(::wire))
    "titleBox" -> wire((if ("page" in input) page(input) else CollagePage(input.number("ratio"), 0.0, true)).titleBox)
    "cropFor" -> wire(Collage.crop(size(input.numbers("photo")), frame(input).box, view(input)))
    "dragView" -> {
      val (dx, dy) = input.numbers("by")
      Collage.drag(size(input.numbers("photo")), frame(input), view(input), dx, dy).let { whole(1_000_000, it.x, it.y, it.zoom) }
    }
    "arrange" -> sizes(input).let { wire(Collage.arrange(it, Collage.frames(layout(input), it.size, page(input))).first) }
    "suggestLayout" -> {
      val (layout, order) = Collage.suggest(sizes(input), page(input))
      buildJsonObject {
        put("layout", layout.id)
        put("order", wire(order))
      }
    }
    else -> error("unknown function $fn")
  }
}
