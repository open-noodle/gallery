package de.opennoodle.gallery.testing

import de.opennoodle.gallery.core.model.grid.GridEntry
import de.opennoodle.gallery.core.model.grid.GridGeometry
import de.opennoodle.gallery.core.model.grid.GridId
import de.opennoodle.gallery.core.model.grid.GridSpacing
import de.opennoodle.gallery.core.model.grid.GridIds
import de.opennoodle.gallery.core.model.grid.GridWidget
import de.opennoodle.gallery.core.model.grid.PackedGridItem
import de.opennoodle.gallery.core.model.grid.WidgetGridLayout
import de.opennoodle.gallery.core.model.grid.WidgetSize
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File

/**
 * Replays `fixtures/widget_grid`: the widget grid's engine (#1425), shared by the Filters and Collections pages, as the iOS build's
 * `WidgetGridFixtureTests` does. Ids come from the file's `catalogue` dataset; numbers compare to 1e-9 ([sameJson]).
 */
object WidgetGridRunner : SuiteRunner {
  override val suite = "widget_grid"
  override val functions = setOf("pack", "layout", "drawnSize", "spans", "rowTops", "frames", "landedCentres", "geometry", "spacingTops", "spacingColumns")

  /** The fixture's widgets: a few letters, and `pin:` followed by any text. */
  data class Cell(override val wire: String, override val grid: GridWidget) : GridId {
    companion object : GridIds<Cell> {
      private val catalogue: Map<String, GridWidget> by lazy {
        val root = Json.parseToJsonElement(File(Suites.fixturesDir, "widget_grid/widget_grid.json").readText()).jsonObject
        root.getValue("datasets").jsonObject.getValue("catalogue").jsonObject.mapValues { (_, w) ->
          val o = w.jsonObject
          fun size(e: JsonElement) = WidgetSize.of(e.jsonPrimitive.content) ?: error("no size $e")
          GridWidget(
            sizes = o.getValue("sizes").jsonArray.map(::size),
            defaultSize = size(o.getValue("default")),
            removal = if (o["removal"]?.jsonPrimitive?.content == "remove") GridWidget.Removal.Remove else GridWidget.Removal.Hide,
            bands = o.getValue("bands").jsonArray.map(::size).toSet(),
            name = "x",
            icon = "x",
          )
        }
      }

      override fun of(wire: String): Cell? = when {
        wire != "pin:" && wire in catalogue -> Cell(wire, catalogue.getValue(wire))
        wire.startsWith("pin:") && wire.length > 4 -> catalogue["pin:"]?.let { Cell(wire, it) }
        else -> null
      }
    }
  }

  private val all: (Cell) -> Boolean = { true }

  private fun cell(wire: String) = Cell.of(wire) ?: error("no widget '$wire'")

  private fun size(wire: String) = WidgetSize.of(wire) ?: error("no size '$wire'")

  private fun entries(e: JsonElement) = e.jsonArray.map { GridEntry(cell(it.jsonArray[0].jsonPrimitive.content), size(it.jsonArray[1].jsonPrimitive.content)) }

  private fun stored(e: JsonElement) = e.jsonArray.map { WidgetGridLayout.Entry(it.jsonArray[0].jsonPrimitive.content, it.jsonArray[1].jsonPrimitive.content) }

  private fun strings(list: List<String>) = JsonArray(list.map(::JsonPrimitive))

  private fun numbers(list: List<Double>) = JsonArray(list.map(::JsonPrimitive))

  private fun placed(packed: List<PackedGridItem<Cell>>) =
    strings(packed.map { "${it.id.wire} ${it.row},${it.column} ${it.columns}x${it.rows}${if (it.isBand) " band" else ""}" })

  /** `"id row,column CxR[ band]"`. */
  private fun item(text: String): PackedGridItem<Cell> {
    val parts = text.split(" ")
    val (row, column) = parts[1].split(",").map(String::toInt)
    val (w, h) = parts[2].split("x").map(String::toInt)
    return PackedGridItem(cell(parts[0]), WidgetSize.Tile, row, column, w, h, isBand = parts.size > 3)
  }

