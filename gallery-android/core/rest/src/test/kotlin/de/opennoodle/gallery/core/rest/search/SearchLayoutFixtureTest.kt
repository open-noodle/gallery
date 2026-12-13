package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.testing.FixtureCase
import de.opennoodle.gallery.testing.Fixtures
import de.opennoodle.gallery.testing.SuiteRunner
import de.opennoodle.gallery.testing.check
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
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
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File

/** One test per case of `fixtures/search_layout`, the cases of the iOS build's layout and catalogue tests, named by their id. */
@RunWith(Parameterized::class)
class SearchLayoutFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() = SearchLayoutRunner.check(case)

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> {
      val dir = File(requireNotNull(System.getProperty("gallery.fixtures.dir")) { "gallery.fixtures.dir is not set" })
      return Fixtures.load(dir).filter { it.suite == "search_layout" }.flatMap { it.cases.orEmpty() }.also { check(it.isNotEmpty()) }
    }
  }
}

/** Maps a `search_layout` step onto the Kotlin code; the formats are the fixture's notes and `fixtures/README.md`. */
object SearchLayoutRunner : SuiteRunner {
  override val suite = "search_layout"
  override val functions = setOf(
    "pack", "spans", "layout", "landedCentres", "inserting", "gap", "gapDrop", "resized", "autoscroll", "catalogue", "countWithout", "shown",
    "requires",
  )

  private fun id(wire: String) = SearchWidgetId.of(wire) ?: error("no widget '$wire'")

  private fun size(wire: String) = WidgetSize.of(wire) ?: error("no size '$wire'")

  private fun JsonElement.text() = jsonPrimitive.content

  private fun entries(e: JsonElement) = e.jsonArray.map { WidgetEntry(id(it.jsonArray[0].text()), size(it.jsonArray[1].text())) }

  private fun ids(list: Collection<SearchWidgetId>) = JsonArray(list.map { JsonPrimitive(it.wire) })

  private fun pairs(list: List<WidgetEntry>) = JsonArray(list.map { JsonArray(listOf(JsonPrimitive(it.id.wire), JsonPrimitive(it.size.wire))) })

  private fun stored(list: List<SearchLayout.Entry>) = JsonArray(list.map { JsonArray(listOf(JsonPrimitive(it.id), JsonPrimitive(it.size))) })

  private fun strings(list: List<String>) = JsonArray(list.map(::JsonPrimitive))

  /** A whole number as the fixture writes it, so 179.0 is 179. */
  private fun number(d: Double): JsonPrimitive = if (d == Math.rint(d) && Math.abs(d) < 1e15) JsonPrimitive(d.toLong()) else JsonPrimitive(d)

  private fun placed(p: PackedWidget) = "${p.id.wire} ${p.row},${p.column} ${p.columns}x${p.rows}"

  private fun grid(o: JsonObject) = GridGeometry(o.getValue("width").jsonPrimitive.double, o.getValue("columns").jsonPrimitive.int, o.getValue("cell").jsonPrimitive.double, o.getValue("gap").jsonPrimitive.double)

  private fun bool(value: Boolean) = JsonPrimitive(value)

