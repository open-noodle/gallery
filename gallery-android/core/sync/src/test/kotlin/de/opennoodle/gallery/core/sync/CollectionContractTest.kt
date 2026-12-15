package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionResult
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.api.FolderProblem
import de.opennoodle.gallery.core.api.MemberPermission
import de.opennoodle.gallery.core.api.folderProblem
import de.opennoodle.gallery.core.db.RemoteTable
import de.opennoodle.gallery.core.db.startSession
import de.opennoodle.gallery.core.db.upsert
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.testing.ContractDispatcher
import de.opennoodle.gallery.testing.ContractFixtures
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.time.Instant

/**
 * Every change against what the real servers answered (`tools/record_collections.py`): the app sends exactly what they took, reads
 * what they said, and says of what they refused why.
 */
@RunWith(Parameterized::class)
class CollectionContractTest(private val server: String) {
  @get:Rule val folder = TemporaryFolder()

  private val fixtures = File(System.getProperty("gallery.contracts"), "collections/$server")
  private val world = Json.parseToJsonElement(File(fixtures, "world.json").readText()).jsonObject.mapValues { RemoteId.parse(it.value.jsonPrimitive.content)!! }
  private fun id(name: String) = world.getValue(name)

  /** What each server does differently from the current Gallery. */
  private val hasSpaces get() = server != "immich"
  private val hasFolders get() = server == "gallery"

  /** [name] is the fixture it is answered with. */
  private class Step(val name: String, val change: CollectionChange, val error: AppError? = null)

  private val noAlbum = "Not found or no album.update access"

