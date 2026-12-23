package de.opennoodle.gallery.core.rest.search

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * The Filters page's layout as the code before the grid extraction (#1425) answered: `searchLayout` read, edited and written for a set
 * of stored texts, and where [GridGeometry] puts each widget, compared byte for byte with `src/test/resources/search_layout_golden/`,
 * recorded from that code. The Android twin of iOS `SearchLayoutGoldenTests`, with the same texts and edits.
 * `GALLERY_RECORD_GOLDENS=1 ./gradlew --no-daemon :core:rest:test --tests '*SearchLayoutGoldenTest' --rerun` writes them
 * again; only before a change that is meant to leave them as they are.
 */
class SearchLayoutGoldenTest {
  private val all: (SearchWidgetId) -> Boolean = { true }
  private val gated: (SearchWidgetId) -> Boolean = { it != SearchWidgetId.Camera && it != SearchWidgetId.People }

  /** What a layout says of itself after one step. */
  private fun state(layout: SearchLayout): Map<String, String> = mapOf(
    "text" to layout.text,
    "toStore" to (layout.toStore ?: "<nil>"),
    "drawn" to layout.drawn(all).joinToString(",") { "${it.id.wire}:${it.size.wire}" },
    "drawn2" to layout.drawn(gated).joinToString(",") { "${it.id.wire}:${it.size.wire}" },
    "hidden" to layout.hiddenIds(all).joinToString(",") { it.wire },
    "quick" to layout.quickDrawn(all).joinToString(",") { it.wire },
    "isNew" to layout.isNew.map { it.wire }.sorted().joinToString(","),
    "isReadable" to "${layout.isReadable}",
    "isEdited" to "${layout.isEdited}",
    "packed" to SearchLayout.pack(layout.drawn(all)).joinToString(";") { "${it.id.wire} ${it.row},${it.column} ${it.columns}x${it.rows}" },
    // Read back: what the next launch sees.
    "reread" to SearchLayout.read(layout.toStore).text,
    "position-favorites" to (layout.position(SearchWidgetId.Favorites, all)?.let { "${it.index}/${it.count}" } ?: "<nil>"),
    "nextSize-tags" to layout.nextSize(SearchWidgetId.Tags, all).wire,
  )

  /** Every edit the page makes, each from the layout as read. */
  private val edits: List<Pair<String, (SearchLayout) -> SearchLayout>> = listOf(
    "read" to { it },
    "noop-inPackedOrder" to { it.inPackedOrder(isShown = all) },
    "noop-arrange" to { it.arrange(it.drawn(all), isShown = all) },
    "noop-moveEarlierFirst" to { l -> l.drawn(all).firstOrNull()?.let { l.moveEarlier(it.id, isShown = all) } ?: l },
    "hide-camera" to { it.hide(SearchWidgetId.Camera, isShown = all) },
    "hide-people" to { it.hide(SearchWidgetId.People, isShown = all) },
    "hide-gated" to { it.hide(SearchWidgetId.Tags, isShown = gated) },
    "resize-tags-medium" to { it.resize(SearchWidgetId.Tags, WidgetSize.Medium, isShown = all) },
    "resize-people-large-2col" to { it.resize(SearchWidgetId.People, WidgetSize.Large, 2, all) },
    "move-places-0" to { it.move(SearchWidgetId.Places, 0, isShown = all) },
    "move-favorites-5" to { it.move(SearchWidgetId.Favorites, 5, isShown = all) },
    "move-gated" to { it.move(SearchWidgetId.Favorites, 3, isShown = gated) },
    "move-8col" to { it.move(SearchWidgetId.Untagged, 0, 8, all) },
    "restore-camera" to { it.restore(SearchWidgetId.Camera, isShown = all) },
    "hide-restore-people" to { it.hide(SearchWidgetId.People, isShown = all).restore(SearchWidgetId.People, isShown = all) },
    "reset" to { it.reset() },
    "earlier-untagged" to { it.moveEarlier(SearchWidgetId.Untagged, isShown = all) ?: it },
    "later-people" to { it.moveLater(SearchWidgetId.People, isShown = all) ?: it },
    "start-text" to { it.moveToStart(SearchWidgetId.Text, isShown = all) ?: it },
    "end-when" to { it.moveToEnd(SearchWidgetId.When, isShown = all) ?: it },
    "arrange-reversed-sized" to { l ->
      l.arrange(l.drawn(all).reversed().map { if (it.id == SearchWidgetId.Rating) WidgetEntry(it.id, WidgetSize.Tile) else it }, isShown = all)
    },
    "quick-add-favorites" to { it.addQuick(SearchWidgetId.Favorites, all) ?: it },
    "quick-remove-when" to { it.removeQuick(SearchWidgetId.When) },
    "quick-move-places-0" to { it.moveQuick(SearchWidgetId.Places, 0, all) },
  )

  private fun layouts(): JsonElement = obj(
    texts.associate { (name, text) ->
      name to obj(edits.associate { (edit, apply) -> edit to obj(state(apply(SearchLayout.read(text))).mapValues { JsonPrimitive(it.value) }) })
    },
  )

