package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.testing.Fixtures
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * `fixtures/collection_access` (its README has the format): every role in an album, in a space and in both, against every operation the
 * two apps have, on each kind of server and in each state.
 */
class CollectionAccessFixtureTest {
  private val cases = Fixtures.load(File(System.getProperty("gallery.fixtures"), "collection_access")).flatMap { it.cases.orEmpty() }
  private val albumRoles = listOf(AlbumRole.Owner, AlbumRole.Editor, AlbumRole.Viewer, null)
  private val spaceRoles = listOf(SpaceRole.Owner, SpaceRole.Editor, SpaceRole.Viewer, null)

  @Test
  fun `every case`() {
    assertEquals("a new role is a new column", AlbumRole.entries.toSet() to SpaceRole.entries.toSet(), albumRoles.filterNotNull().toSet() to spaceRoles.filterNotNull().toSet())
    var cells = 0
    for (case in cases) for (step in case.steps) for ((name, expected) in step.expected.jsonObject) {
      val context = context(step.input)
      val rows = when (step.fn) {
        "album" -> listOf(albumRoles.joinToString("") { letter(albumAccess(AlbumOperation.entries.named(name), it, context)) })
        "space" -> listOf(
          spaceRoles.joinToString("") {
            letter(spaceAccess(SpaceOperation.entries.named(name), it, context, management(step.input, it), step.input.flag("hasPeople", true)))
          },
        )
        "spaceAlbum" -> inSpaceAlbum(name).map { operation ->
          spaceRoles.joinToString(" ") { role -> albumRoles.joinToString("") { own -> letter(spaceAccess(operation, role, context, album = own)) } }
        }
        else -> error("no function ${step.fn}")
      }
      for (row in rows) assertEquals("${case.id}: ${step.fn} $name", expected.jsonPrimitive.content, row)
      cells += expected.jsonPrimitive.content.length
    }
    assertEquals(3_446, cells)
  }

  /** What only this app names, `CollectionPolicyTest` holds. */
  @Test
  fun `the first case has every operation but this app's own`() {
    val named = cases.first().steps.associate { it.fn to it.expected.jsonObject.keys }
    val ofAlbums = named.getValue("album").map { AlbumOperation.entries.named(it) }
    assertEquals(AlbumOperation.entries - AlbumOperation.View, AlbumOperation.entries.filter { it in ofAlbums })
    val ofSpaces = named.getValue("space").map { SpaceOperation.entries.named(it) } + named.getValue("spaceAlbum").flatMap(::inSpaceAlbum)
    assertEquals(SpaceOperation.entries - SpaceOperation.View - SpaceOperation.EditPeople, SpaceOperation.entries.filter { it in ofSpaces })
  }

  private fun <E : Enum<E>> List<E>.named(name: String) = single { it.name.equals(name, ignoreCase = true) }

  /** What the fixture calls the operations with an album of a space. */
  private fun inSpaceAlbum(name: String): List<SpaceOperation> = when (name) {
    "view" -> listOf(SpaceOperation.ViewAlbums)
    "link" -> listOf(SpaceOperation.LinkAlbum)
    "unlink" -> listOf(SpaceOperation.UnlinkAlbum)
    "showInSpace" -> listOf(SpaceOperation.ShowAlbumInSpace)
    "showInMyTimeline" -> listOf(SpaceOperation.HideAlbumFromMyTimeline)
    "manageFolders" -> listOf(SpaceOperation.CreateFolder, SpaceOperation.EditFolder)
    "addPhotos" -> listOf(SpaceOperation.AddToAlbum)
    "removePhotos" -> listOf(SpaceOperation.RemoveFromAlbum)
    else -> listOf(SpaceOperation.entries.named(name))
  }

  private fun JsonObject.flag(name: String, otherwise: Boolean) = get(name)?.jsonPrimitive?.boolean ?: otherwise

  private fun context(input: JsonObject): CollectionContext {
    val lacks = input["without"]?.jsonArray.orEmpty().map { Capability.entries.named(it.jsonPrimitive.content) }.toSet()
    val can = if ("capabilities" in input) Capabilities.Unknown else Capabilities(Capability.entries.toSet() - lacks, loaded = true)
    return CollectionContext(ME, can, Policy(readOnly = input.flag("readOnly", false)), isOnline = input.flag("online", true))
  }

  /** What the server would say to somebody of [role]. */
  private fun management(input: JsonObject, role: SpaceRole?): MemberManagement? = input["editors"]?.jsonObject?.let { editors ->
    fun may(name: String) = role == SpaceRole.Owner || role == SpaceRole.Editor && editors.getValue(name).jsonPrimitive.boolean
    MemberManagement(null, null, serverEditorsCanAddMembers = false, serverEditorsCanChangeRoles = false, may("canAddMembers"), may("canChangeRoles"))
  }

  private fun letter(access: CollectionAccess) = when (access) {
    CollectionAccess.Allowed -> "a"
    CollectionAccess.Disabled(DisabledReason.Offline) -> "o"
    CollectionAccess.Hidden -> "-"
    else -> error("$access")
  }
}