  private fun steps(): List<Step> {
    val album = id("album")
    val space = id("space")
    val ben = id("ben")
    return listOf(
      Step("album-create", CollectionChange.CreateAlbum("  Alps ", assets = listOf(id("a")))),
      Step("album-create-described", CollectionChange.CreateAlbum("Empty", "of snow")),
      Step("album-name", CollectionChange.EditAlbum(album, name = "Alps 2024 ")),
      Step("album-describe", CollectionChange.EditAlbum(album, description = "in winter")),
      Step("album-describe-nothing", CollectionChange.EditAlbum(album, description = " ")),
      Step(
        "album-date", CollectionChange.EditAlbum(album, createdAt = Instant.parse("2020-05-06T07:08:09Z").toEpochMilli()),
        // They take it and leave it out.
        AppError.Unsupported.takeIf { server != "gallery" },
      ),
      Step("album-order", CollectionChange.EditAlbum(album, order = AlbumOrder.OldestFirst)),
      Step("album-activity", CollectionChange.EditAlbum(album, isActivityEnabled = false)),
      Step("album-cover", CollectionChange.EditAlbum(album, cover = id("a"))),
      Step("album-cover-of-nothing", CollectionChange.EditAlbum(album, cover = id("bens")), AppError.Validation("Invalid album thumbnail")),
      Step("album-users", CollectionChange.AddAlbumUsers(album, listOf(ben, id("eve")))),
      Step("album-users-unknown", CollectionChange.AddAlbumUsers(album, listOf(id("stranger"))), AppError.Validation("Invalid user")),
      Step("album-user-removed", CollectionChange.RemoveAlbumUser(album, id("eve"))),
      Step("album-user-removed-again", CollectionChange.RemoveAlbumUser(album, id("eve")), AppError.Validation("Album not shared with user")),
      Step("album-leave-own", CollectionChange.LeaveAlbum(album), AppError.Validation("Cannot remove the last album owner")),
      Step("album-of-a-stranger", CollectionChange.EditAlbum(id("stranger"), name = "No"), AppError.Validation(noAlbum)),
      Step("album-delete-stranger", CollectionChange.DeleteAlbum(id("stranger")), AppError.Validation("Not found or no album.delete access")),
      Step("album-edit-as-viewer", CollectionChange.EditAlbum(id("bensAlbum"), name = "Mine"), AppError.Validation(noAlbum)),
      Step("album-leave", CollectionChange.LeaveAlbum(id("bensAlbum"))),
    ) + listOf(
      Step("space-create", CollectionChange.CreateSpace("Family ")),
      Step("space-create-described", CollectionChange.CreateSpace("Short", "lived")),
      Step("space-name", CollectionChange.EditSpace(space, name = " The family")),
      Step("space-describe", CollectionChange.EditSpace(space, description = "")),
      Step("space-color", CollectionChange.EditSpace(space, color = "green")),
      Step("space-color-unknown", CollectionChange.EditSpace(space, color = "octarine"), AppError.Validation("Validation failed")),
      Step("space-permission", CollectionChange.SetMemberPermission(space, MemberPermission.EditorsAddMembers, true)),
      Step("space-permission-default", CollectionChange.SetMemberPermission(space, MemberPermission.EditorsChangeRoles, null)),
      Step("space-view", CollectionChange.SpaceViewed(space)),
      Step("space-timeline", CollectionChange.ShowSpaceInTimeline(space, false)),
      Step("member-add", CollectionChange.AddSpaceMembers(space, listOf(ben))),
      Step("member-add-again", CollectionChange.AddSpaceMembers(space, listOf(ben)), AppError.Validation("User is already a member of this space")),
      Step("member-role", CollectionChange.SetSpaceRole(space, ben, SpaceRole.Editor)),
      Step("member-own-role", CollectionChange.SetSpaceRole(space, id("me"), SpaceRole.Viewer), AppError.Validation("Cannot change your own role")),
      Step("link", CollectionChange.LinkAlbums(space, listOf(album))),
      Step("link-not-mine", CollectionChange.LinkAlbums(space, listOf(id("bensAlbum"))), AppError.Validation(noAlbum)),
      folder("folder", CollectionChange.CreateFolder(space, " Trips ")),
      folder("folder-nested", CollectionChange.CreateFolder(space, "2024", id("folder"))),
      folder("folder-name-taken", CollectionChange.CreateFolder(space, "Trips"), AppError.Validation("A folder with that name already exists here")),
      folder("folder-too-deep", CollectionChange.CreateFolder(space, "eleven", id("deep")), AppError.Validation("Folder nesting is limited to 10 levels (this would be 11)")),
      folder("folder-rename", CollectionChange.RenameFolder(space, id("nested"), "2025")),
      folder("folder-into-itself", CollectionChange.MoveFolder(space, id("folder"), id("nested")), AppError.Validation("A folder cannot be moved into one of its own descendants")),
      folder("folder-to-the-top", CollectionChange.MoveFolder(space, id("nested"), null)),
      folder("album-into-folder", CollectionChange.MoveSpaceAlbum(space, album, id("folder"))),
      folder("album-to-the-top", CollectionChange.MoveSpaceAlbum(space, album, null)),
      // Without folders the server takes it and leaves the place out.
      Step("link-into-folder", CollectionChange.LinkAlbums(space, listOf(id("described")), id("folder"))),
      Step("album-hidden-in-space", CollectionChange.ShowAlbumInSpace(space, album, false)),
      Step("album-shown-in-space", CollectionChange.ShowAlbumInSpace(space, album, true)),
      folder("album-hidden-for-me", CollectionChange.HideAlbumFromMyTimeline(space, album, true)),
      folder("album-hidden-for-me-no-more", CollectionChange.HideAlbumFromMyTimeline(space, album, false)),
      folder("folder-delete", CollectionChange.DeleteFolder(space, id("folder"))),
      Step("unlink", CollectionChange.UnlinkAlbum(space, album)),
      Step("unlink-again", CollectionChange.UnlinkAlbum(space, album)),
      Step("member-remove", CollectionChange.RemoveSpaceMember(space, ben)),
      Step("leave-own", CollectionChange.LeaveSpace(space), AppError.Validation("Owner cannot leave the space")),
      Step("member-add-as-viewer", CollectionChange.AddSpaceMembers(id("bensSpace"), listOf(id("eve"))), AppError.Forbidden),
      Step("leave", CollectionChange.LeaveSpace(id("bensSpace"))),
      Step("space-delete", CollectionChange.DeleteSpace(id("gone"))),
    ).map { if (hasSpaces) it else Step(it.name, it.change, AppError.Unsupported) } +
      Step("album-delete", CollectionChange.DeleteAlbum(id("described")))
  }

