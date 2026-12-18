package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.model.grid.GridWidget
import de.opennoodle.gallery.core.model.grid.TileFit
import de.opennoodle.gallery.core.model.grid.WidgetSize
import de.opennoodle.gallery.testing.FixtureCase
import de.opennoodle.gallery.testing.Fixtures
import de.opennoodle.gallery.testing.SuiteRunner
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File

/**
 * One test per case of `fixtures/collections_layout`, the cases of the iOS build's Collections layout tests, named by their id. Steps
 * marked `platform: ios` are iOS's rule for untouched Albums and Spaces (each while the bar lacks it); Android runs its own steps
 * (`leadShelf`) and those for both.
 */
@RunWith(Parameterized::class)
class CollectionsLayoutFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() {
    val tags = case.tags - CollectionsLayoutRunner.supportedTags
    assertTrue("'${case.id}' has tags this runner does not handle: $tags", tags.isEmpty())
    val platforms = case.steps.mapNotNull { it.input["platform"]?.jsonPrimitive?.content }.toSet()
    if (platforms.isNotEmpty()) assertTrue("'${case.id}' differs by platform and is not tagged so", "native-differs" in case.tags)
    case.steps.forEachIndexed { index, step ->
      if (step.input["platform"]?.jsonPrimitive?.content.let { it != null && it != "android" }) return@forEachIndexed
      assertTrue("${case.id}: no function ${step.fn}", step.fn in CollectionsLayoutRunner.functions)
      assertEquals("'${case.id}' step $index ${step.fn}\n  input: ${step.input}", step.expected, CollectionsLayoutRunner.run(step.fn, step.input))
    }
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> {
      val dir = File(requireNotNull(System.getProperty("gallery.fixtures.dir")) { "gallery.fixtures.dir is not set" })
      return Fixtures.load(dir).filter { it.suite == "collections_layout" }.flatMap { it.cases.orEmpty() }.also { check(it.isNotEmpty()) }
    }
  }
}

/** The file holds Android steps, so that the lead shelf rule is replayed here and not only assumed. */
class CollectionsLayoutFixtureCoverageTest {
  @Test
  fun `the file has steps for Android`() {
    val steps = CollectionsLayoutFixtureTest.cases().flatMap { it.steps }
    assertTrue(steps.any { it.input["platform"]?.jsonPrimitive?.content == "android" })
  }
}

/** Maps a `collections_layout` step onto the Kotlin code; the formats are in `fixtures/README.md`. */
object CollectionsLayoutRunner : SuiteRunner {
  override val suite = "collections_layout"
  override val functions = setOf("catalogue", "ids", "layoutOf", "layout", "tileFit")
  override val supportedTags = setOf("native-differs")

  private fun strings(list: List<String>) = JsonArray(list.map(::JsonPrimitive))

  private fun JsonElement.text() = jsonPrimitive.content

  private fun texts(e: JsonElement?) = e?.jsonArray?.map { it.text() }.orEmpty()

  private fun widget(w: GridWidget) = buildJsonObject {
    put("sizes", strings(w.sizes.map { it.wire }))
    put("default", w.defaultSize.wire)
    put("bands", strings(w.sizes.filter { w.height(it) == GridWidget.Height.Band }.map { it.wire }))
    put("removal", if (w.removal == GridWidget.Removal.Hide) "hide" else "remove")
    put("introduced", if (w.introduced == GridWidget.Introduced.Shown) "shown" else "hidden")
  }

