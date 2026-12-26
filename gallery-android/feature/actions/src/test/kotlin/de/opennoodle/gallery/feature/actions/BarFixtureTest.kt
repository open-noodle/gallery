package de.opennoodle.gallery.feature.actions

import de.opennoodle.gallery.core.api.ActionContext
import de.opennoodle.gallery.core.api.ActionVerb
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.Eligibility
import de.opennoodle.gallery.core.api.Surface
import de.opennoodle.gallery.core.api.UserPreferences
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SpaceRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Appendix B as the Flutter app's sheets have it, every row, through the bar: it offers what the fixture says, in its order, with what
 * other features hand in, and never anything that deletes a file of this phone.
 */
class BarFixtureTest {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
  private val root = Json.parseToJsonElement(File(System.getProperty("gallery.fixtures"), "actions/appendix-b.json").readText()).jsonObject
  private val archetypes = root.getValue("archetypes").jsonObject.mapValues { (_, it) -> photo(it.jsonObject) }

  @After
  fun end() = scope.cancel()

  private fun photo(of: JsonObject): Photo {
    fun text(key: String) = of.getValue(key).jsonPrimitive.contentOrNull
    val storage = text("storage")
    return Photo(
      owner = when (text("owner")) {
        "me" -> ME
        null -> null
        else -> OTHER
      },
      remote = storage != "local", device = storage != "remote",
      visibility = text("visibility")?.let { wire -> AssetVisibility.entries.single { it.name.equals(wire, ignoreCase = true) } } ?: AssetVisibility.Timeline,
      trashed = of.getValue("trashed").jsonPrimitive.boolean, favorite = of.getValue("favorite").jsonPrimitive.boolean,
      stack = RemoteId(3, 3).takeIf { of.getValue("stacked").jsonPrimitive.boolean },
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

  /** Everything another slice brings, handed in. */
  private val all = AssetAction.entries.filter { it !in ownActions }.associateWith { ActionHandler { _, _ -> } }

  private fun context(env: JsonObject) = ActionContext(
    ME, Capabilities(setOf(Capability.Trash, Capability.ViewerFavorites, Capability.SharedSpaces), loaded = true), Policy(), UserPreferences(tags = true),
    troubleshooting = env["troubleshoot"]?.jsonPrimitive?.booleanOrNull ?: false, removableSpaces = env["spaces"]?.jsonPrimitive?.int ?: 0,
    // As the app is built: no device file is deleted.
    deviceDeletion = false,
  )

  @Test
  fun `every row`() {
    val rows = root.getValue("rows").jsonArray.map { it.jsonObject }.filter { it.getValue("selection").jsonArray.isNotEmpty() }
    val wrong = rows.mapNotNull { row ->
      val env = row.getValue("env").jsonObject
      val photos = row.getValue("selection").jsonArray.map { archetypes.getValue(it.jsonPrimitive.content) }
      val stage = Stage(scope, photos, surface(row.getValue("surface").jsonPrimitive.content, env["origin"]?.jsonPrimitive?.content), context(env), all)
      val offered = stage.actions.offered.value!!
      // The album page's Slideshow of what is chosen, and a collage or film of it, are this app's: the Flutter app has none of them.
      val own = setOf(AssetAction.AddTo, AssetAction.Slideshow, AssetAction.CreateCollage, AssetAction.CreateFilm)
      val here = offered.map { it.first }.filter { it !in own }.map(::wire)
      // Flutter deletes device copies; this app does not yet, so neither that action nor a delete of the phone's files alone.
      val ownOnServer = photos.any { it.remote && it.owner == ME }
      val expected = row.getValue("offers").jsonArray.map { it.jsonPrimitive.content }
        .filter { it != "removeDeviceCopy" && (it != "delete" || ownOnServer) }
      val picker = offered.any { (_, it) -> it is Eligibility.Enabled && it.verb == ActionVerb.AddTo }
      if (here to picker == expected to row.getValue("picker").jsonPrimitive.boolean) null else "$row\n  here: $here $picker"
    }
    assertEquals(wrong.joinToString("\n"), 0, wrong.size)
    assertEquals(rows.size, 857 - root.getValue("rows").jsonArray.count { it.jsonObject.getValue("selection").jsonArray.isEmpty() })
  }

  @Test
  fun `without what other slices bring, the bar offers only what it does itself`() {
    for (row in root.getValue("rows").jsonArray.map { it.jsonObject }.filter { it.getValue("selection").jsonArray.isNotEmpty() }) {
      val photos = row.getValue("selection").jsonArray.map { archetypes.getValue(it.jsonPrimitive.content) }
      val stage = Stage(scope, photos, surface(row.getValue("surface").jsonPrimitive.content, null), context(JsonObject(emptyMap())))
      val offered = stage.actions.offered.value!!.map { it.first }
      assertEquals("$row", offered.filter { it in ownActions }, offered)
      val verbs = offered.mapNotNull { action -> (stage.actions.offered.value!!.single { it.first == action }.second as? Eligibility.Enabled)?.verb }
      assertEquals("$row", emptyList<ActionVerb>(), verbs.filter { it == ActionVerb.DeleteFromDevice || it == ActionVerb.RemoveDeviceCopy })
    }
  }
}