  /** What only the current Gallery has. */
  private fun folder(name: String, change: CollectionChange, error: AppError? = null) = Step(name, change, if (hasFolders) error else AppError.Unsupported)

  private fun <T> answering(fixture: String? = null, block: suspend (CollectionRig, ContractDispatcher) -> T): T = runBlocking {
    SyncServerModel("${id("me")}").start().use { model ->
      val contract = ContractDispatcher(ContractFixtures.load(fixtures) { it != "world" && (fixture == null || it.drop(4) == fixture) }, once = true)
      model.other = contract::dispatch
      Rig(folder.newFolder(), model.address, id("me")).use { rig ->
        rig.db.write { startSession(rig.session) }
        block(CollectionRig(rig), contract)
      }
    }
  }

  private fun said(result: CollectionResult) = result.error ?: result.failed.values.firstOrNull()

  @Test
  fun `each change is sent as the server takes it, and answered as it answers`() {
    for (step in steps()) answering(step.name) { app, contract ->
      val result = app.collections.start(step.change).await()
      assertEquals("${step.name} unmatched", emptyList<String>(), contract.unmatched)
      assertEquals(step.name, 1, contract.served.size)
      assertEquals(step.name, step.error, said(result))
      assertEquals(step.name, step.error == null, result.isSuccess)
      assertEquals("${step.name}: nothing went wrong on the way ${app.rig.logged}", false, app.rig.logged.any { "Bug" in it })
    }
  }

  @Test
  fun `the recorded requests are all in use`() {
    val photos = setOf("album-add", "album-add-as-viewer", "album-remove", "space-add", "space-add-not-mine", "space-add-as-viewer", "space-remove", "space-remove-kept", "space-remove-kept-by", "hide-preview", "hide-preview-album")
    // core:rest, LiveCollectionListsTest; AssetMutations has the removal from an album.
    val lists = setOf("users", "spaces", "space", "members", "activity", "people", "people-pets", "album-links", "space-of-a-stranger")
    val recorded = ContractFixtures.load(fixtures) { it != "world" }.map { it.name.drop(4) }
    assertEquals(recorded.toSet(), steps().map { it.name }.toSet() + photos + lists)
    assertEquals(recorded.size, recorded.toSet().size)
  }

  @Test
  fun `the sentences about folders are the ones the app knows`() {
    if (!hasFolders) return
    for ((name, problem) in listOf("folder-name-taken" to FolderProblem.NameTaken, "folder-too-deep" to FolderProblem.TooDeep)) answering(name) { app, _ ->
      assertEquals(problem, folderProblem(said(app.collections.start(steps().single { it.name == name }.change).await())))
    }
  }

  // What is here afterwards

  private suspend fun CollectionRig.rows(sql: String): List<List<Any?>> =
    rig.db.read { query(sql) { row -> List(sql.substringAfter("SELECT ").substringBefore(" FROM").split(", ").size) { row.value(it).let { value -> if (value is ByteArray) name(value) else value } } } }

  private fun name(bytes: ByteArray): String {
    val buffer = java.nio.ByteBuffer.wrap(bytes)
    val id = RemoteId(buffer.getLong(), buffer.getLong())
    return world.entries.firstOrNull { it.value == id }?.key ?: "$id"
  }

  @Test
  fun `a new album is here as the server made it`() {
    answering("album-create") { app, _ ->
      val result = app.collections.start(CollectionChange.CreateAlbum("Alps", assets = listOf(id("a")))).await()
      assertEquals(id("album"), result.created)
      assertEquals(listOf(listOf("album", "Alps", "", "a", 1L, "desc")), app.rows("SELECT id, name, description, thumbnail_asset_id, is_activity_enabled, asset_order FROM remote_album"))
      assertEquals(listOf(listOf("me", "owner")), app.rows("SELECT user_id, role FROM remote_album_user"))
      assertEquals(listOf(listOf("a")), app.rows("SELECT asset_id FROM remote_album_asset"))
      assertEquals(1, app.sync.asked.get())
    }
    answering("album-create-described") { app, _ ->
      app.collections.start(CollectionChange.CreateAlbum("Empty", "of snow")).await()
      assertEquals(listOf(listOf("described", "Empty", "of snow", null)), app.rows("SELECT id, name, description, thumbnail_asset_id FROM remote_album"))
    }
  }