  override fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "pack" -> buildJsonObject {
      put("placed", strings(SearchLayout.pack(entries(input.getValue("entries")), input.getValue("columns").jsonPrimitive.int).map(::placed)))
    }
    "spans" -> buildJsonObject {
      val grid = input.getValue("columns").jsonPrimitive.int
      put("spans", strings(WidgetSize.entries.map { it.span(grid).let { (c, r) -> "${c}x$r" } }))
    }
    "layout" -> layout(input)
    "landedCentres" -> {
      val centres = grid(input.getValue("grid").jsonObject).landedCentres(entries(input.getValue("entries")), input.getValue("lifted").jsonPrimitive.int)
      buildJsonObject {
        when ((input["only"] as? JsonPrimitive)?.content) {
          "x" -> put("x", JsonArray(centres.map { number(it.x) }))
          else -> put("centres", JsonArray(centres.map { JsonArray(listOf(number(it.x), number(it.y))) }))
        }
      }
    }
    "inserting" -> buildJsonObject {
      put("ids", ids(SearchLayout.inserting(entries(input.getValue("entries")), input.getValue("lifted").jsonPrimitive.int, input.getValue("at").jsonPrimitive.int).map { it.id }))
    }
    "gap" -> {
      val gap = GapChooser(input.getValue("at").jsonPrimitive.int, input.getValue("lead").jsonPrimitive.double, input.getValue("delay").jsonPrimitive.double)
      val moved = mutableListOf<JsonElement>()
      val index = mutableListOf<JsonElement>()
      for (u in input.getValue("updates").jsonArray.map { it.jsonObject }) {
        moved += bool(gap.update(u.getValue("distances").jsonArray.map { it.jsonPrimitive.double }, u.getValue("now").jsonPrimitive.double))
        index += JsonPrimitive(gap.index)
      }
      buildJsonObject {
        put("moved", JsonArray(moved))
        put("index", JsonArray(index))
      }
    }
    "gapDrop" -> {
      val geometry = grid(input.getValue("grid").jsonObject)
      val list = entries(input.getValue("entries"))
      val lifted = input.getValue("lifted").jsonPrimitive.int
      val (x, y) = input.getValue("copy").jsonArray.map { it.jsonPrimitive.double }
      val distances = geometry.landedCentres(list, lifted).map { Math.hypot(it.x - x, it.y - y) }
      val gap = GapChooser(lifted, input.getValue("lead").jsonPrimitive.double, input.getValue("delay").jsonPrimitive.double)
      for (t in input.getValue("times").jsonArray) gap.update(distances, t.jsonPrimitive.double)
      val order = SearchLayout.inserting(list, lifted, gap.index)
      buildJsonObject { put("liftedColumn", SearchLayout.pack(order, geometry.columns).single { it.id == list[lifted].id }.column) }
    }
    "resized" -> {
      val pitch = input.getValue("pitch").jsonArray.map { it.jsonPrimitive.double }
      val size = id(input.getValue("id").text()).descriptor.resized(
        start = size(input.getValue("from").text()),
        current = size(input.getValue("current").text()),
        moved = GridPoint(input.getValue("dx").jsonPrimitive.double, input.getValue("dy").jsonPrimitive.double),
        pitch = GridPoint(pitch[0], pitch[1]),
        grid = input.getValue("columns").jsonPrimitive.int,
        nearRightEdge = input.getValue("nearRightEdge").jsonPrimitive.boolean,
        bias = input.getValue("bias").jsonPrimitive.double,
        room = input["room"]?.jsonPrimitive?.double ?: Double.POSITIVE_INFINITY,
      )
      buildJsonObject { put("size", size.wire) }
    }
    "autoscroll" -> buildJsonObject {
      fun d(key: String) = input.getValue(key).jsonPrimitive.double
      put("speed", number(Autoscroll.speed(d("zone"), d("most"), d("finger"), d("top"), d("bottom"))))
    }
    "catalogue" -> buildJsonObject {
      for (ask in input.getValue("ask").jsonArray.map { it.text() }) {
        val value: JsonElement = when (ask) {
          "ids" -> ids(SearchWidgetId.entries)
          "sizeNameKeys" -> strings(WidgetSize.entries.map { it.nameKey })
          "sizeSpans" -> strings(WidgetSize.entries.map { "${it.columns}x${it.rows}" })
          "sizes" -> JsonObject(
            SearchWidget.all.associate { w ->
              w.id.wire to buildJsonObject {
                put("offered", strings(w.sizes.map { it.wire }))
                put("default", w.defaultSize.wire)
              }
            },
          )
          "defaultLayout" -> pairs(SearchWidget.defaultLayout)
          "defaultQuick" -> ids(SearchWidget.defaultQuick)
          "introducedHidden" -> ids(SearchWidget.all.filter { it.introduced == SearchWidget.Introduced.Hidden }.map { it.id })
          "adjustable" -> ids(SearchWidget.all.filter { it.adjustable }.map { it.id })
          "waitingForLists" -> ids(SearchWidget.all.filter { it.options(Options()) == null }.map { it.id })
          else -> error("no catalogue fact '$ask'")
        }
        put(ask, value)
      }
    }
    "countWithout" -> {
      val options = Options(
        months = input["months"]?.jsonArray?.map { m -> m.jsonArray.map { it.jsonPrimitive.int }.let { MonthCount(it[0], it[1], it[2]) } },
        mediaTypes = input["mediaTypes"]?.jsonArray?.map { t ->
          val kind = SearchKind.entries.single { it.name.equals(t.jsonArray[0].text(), ignoreCase = true) }
          MediaTypeOption(kind, t.jsonArray[1].jsonPrimitive.int)
        },
      )
      buildJsonObject { put("counts", JsonArray(SearchWidget.all.map { w -> w.countWithout(options)?.let(::JsonPrimitive) ?: JsonNull })) }
    }
    "shown" -> {
      check(input.getValue("server").text() == "stock" && input.getValue("scope").text() == "photos") { "only stock Immich on Photos is defined" }
      val asked = input["ids"]?.jsonArray?.map { id(it.text()) } ?: SearchWidgetId.entries
      buildJsonObject { put("ids", ids(SearchState().widgets(asked, SearchScope.Photos(), SearchCapabilities.Stock, Options.Unsupported, null).map { it.id })) }
    }
    "requires" -> {
      val widget = id(input.getValue("id").text()).descriptor
      buildJsonObject {
        put("stock", widget.requires(SearchCapabilities.Stock))
        put("gallery", widget.requires(SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true)))
      }
    }
    else -> error("no function $fn")
  }

  private fun layout(input: JsonObject): JsonElement {
    val text = (input["text"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
    val introducedHidden = input["introducedHidden"]?.jsonArray?.map { id(it.text()) }.orEmpty().toSet()
    val catalogue = (input["catalogue"]?.jsonArray?.map { id(it.text()) } ?: SearchWidgetId.entries).map { id ->
      id.descriptor.let { if (id in introducedHidden) it.copy(introduced = SearchWidget.Introduced.Hidden) else it }
    }
    val gated = input["gated"]?.jsonArray?.map { id(it.text()) }.orEmpty().toSet()
    val shown: (SearchWidgetId) -> Boolean = { it !in gated }
    var layout = SearchLayout.read(text, catalogue)
    val results = input.getValue("ops").jsonArray.map { it.jsonObject }.map { op ->
      fun opId() = id(op.getValue("id").text())
      fun limit(list: List<JsonElement>) = JsonArray(op["limit"]?.jsonPrimitive?.int?.let(list::take) ?: list)
      fun changed(next: SearchLayout?): JsonElement {
        if (next != null) layout = next
        return bool(next != null)
      }
      when (val name = op.getValue("op").text()) {
        "readable" -> bool(layout.isReadable)
        "edited" -> bool(layout.isEdited)
        "drawn" -> limit(pairs(layout.drawn(shown)))
        "drawnIds" -> limit(ids(layout.drawn(shown).map { it.id }))
        "drawnHas" -> bool(layout.drawn(shown).any { it.id == opId() })
        "drawnFirst" -> pairs(layout.drawn(shown).take(1)).single()
        "drawnLast" -> pairs(layout.drawn(shown).takeLast(1)).single()
        "hiddenIds" -> ids(layout.hiddenIds(shown))
        "quickIds" -> ids(layout.quickIds)
        "quickDrawn" -> ids(layout.quickDrawn(shown))
        "storedQuick" -> strings(layout.quick)
        "isQuickFull" -> bool(layout.isQuickFull(shown))
        "isNew" -> ids(SearchWidgetId.entries.filter { it in layout.isNew })
        "toStore" -> layout.toStore?.let(::JsonPrimitive) ?: JsonNull
        "text" -> JsonPrimitive(layout.text)
        "stored" -> buildJsonObject {
          put("widgets", stored(layout.widgets))
          put("hidden", strings(layout.hidden))
          put("quick", strings(layout.quick))
        }
        "packed" -> limit(SearchLayout.pack(layout.drawn(shown)).map { JsonPrimitive(placed(it)) })
        "inPackedOrder" -> stored(layout.inPackedOrder(isShown = shown).widgets)
        "position" -> layout.position(opId(), shown)?.let { JsonArray(listOf(JsonPrimitive(it.index), JsonPrimitive(it.count))) } ?: JsonNull
        "roundTrips" -> SearchLayout.read(layout.toStore).let { bool(it.widgets == layout.widgets && it.hidden == layout.hidden && it.quick == layout.quick) }
        "markEdited" -> JsonNull.also { layout = layout.copy(isEdited = true) }
        "move" -> JsonNull.also { layout = layout.move(opId(), op.getValue("to").jsonPrimitive.int, isShown = shown) }
        "resize" -> JsonNull.also { layout = layout.resize(opId(), size(op.getValue("size").text()), isShown = shown) }
        "stepSize" -> layout.nextSize(opId(), shown).let { next ->
          layout = layout.resize(opId(), next, isShown = shown)
          JsonPrimitive(next.wire)
        }
        "hide" -> JsonNull.also { layout = layout.hide(opId(), isShown = shown) }
        "restore" -> JsonNull.also { layout = layout.restore(opId(), isShown = shown) }
        "reset" -> JsonNull.also { layout = layout.reset() }
        "addQuick" -> changed(layout.addQuick(opId(), shown))
        "removeQuick" -> JsonNull.also { layout = layout.removeQuick(opId()) }
        "moveQuick" -> JsonNull.also { layout = layout.moveQuick(opId(), op.getValue("to").jsonPrimitive.int, shown) }
        "moveEarlier" -> changed(layout.moveEarlier(opId(), isShown = shown))
        "moveLater" -> changed(layout.moveLater(opId(), isShown = shown))
        "moveToStart" -> changed(layout.moveToStart(opId(), isShown = shown))
        "moveToEnd" -> changed(layout.moveToEnd(opId(), isShown = shown))
        else -> error("no layout op '$name'")
      }
    }
    return buildJsonObject { put("results", JsonArray(results)) }
  }
}
