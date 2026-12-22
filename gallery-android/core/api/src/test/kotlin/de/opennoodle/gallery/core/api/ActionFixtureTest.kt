package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.SpaceRole
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Appendix B as the Flutter app's own sheets have it, every row: which actions, in which order, and whether the picker is there. */
class ActionFixtureTest {
  private val flutterOnlySpaceTrash: String = "deleteFromSpace"
  private val root = Json.parseToJsonElement(File(System.getProperty("gallery.fixtures"), "actions/appendix-b.json").readText()).jsonObject

  private val archetypes = root.getValue("archetypes").jsonObject.mapValues { (name, it) -> archetype(name, it.jsonObject) }

  private fun archetype(name: String, of: JsonObject): AssetFacts {
    fun text(key: String) = (of.getValue(key) as JsonPrimitive).takeIf { it !is JsonNull }?.content
    val storage = text("storage")
    return photo(
      name, onServer = storage != "local", onDevice = storage != "remote", owner = text("owner"),
      visibility = text("visibility")?.let { wire -> AssetVisibility.entries.single { it.name.equals(wire, ignoreCase = true) } },
      trashed = text("trashed").toBoolean(), favorite = text("favorite").toBoolean(), stack = "a stack".takeIf { text("stacked").toBoolean() },
    )
  }

  private fun surface(name: String, origin: String?): Surface = when (name) {
    "photos" -> Surface.Photos(if (origin == null) Surface.Origin.Main else Surface.Origin.entries.single { it.name.equals(origin, ignoreCase = true) })
    "favorites" -> Surface.Favorites
    "archive" -> Surface.Archive
    "album_owner" -> Surface.Album(isOwner = true)
    "album_not_owner" -> Surface.Album(isOwner = false)
    "space_owner" -> Surface.Space(SpaceRole.Owner)
    "space_editor" -> Surface.Space(SpaceRole.Editor)
    "space_viewer" -> Surface.Space(SpaceRole.Viewer)
    "space_album_editor" -> Surface.SpaceAlbum(SpaceRole.Editor)
    "space_album_viewer" -> Surface.SpaceAlbum(SpaceRole.Viewer)
    "partner" -> Surface.Partner
    "device_album" -> Surface.DeviceAlbum
    "trash" -> Surface.Trash
    "locked" -> Surface.Locked
    else -> error("no surface $name")
  }

  private fun wire(action: AssetAction) = action.name.replaceFirstChar(Char::lowercaseChar)

  @Test
  fun `every row`() {
    val rows = root.getValue("rows").jsonArray.map { it.jsonObject }
    assertEquals(857, rows.size)
    val wrong = rows.mapNotNull { row ->
      val env = row.getValue("env").jsonObject
      val surface = surface(row.getValue("surface").jsonPrimitive.content, env["origin"]?.jsonPrimitive?.content)
      val selection = row.getValue("selection").jsonArray.map { archetypes.getValue(it.jsonPrimitive.content) }
      val context = flutter(
        troubleshooting = env["troubleshoot"]?.jsonPrimitive?.boolean ?: false, spaces = env["spaces"]?.jsonPrimitive?.int ?: 0,
      )
      val offered = offeredActions(selection, surface, context)
      // The album page's Slideshow of what is chosen is this app's: the Flutter app has none.
      val actions = offered.map { it.first }.filter { it != AssetAction.AddTo && it != AssetAction.Slideshow }.map(::wire)
      val picker = offered.any { (_, it) -> it is Eligibility.Enabled && it.verb == ActionVerb.AddTo }
      val expectedActions: List<String> = row.getValue("offers").jsonArray.map { it.jsonPrimitive.content }
        .filterNot { it == flutterOnlySpaceTrash }
      val expected: Pair<List<String>, Boolean> = expectedActions to row.getValue("picker").jsonPrimitive.boolean
      if (actions to picker == expected) null else "$row\n  here: $actions $picker"
    }
    assertEquals(wrong.joinToString("\n"), 0, wrong.size)
  }

  /** The rows say which actions, not on which photos: whatever is enabled acts on some of the selection, in its order. */
  @Test
  fun `what is enabled acts on a part of the selection`() {
    var acting = 0
    for (row in root.getValue("rows").jsonArray.map { it.jsonObject }) {
      val selection = row.getValue("selection").jsonArray.map { archetypes.getValue(it.jsonPrimitive.content) }
      for ((action, found) in offeredActions(selection, surface(row.getValue("surface").jsonPrimitive.content, null), flutter())) {
        if (found !is Eligibility.Enabled || action == AssetAction.AddTo) continue
        acting++
        assertTrue("$action of $row", found.targets.isNotEmpty())
        assertEquals("$action of $row", selection.filter { it in found.targets }, found.targets)
      }
    }
    assertTrue(acting > 3_000)
  }

  @Test
  fun `the fixture's letters and names are the ones known here`() {
    // A turn of a selection is the web's, an album's slideshow of it this app's: the Flutter app has
    // neither, and its fixture never offers one.
    val known = AssetAction.entries.map(::wire).toSet() - "addTo" - "rotate" - "slideshow"
    val named = root.getValue("rows").jsonArray.flatMap { row -> (row.jsonObject.getValue("offers") as JsonArray).map { it.jsonPrimitive.content } }.toSet()
    assertEquals(known + flutterOnlySpaceTrash, named)
  }
}