  @Test
  fun `a date the server did not take is not here either`() = answering("album-date") { app, _ ->
    app.rig.db.write { upsert(RemoteTable.RemoteAlbum, id("album"), "Alps", "", 1L, 1L, null, true, false, "desc") }
    val asked = Instant.parse("2020-05-06T07:08:09Z").toEpochMilli()
    app.collections.start(CollectionChange.EditAlbum(id("album"), createdAt = asked)).await()
    val made = app.rows("SELECT created_at FROM remote_album").single().single() as Long
    if (server == "gallery") assertEquals(asked, made) else assertTrue("$made", made > Instant.parse("2026-01-01T00:00:00Z").toEpochMilli())
  }

  @Test
  fun `a new space and its folders are here`() {
    if (!hasSpaces) return
    answering("space-create") { app, _ ->
      assertEquals(id("space"), app.collections.start(CollectionChange.CreateSpace("Family")).await().created)
      assertEquals(listOf(listOf("space", "Family", null, "primary", "me", 1L)), app.rows("SELECT id, name, description, color, created_by_id, face_recognition_enabled FROM shared_space"))
      assertEquals(listOf(listOf("me", "owner", 1L)), app.rows("SELECT user_id, role, show_in_timeline FROM shared_space_member"))
    }
    if (hasFolders) answering("folder-nested") { app, _ ->
      assertEquals(id("nested"), app.collections.start(CollectionChange.CreateFolder(id("space"), "2024", id("folder"))).await().created)
      assertEquals(listOf(listOf("nested", "space", "folder", "2024")), app.rows("SELECT id, space_id, parent_id, name FROM shared_space_album_folder"))
    }
    answering("member-add") { app, _ ->
      val result = app.collections.start(CollectionChange.AddSpaceMembers(id("space"), listOf(id("ben")))).await()
      assertEquals(listOf(id("ben")), result.done)
      assertEquals(listOf(listOf("ben", "viewer")), app.rows("SELECT user_id, role FROM shared_space_member"))
    }
  }

  // Photos

  private fun photo(name: String) = AssetRef(RowKey(0, name.hashCode().toLong()), id(name))

  @Test
  fun `of photos for an album each has its answer`() = answering("album-add") { app, contract ->
    app.rig.db.write { upsert(RemoteTable.RemoteAlbum, id("album"), "Alps", "", 1L, 1L, null, true, false, "desc") }
    val photos = listOf("a", "b", "bens", "stranger").map(::photo)
    val result = app.collections.add(CollectionTarget.Album(id("album")), photos).await()
    assertEquals(emptyList<String>(), contract.unmatched)
    assertEquals(listOf(id("b")), result.added)
    assertEquals(listOf(id("a")), result.already)
    assertEquals(setOf(id("bens"), id("stranger")), result.failed.keys)
    assertEquals(photos.drop(2), result.left)
    assertEquals(false, result.isSuccess)
    assertEquals(listOf(listOf("b")), app.rows("SELECT asset_id FROM remote_album_asset"))
    assertEquals("its first photo", listOf(listOf("b")), app.rows("SELECT thumbnail_asset_id FROM remote_album"))
  }

  @Test
  fun `an album that may not be added to takes nothing`() = answering("album-add-as-viewer") { app, _ ->
    val result = app.collections.add(CollectionTarget.Album(id("bensAlbum")), listOf(photo("a"))).await()
    assertEquals(AppError.Validation("Not found or no albumAsset.create access"), result.error)
    assertEquals(listOf(photo("a")), result.left)
    assertEquals(0L, app.rig.db.read { long("SELECT count(*) FROM remote_album_asset") })
  }