  private fun geometry(): JsonElement {
    // A phone's width at 4 columns, then wider at 8 and 12; two at large text. Cells as the page gives them (64 dp, and at 1.5 times
    // the text) and as iOS's are.
    val widths = mapOf(2 to 358.0, 4 to 358.0, 8 to 734.5, 12 to 1100.0)
    val out = sortedMapOf<String, JsonElement>()
    for ((name, entries) in geometryLayouts()) {
      for (columns in listOf(2, 4, 8, 12)) {
        for ((cell, gap) in listOf(64.0 to 8.0, 96.0 to 8.0, 61.333333333333336 to 9.0)) {
          val g = GridGeometry(widths.getValue(columns), columns, cell, gap)
          val values = sortedMapOf<String, JsonElement>()
          for (p in SearchLayout.pack(entries, columns)) {
            val o = g.origin(p)
            val s = g.size(p)
            val c = g.centre(p)
            values["frame ${p.id.wire}"] = numbers(o.x, o.y, s.x, s.y, c.x, c.y)
          }
          for (lifted in setOf(0, entries.size / 2, entries.size - 1)) {
            values["landed $lifted"] = numbers(*g.landedCentres(entries, lifted).flatMap { listOf(it.x, it.y) }.toDoubleArray())
          }
          values["pitch"] = numbers(g.pitchX, g.pitchY)
          out["$name $columns $cell $gap"] = JsonObject(values)
        }
      }
    }
    return JsonObject(out)
  }

  private fun check(file: String, now: String) {
    val at = File(FOLDER, file)
    if (System.getenv("GALLERY_RECORD_GOLDENS") == "1") {
      at.parentFile.mkdirs()
      at.writeText(now)
      return
    }
    val recorded = at.readText()
    if (now != recorded) {
      // The first line that differs, to find it without a diff tool.
      val a = now.lines()
      val b = recorded.lines()
      val line = a.indices.firstOrNull { it >= b.size || a[it] != b[it] }
      assertEquals("$file differs from what the code before the extraction answered, at line ${line?.plus(1)}", recorded, now)
    }
  }

  /** Given each stored text and each edit, then `text`, `toStore`, what is drawn and packed are what they were. */
  @Test
  fun searchLayoutReadsEditsAndWritesAsBefore() = check("search_layout_texts.json", pretty(layouts()))

  /** Given layouts without bands at 2, 4, 8 and 12 columns, then every origin, size, centre and landed centre is what it was. */
  @Test
  fun gridGeometryIsAsBefore() = check("grid_geometry.json", pretty(geometry()))

  private companion object {
    val FOLDER = File("src/test/resources/search_layout_golden")

    /** The stored texts: nothing stored, an edited layout, one with ids this app does not know, damaged text, another `v`. */
    val texts: List<Pair<String, String?>> = listOf(
      "nil" to null,
      "edited" to """{"hidden":["camera"],"quick":["tags","people"],"v":1,"widgets":[{"id":"places","size":"large"},{"id":"people","size":"tile"},{"id":"favorites","size":"strip"},{"id":"when","size":"small"},{"id":"mediaType","size":"row"},{"id":"archived","size":"tile"},{"id":"rating","size":"strip"},{"id":"tags","size":"medium"},{"id":"text","size":"row"},{"id":"albums","size":"strip"},{"id":"untagged","size":"tile"}]}""",
      "unknown" to """{"v":1,"widgets":[{"id":"lens","size":"small"},{"id":"favorites","size":"tile"},{"id":"mood","size":"giant"},{"id":"people","size":"huge"},{"id":"archived","size":"tile"},{"id":"rating","size":"row"},{"id":"when","size":"small"}],"hidden":["weather","tags"],"quick":["lens","when","people"]}""",
      "damaged" to """{"v":1,"widgets":[{"id":"people"""",
      "v2" to """{"v":2,"widgets":[{"id":"people","size":"tile"}],"hidden":[],"quick":[]}""",
    )

    /** Layouts to measure: the first run, every widget at its largest and at its smallest, and seeded random ones. */
    fun geometryLayouts(): List<Pair<String, List<WidgetEntry>>> {
      val out = mutableListOf(
        "default" to SearchWidget.defaultLayout,
        "largest" to SearchWidgetId.entries.map { WidgetEntry(it, it.descriptor.sizes.last()) },
        "smallest" to SearchWidgetId.entries.map { WidgetEntry(it, it.descriptor.sizes.first()) },
      )
      for (seed in listOf(1, 7, 42)) {
        var n = seed.toLong()
        out += "seed$seed" to SearchWidgetId.entries.map { id ->
          val sizes = id.descriptor.sizes
          n = (n * 1_103_515_245 + 12_345) and 0x7FFF_FFFF
          WidgetEntry(id, sizes[(n % sizes.size).toInt()])
        }
      }
      return out
    }

    fun obj(map: Map<String, JsonElement>) = JsonObject(map.toSortedMap())

    fun numbers(vararg values: Double) = JsonArray(values.map { JsonPrimitive(it) })

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val json = Json { prettyPrint = true; prettyPrintIndent = "  " }

    fun pretty(element: JsonElement) = json.encodeToString(JsonElement.serializer(), element) + "\n"
  }
}