  private fun geometry(input: JsonObject): GridGeometry {
    val g = input.getValue("grid").jsonArray.map { it.jsonPrimitive.double }
    return GridGeometry(g[0], g[1].toInt(), g[2], g[3], input["rowHeights"]?.jsonArray?.map { it.jsonPrimitive.double }.orEmpty())
  }

  override fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "pack" -> buildJsonObject { put("placed", placed(WidgetGridLayout.pack(entries(input.getValue("entries")), input.getValue("columns").jsonPrimitive.int))) }
    "layout" -> layout(input)
    "drawnSize" -> buildJsonObject { put("size", cell(input.getValue("id").jsonPrimitive.content).grid.drawnSize(input.getValue("stored").jsonPrimitive.content).wire) }
    "spans" -> buildJsonObject {
      val grid = input.getValue("columns").jsonPrimitive.int
      put("spans", strings(WidgetSize.entries.map { it.span(grid).let { (c, r) -> "${c}x$r" } }))
    }
    "rowTops" -> buildJsonObject { put("tops", numbers(geometry(input).rowTops)) }
    "frames" -> buildJsonObject {
      val g = geometry(input)
      put("frames", JsonArray(input.getValue("items").jsonArray.map { item(it.jsonPrimitive.content) }.map { p -> numbers(listOf(g.origin(p).x, g.origin(p).y, g.size(p).x, g.size(p).y)) }))
    }
    "landedCentres" -> buildJsonObject {
      val heights = input["bandHeights"]?.jsonObject.orEmpty().entries.associate { (k, v) -> cell(k) to v.jsonPrimitive.double }
      val centres = geometry(input).landedCentres(entries(input.getValue("entries")), input.getValue("lifted").jsonPrimitive.int, heights)
      put("centres", JsonArray(centres.map { numbers(listOf(it.x, it.y)) }))
    }
    "geometry" -> {
      val g = geometry(input)
      val list = entries(input.getValue("entries"))
      val values = linkedMapOf<String, JsonElement>()
      for (p in WidgetGridLayout.pack(list, g.columns)) {
        val o = g.origin(p)
        val s = g.size(p)
        val c = g.centre(p)
        values["frame ${p.id.wire}"] = numbers(listOf(o.x, o.y, s.x, s.y, c.x, c.y))
      }
      for (lifted in input.getValue("lifted").jsonArray.map { it.jsonPrimitive.int }) {
        values["landed $lifted"] = numbers(g.landedCentres(list, lifted).flatMap { listOf(it.x, it.y) })
      }
      values["pitch"] = numbers(listOf(g.pitchX, g.pitchY))
      buildJsonObject { put("values", JsonObject(values)) }
    }
    "spacingTops" -> buildJsonObject {
      val tops = spacing(input).tops(input.getValue("heights").jsonArray.map { it.jsonPrimitive.double }, input.getValue("isBand").jsonArray.map { it.jsonPrimitive.boolean })
      put("tops", numbers(tops))
    }
    "spacingColumns" -> buildJsonObject {
      val s = spacing(input)
      val width = input.getValue("width").jsonPrimitive.double
      put("cells", JsonArray(input.getValue("cells").jsonArray.map { c ->
        val (column, columns, of) = c.jsonArray.map { it.jsonPrimitive.int }
        numbers(listOf(s.x(column, of, width), s.width(columns, of, width)))
      }))
      put("bandX", s.bandX)
      put("bandWidth", s.bandWidth(width))
    }
    else -> error("no function $fn")
  }

  /** `{cell, gap, bandGap, lead, inset}`. */
  private fun spacing(input: JsonObject): GridSpacing {
    val o = input.getValue("spacing").jsonObject
    fun n(key: String) = o.getValue(key).jsonPrimitive.double
    return GridSpacing(n("cell"), n("gap"), n("bandGap"), n("lead"), n("inset"))
  }

  private fun layout(input: JsonObject): JsonElement {
    var layout = WidgetGridLayout(Cell, stored(input.getValue("widgets")), input["hidden"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty())
    val results = input.getValue("ops").jsonArray.map { it.jsonObject }.map { op ->
      val columns = op["columns"]?.jsonPrimitive?.int ?: 4
      fun id() = cell(op.getValue("id").jsonPrimitive.content)
      fun moved(next: WidgetGridLayout<Cell>?): JsonElement {
        if (next != null) layout = next
        return JsonPrimitive(next != null)
      }
      fun edit(next: WidgetGridLayout<Cell>): JsonElement {
        layout = next
        return JsonNull
      }
      when (val name = op.getValue("op").jsonPrimitive.content) {
        "drawn" -> strings(layout.drawn(all).map { "${it.id.wire}:${it.size.wire}" })
        "ids" -> strings(layout.drawn(all).map { it.id.wire })
        "stored" -> JsonArray(layout.widgets.map { strings(listOf(it.id, it.size)) })
        "hidden" -> strings(layout.hidden)
        "hiddenIds" -> strings(layout.hiddenIds(all).map { it.wire })
        "edited" -> JsonPrimitive(layout.isEdited)
        "packed" -> placed(WidgetGridLayout.pack(layout.drawn(all), columns))
        "inPackedOrder" -> strings(layout.inPackedOrder(columns, all).widgets.map { it.id })
        "position" -> layout.position(id(), all)?.let { JsonArray(listOf(JsonPrimitive(it.index), JsonPrimitive(it.count))) } ?: JsonNull
        "nextSize" -> JsonPrimitive(layout.nextSize(id(), all).wire)
        "moveEarlier" -> moved(layout.moveEarlier(id(), columns, all))
        "moveLater" -> moved(layout.moveLater(id(), columns, all))
        "moveToStart" -> moved(layout.moveToStart(id(), columns, all))
        "moveToEnd" -> moved(layout.moveToEnd(id(), columns, all))
        "move" -> edit(layout.move(id(), op.getValue("to").jsonPrimitive.int, columns, all))
        "resize" -> edit(layout.resize(id(), size(op.getValue("size").jsonPrimitive.content), columns, all))
        "hide" -> edit(layout.hide(id(), columns, all))
        "restore" -> edit(layout.restore(id(), columns, all))
        "insert" -> edit(layout.insert(id(), size(op.getValue("size").jsonPrimitive.content), op.getValue("at").jsonPrimitive.int, columns, all))
        "remove" -> edit(layout.remove(id(), columns, all))
        "arrange" -> edit(layout.arrange(entries(op.getValue("order")), columns, all))
        "reset" -> edit(layout.reset(stored(op.getValue("defaults")), op["defaultsHidden"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()))
        else -> error("no op $name")
      }
    }
    return buildJsonObject { put("results", JsonArray(results)) }
  }
}

/** Equal JSON, numbers to a billionth (the fixture's rule for geometry); object key order ignored. */
fun sameJson(a: JsonElement, b: JsonElement): Boolean = when {
  a is JsonObject && b is JsonObject -> a.keys == b.keys && a.keys.all { sameJson(a.getValue(it), b.getValue(it)) }
  a is JsonArray && b is JsonArray -> a.size == b.size && a.indices.all { sameJson(a[it], b[it]) }
  a is JsonPrimitive && b is JsonPrimitive && !a.isString && !b.isString && a.doubleOrNull != null && b.doubleOrNull != null ->
    Math.abs(a.double - b.double) < 1e-9
  else -> a == b
}

/** [check] with numbers to a billionth. */
fun SuiteRunner.checkClose(case: FixtureCase) {
  case.steps.forEachIndexed { index, step ->
    val actual = run(step.fn, step.input)
    if (!sameJson(actual, step.expected)) {
      throw AssertionError("'${case.id}' step $index ${step.fn} (${case.file})\n  input:    ${step.input}\n  expected: ${step.expected}\n  actual:   $actual")
    }
  }
}