  @Test
  fun `a space takes all or nothing`() {
    if (!hasSpaces) return
    answering("space-add") { app, _ ->
      app.rig.db.write { upsert(RemoteTable.SharedSpace, id("space"), "Family", null, null, id("me"), null, null, true, true, null, 1L, 1L) }
      val result = app.collections.add(CollectionTarget.Space(id("space")), listOf(photo("a"), photo("b"))).await()
      assertTrue("${result.error}", result.isSuccess)
      assertEquals(listOf(listOf("a"), listOf("b")), app.rows("SELECT asset_id FROM shared_space_asset"))
    }
    for ((fixture, space, photos, error) in listOf(
      Refused("space-add-not-mine", "space", listOf("c", "bens"), AppError.Validation("Not found or no asset.share access")),
      Refused("space-add-as-viewer", "bensSpace", listOf("a"), AppError.Forbidden),
    )) answering(fixture) { app, contract ->
      app.rig.db.write { upsert(RemoteTable.SharedSpace, id(space), "Family", null, null, id("me"), null, null, true, true, null, 1L, 1L) }
      val result = app.collections.add(CollectionTarget.Space(id(space)), photos.map(::photo)).await()
      assertEquals(fixture, emptyList<String>(), contract.unmatched)
      assertEquals(fixture, error, result.error)
      assertEquals(fixture, photos.map(::photo), result.left)
      assertEquals(fixture, 0L, app.rig.db.read { long("SELECT count(*) FROM shared_space_asset") })
    }
  }

  private data class Refused(val fixture: String, val space: String, val photos: List<String>, val error: AppError)

  @Test
  fun `what is taken out of a space is what the server says`() {
    if (!hasSpaces) return
    answering("space-remove") { app, _ ->
      app.rig.db.write { for (name in listOf("a", "b", "c")) upsert(RemoteTable.SharedSpaceAsset, id("space"), id(name)) }
      val removal = app.collections.removeFromSpace(id("space"), listOf(id("a"), id("b")))
      assertEquals(listOf(id("a"), id("b")) to 0, removal.removed to removal.kept)
      assertEquals(listOf(listOf("c")), app.rows("SELECT asset_id FROM shared_space_asset"))
    }
    // The second question is another request.
    runBlocking {
      SyncServerModel("${id("me")}").start().use { model ->
        val contract = ContractDispatcher(ContractFixtures.load(fixtures) { it.drop(4) in setOf("space-remove-kept", "space-remove-kept-by") }, once = true)
        model.other = contract::dispatch
        Rig(folder.newFolder(), model.address, id("me")).use { rig ->
          rig.db.write { startSession(rig.session) }
          val removal = CollectionRig(rig).collections.removeFromSpace(id("space"), listOf(id("a")))
          assertEquals(emptyList<String>(), contract.unmatched)
          assertEquals(emptyList<RemoteId>(), removal.removed)
          assertEquals(1, removal.kept)
          assertEquals(listOf("Alps 2024"), removal.albums)
        }
      }
    }
  }

  @Test
  fun `stock Immich has no spaces, and that is said`() {
    if (hasSpaces) return
    answering("space-remove") { app, _ ->
      val refused = runCatching { app.collections.removeFromSpace(id("space"), listOf(id("a"), id("b"))) }.exceptionOrNull()
      assertEquals(AppError.Unsupported, (refused as AppException).error)
    }
  }

  @Test
  fun `how much hiding would hide`() {
    for ((fixture, album) in listOf("hide-preview" to null, "hide-preview-album" to id("album"))) answering(fixture) { app, contract ->
      val preview = app.collections.hidePreview(id("space"), album)
      assertEquals(emptyList<String>(), contract.unmatched)
      if (server == "gallery") assertEquals(0 to 0, preview!!.hidden to preview.retained) else assertNull(preview)
    }
  }

  @Test
  fun `a space's description that is edited to the one it has is sent all the same`() {
    if (!hasSpaces) return
    answering("space-describe") { app, contract ->
      app.collections.start(CollectionChange.EditSpace(id("space"), description = "")).await()
      assertNotNull(contract.served.singleOrNull())
    }
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun servers() = listOf("gallery", "old", "immich")
  }
}