  override fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "catalogue" -> buildJsonObject {
      put("sections", strings(CollectionsSection.entries.map { it.wire }))
      put("widgets", JsonObject(CollectionsCatalogue.widgets.associate { (id, w) -> id.wire to widget(w) } + ("pin:" to widget(CollectionsCatalogue.pin))))
    }
    "ids" -> buildJsonObject {
      put("ids", JsonArray(texts(input["raw"]).map { raw ->
        when (val id = CollectionsWidgetId.of(raw)) {
          is CollectionsWidgetId.Section -> JsonPrimitive("section ${id.section.wire}")
          is CollectionsWidgetId.Pin -> JsonPrimitive("pin ${id.text}")
          null -> JsonNull
        }
      }))
    }
    "layoutOf" -> buildJsonObject {
      val settings = AppSettings(libraryLayout = input["libraryLayout"]?.text(), libraryLayoutOf = input["libraryLayoutOf"]?.text())
      put("text", settings.layoutOf(input.getValue("owner").text()))
    }
    "layout" -> layout(input)
    "tileFit" -> buildJsonObject {
      fun n(key: String) = input.getValue(key).jsonPrimitive.double
      fun i(key: String) = input.getValue(key).jsonPrimitive.int
      val rows = TileFit.rows(i("count"), i("columns"), i("rows"), n("width"), n("height"), n("gap"), n("aspect"), input.getValue("stretch").jsonPrimitive.boolean,
        input["largest"]?.jsonPrimitive?.double)
      put("rows", JsonArray(rows.map(::JsonPrimitive)))
    }
    else -> error("no function $fn")
  }

  /** Android's rule: the lead shelf of the bar the step gives, on a server that has said what it can do. */
  private fun context(pins: List<String>, hasSpaces: Boolean, bar: List<String>, notShown: Set<String> = emptySet()): CollectionsContext {
    val tabs = bar.map { if (it == "albums") Tab.Albums else if (it == "spaces") Tab.Spaces else error("no place '$it' in the bar") }
    val capabilities = Capabilities(if (hasSpaces) setOf(Capability.SharedSpaces) else emptySet(), loaded = true)
    return CollectionsContext(pins, CollectionsContext.hasSpaces(capabilities), CollectionsContext.leadShelfOnly(tabs, capabilities)) { it !in notShown }
  }

  private fun layout(input: JsonObject): JsonElement {
    var pins = texts(input["pins"])
    var bar = texts(input["bar"])
    var notShown = emptySet<String>()
    val hasSpaces = input.getValue("hasSpaces").jsonPrimitive.boolean
    val introducedHidden = texts(input["introducedHidden"]).toSet()
    val catalogue = CollectionsCatalogue.widgets.map { (id, w) ->
      id to if (id.wire in introducedHidden) w.copy(introduced = GridWidget.Introduced.Hidden) else w
    }
    var layout = CollectionsLayout.read(input["text"]?.takeIf { it !is JsonNull }?.text(), pins, catalogue)
    val results = input.getValue("ops").jsonArray.map { it.jsonObject }.map { op ->
      val c = context(pins, hasSpaces, bar, notShown)
      fun id() = CollectionsWidgetId.of(op.getValue("id").text()) ?: error("no widget ${op["id"]}")
      fun drawn() = layout.drawn(c).map { "${it.id.wire}:${it.size.wire}" }
      fun pin() = op.getValue("pin").text()
      fun edit(next: CollectionsLayout): JsonElement {
        layout = next
        return JsonNull
      }
      fun pinsAfter(next: Pair<CollectionsLayout, List<String>>): JsonElement {
        layout = next.first
        pins = next.second
        return strings(pins)
      }
      when (val name = op.getValue("op").text()) {
        "drawn" -> strings(drawn())
        "drawnCount" -> JsonPrimitive(drawn().size)
        "drawnFirst" -> strings(drawn().take(op.getValue("count").jsonPrimitive.int))
        "drawnHas" -> JsonPrimitive(op.getValue("entry").text() in drawn())
        "drawnHasPin" -> JsonPrimitive(drawn().any { it.startsWith("pin:") })
        "hiddenIds" -> strings(layout.hiddenIds(c).map { it.wire })
        "isNew" -> strings(catalogue.map { it.first }.filter { it in layout.isNew }.map { it.wire })
        "touched" -> strings(layout.touched)
        "rowPins" -> strings(layout.rowPins(c))
        "readable" -> JsonPrimitive(layout.isReadable)
        "edited" -> JsonPrimitive(layout.isEdited)
        "toStore" -> layout.toStore?.let(::JsonPrimitive) ?: JsonNull
        "toStoreIsText" -> JsonPrimitive(layout.toStore == layout.text)
        "text" -> JsonPrimitive(layout.text)
        "stored" -> buildJsonObject {
          put("widgets", JsonArray(layout.grid.widgets.map { strings(listOf(it.id, it.size)) }))
          put("hidden", strings(layout.grid.hidden))
          put("touched", strings(layout.touched))
        }
        "storedIds" -> strings(layout.grid.widgets.map { it.id })
        "storedHas" -> JsonPrimitive(layout.grid.widgets.any { it.id == op.getValue("id").text() })
        "packed" -> strings(CollectionsLayout.pack(layout.drawn(c)).map { "${it.id.wire} ${it.row},${it.column} ${it.columns}x${it.rows}${if (it.isBand) " band" else ""}" })
        "packedRows" -> JsonArray(CollectionsLayout.pack(layout.drawn(c)).map { JsonPrimitive(it.row) })
        "roundTrips" -> {
          val again = CollectionsLayout.read(layout.toStore, pins)
          JsonPrimitive(again.grid.widgets == layout.grid.widgets && again.grid.hidden == layout.grid.hidden && again.touched == layout.touched)
        }
        "setBar" -> {
          bar = texts(op["bar"])
          JsonNull
        }
        "setPinsNotShown" -> {
          notShown = texts(op["pins"]).toSet()
          JsonNull
        }
        "hide" -> edit(layout.hide(id(), c))
        "restore" -> edit(layout.restore(id(), c))
        "resize" -> edit(layout.resize(id(), WidgetSize.of(op.getValue("size").text()) ?: error("no size ${op["size"]}"), c))
        "move" -> edit(layout.move(id(), op.getValue("to").jsonPrimitive.int, c))
        "reset" -> edit(layout.reset(catalogue))
        "place" -> edit(layout.place(pin(), op.getValue("at").jsonPrimitive.int, c))
        "putBack" -> pinsAfter(layout.putBack(pin(), op.getValue("at").jsonPrimitive.int, c))
        "unpin" -> pinsAfter(layout.unpin(pin(), c))
        "pin" -> {
          if (pin() !in pins) pins = pins + pin()
          edit(layout.pinned(pin(), context(pins, hasSpaces, bar, notShown)))
        }
        else -> error("no op $name")
      }
    }
    return buildJsonObject { put("results", JsonArray(results)) }
  }
}
