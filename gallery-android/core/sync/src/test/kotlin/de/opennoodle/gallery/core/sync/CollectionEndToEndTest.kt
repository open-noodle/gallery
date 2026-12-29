package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionResult
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.api.MemberPreference
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.random.Random

/**
 * Every change of albums and spaces against the servers of `tools/testserver.sh up` (see [SyncEndToEndTest]): what is written here
 * when the server has confirmed it has to be what the server itself then streams.
 */
@RunWith(Parameterized::class)
class CollectionEndToEndTest(private val variant: String, port: Int) {
  @get:Rule val folder = TemporaryFolder()

  private val address = "http://127.0.0.1:${port + (System.getenv("GNA_PORT_OFFSET")?.toInt() ?: 0)}/api"

  @Before
  fun wanted() = assumeTrue(System.getenv("GNA_TESTSERVERS") != null)

  private val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()

  private inner class Api(val token: String?, val userId: String = "") {
    fun call(method: String, path: String, body: JsonElement? = null): JsonElement? {
      val content = body?.toString()?.toRequestBody("application/json".toMediaType()) ?: if (method in setOf("POST", "PUT", "PATCH")) "".toRequestBody() else null
      val request = Request.Builder().url("$address$path").method(method, content).apply { token?.let { header("Authorization", "Bearer $it") } }
      http.newCall(request.build()).execute().use { response ->
        val text = response.body.string()
        check(response.isSuccessful) { "$method $path ${response.code} $text" }
        return if (text.isEmpty()) null else Json.parseToJsonElement(text)
      }
    }

    fun upload(name: String): String {
      val image = BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB)
      for (x in 0 until 64) for (y in 0 until 48) image.setRGB(x, y, Random.nextInt())
      val bytes = ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
      val at = "2024-03-01T10:00:00.000Z"
      val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("deviceAssetId", name).addFormDataPart("deviceId", "e2e")
        .addFormDataPart("fileCreatedAt", at).addFormDataPart("fileModifiedAt", at)
        .addFormDataPart("assetData", "$name.jpg", bytes.toRequestBody("image/jpeg".toMediaType())).build()
      val request = Request.Builder().url("$address/assets").header("Authorization", "Bearer $token").post(form).build()
      return http.newCall(request).execute().use { Json.parseToJsonElement(it.body.string()).text("id") }
    }
  }

  private fun JsonElement?.text(name: String) = this!!.jsonObject.getValue(name).jsonPrimitive.content
  private fun json(vararg values: Pair<String, Any?>) = SyncServerModel.data(*values)
  private fun id(text: String) = RemoteId.parse(text)!!
  private fun photo(id: String) = AssetRef(RowKey(0, id.hashCode().toLong()), id(id))

  private fun login(email: String): Api = Api(null).call("POST", "/auth/login", json("email" to email, "password" to "password")).let { Api(it.text("accessToken"), it.text("userId")) }

  private val admin by lazy { login("alice@test.local") }

  private fun newUser(name: String): Api {
    val email = "$name-${Random.nextLong(Long.MAX_VALUE)}@test.local"
    admin.call("POST", "/admin/users", json("email" to email, "password" to "password", "name" to name, "shouldChangePassword" to false))
    return login(email)
  }

  private val hasFolders get() = variant == "gallery"

  /** What each server sets itself, a moment later or not at all. */
  private val ignored = setOf("updated_at", "last_activity_at", "joined_at", "created_at", "added_by_id")
  private val tables = listOf(
    "remote_album", "remote_album_asset", "remote_album_user", "shared_space", "shared_space_member", "shared_space_asset", "shared_space_album",
    "shared_space_album_asset", "shared_space_album_link", "shared_space_album_folder", "shared_space_album_hidden", "partner",
  )

  private inner class App(user: Api) : AutoCloseable {
    val rig = Rig(folder.newFolder(), address.toHttpUrl())
    val app = CollectionRig(rig)

    init {
      runBlocking {
        rig.sessions.signIn(
          AccountKey(id(user.userId), "here"), SessionSecret(address, login(user.call("GET", "/users/me").text("email")).token!!, SignedInUser("", "")),
        )
      }
    }

    suspend fun syncs() = assertEquals(SyncResult.Complete(emptySet()), rig.sync())

    suspend fun rows(table: String) = (rig.tables()[table] as? JsonArray).orEmpty().map { it.jsonObject }

    /** Until the server has read what was uploaded. */
    suspend fun settles() = withTimeout(120_000) {
      do {
        delay(1_000)
        syncs()
        val exifs = rows("remote_exif").map { it.text("asset_id") }.toSet()
      } while (rows("remote_asset").any { it.text("id") !in exifs || it.text("thumb_hash") == "null" })
    }

    private suspend fun picture(): Map<String, Set<JsonObject>> {
      val all = rig.tables()
      return tables.associateWith { table -> (all[table] as? JsonArray).orEmpty().map { row -> JsonObject(row.jsonObject.filterKeys { it !in ignored }) }.toSet() }
    }

    /** What is here right after is what the server then says, and nothing is left to settle. */
    suspend fun does(change: CollectionChange, expect: suspend () -> Unit = {}): CollectionResult {
      val result = app.collections.start(change).await()
      assertTrue("$variant: $change ${result.error} ${result.failed} ${rig.logged}", result.isSuccess)
      stays("$change", expect)
      return result
    }

    suspend fun stays(what: String, expect: suspend () -> Unit = {}) {
      expect()
      val here = picture()
      syncs()
      val there = picture()
      for (table in tables) assertEquals("$variant $what: $table", here.getValue(table), there.getValue(table))
      expect()
      syncs()
      assertEquals("$variant $what: nothing is left to settle", 0L, rig.db.read { long("SELECT count(*) FROM patch") })
    }

    suspend fun refuses(change: CollectionChange, error: (AppError?) -> Boolean) {
      val before = picture()
      val result = app.collections.start(change).await()
      assertTrue("$variant: $change ${result.error}", error(result.error ?: result.failed.values.firstOrNull()))
      assertEquals(before, picture())
    }

    override fun close() = rig.close()
  }

  private fun app(user: Api, block: suspend App.() -> Unit) = runBlocking {
    App(user).use {
      it.settles()
      it.block()
    }
  }

  @Test
  fun `an album from its making to its end`() {
    val me = newUser("me")
    val ben = newUser("ben")
    val eve = newUser("eve")
    val (a, b, c) = List(3) { me.upload("photo $it") }
    app(me) {
      val album = does(CollectionChange.CreateAlbum("Alps", "of snow", listOf(id(a)))).created!!
      does(CollectionChange.EditAlbum(album, name = "Alps 2024", description = ""))
      does(CollectionChange.EditAlbum(album, order = AlbumOrder.OldestFirst, isActivityEnabled = false))
      if (variant == "gallery") does(CollectionChange.EditAlbum(album, createdAt = 1_588_748_889_000)) {
        assertEquals("1588748889000", rows("remote_album").single().text("created_at").let { runCatching { java.time.Instant.parse(it).toEpochMilli().toString() }.getOrDefault(it) })
      }
      val added = app.collections.add(CollectionTarget.Album(album), listOf(a, b, c).map(::photo)).await()
      assertEquals(listOf(id(b), id(c)) to listOf(id(a)), added.added to added.already)
      stays("photos")
      does(CollectionChange.EditAlbum(album, cover = id(c)))
      does(CollectionChange.AddAlbumUsers(album, listOf(id(ben.userId), id(eve.userId)))) { assertEquals(3, rows("remote_album_user").size) }
      does(CollectionChange.RemoveAlbumUser(album, id(eve.userId)))
      refuses(CollectionChange.LeaveAlbum(album)) { it is AppError.Validation }
      assertEquals("Alps 2024", app.collections.albums.first().single().name)
      App(ben).use { other ->
        other.syncs()
        assertEquals(3, other.app.collections.albums.first().single().photos)
        assertEquals("$variant an editor", "editor", other.app.collections.albums.first().single().role!!.name.lowercase())
        other.does(CollectionChange.EditAlbum(album, name = "Ben's"))
        other.refuses(CollectionChange.DeleteAlbum(album)) { it is AppError.Validation }
        other.does(CollectionChange.LeaveAlbum(album)) { assertEquals(0, other.rows("remote_album").size) }
      }
      syncs()
      assertEquals("Ben's", rows("remote_album").single().text("name"))
      does(CollectionChange.DeleteAlbum(album)) { assertEquals(0, rows("remote_album").size) }
      does(CollectionChange.CreateAlbum("Empty"))
    }
  }

  @Test
  fun `a space, its members and its photos`() {
    assumeTrue(variant != "immich")
    val me = newUser("me")
    val ben = newUser("ben")
    val (a, b) = List(2) { me.upload("photo $it") }
    val bens = ben.upload("ben's")
    app(me) {
      val space = does(CollectionChange.CreateSpace("Family", "all of us")).created!!
      does(CollectionChange.EditSpace(space, "The family", "", "green"))
      does(CollectionChange.ShowSpaceInTimeline(space, false))
      does(CollectionChange.ShowSpaceInTimeline(space, true))
      // An older Gallery takes it and leaves out what it does not know.
      if (variant == "gallery") for (choice in MemberPreference.entries) does(CollectionChange.SetMemberPreference(space, choice, true))
      does(CollectionChange.AddSpaceMembers(space, listOf(id(ben.userId)))) { assertEquals(2, rows("shared_space_member").size) }
      does(CollectionChange.SetSpaceRole(space, id(ben.userId), SpaceRole.Editor))
      does(CollectionChange.SpaceViewed(space))
      assertTrue(app.collections.add(CollectionTarget.Space(space), listOf(a, b).map(::photo)).await().isSuccess)
      stays("photos") { assertEquals(2, rows("shared_space_asset").size) }
      assertEquals(listOf(2, 2), app.collections.spaces.first().single().let { listOf(it.photos, it.members.size) })
      val removal = app.collections.removeFromSpace(space, listOf(id(a)))
      assertEquals(listOf(id(a)) to 0, removal.removed to removal.kept)
      stays("taken out") { assertEquals(1, rows("shared_space_asset").size) }
      App(ben).use { other ->
        other.settles()
        assertEquals(SpaceRole.Editor, other.app.collections.space(space).first()!!.role)
        assertTrue(other.app.collections.add(CollectionTarget.Space(space), listOf(photo(bens))).await().isSuccess)
        other.stays("ben's photo")
        val mixed = other.app.collections.add(CollectionTarget.Space(space), listOf(photo(bens), photo(a))).await()
        assertEquals("one that is not his refuses all", 2, mixed.left.size)
        other.refuses(CollectionChange.DeleteSpace(space)) { it == AppError.Forbidden }
        other.refuses(CollectionChange.AddSpaceMembers(space, listOf(id(admin.userId)))) { it == AppError.Forbidden }
        other.does(CollectionChange.LeaveSpace(space)) { assertEquals(0, other.app.collections.spaces.first().size) }
      }
      syncs()
      assertEquals(1, rows("shared_space_member").size)
      refuses(CollectionChange.LeaveSpace(space)) { it is AppError.Validation }
      does(CollectionChange.AddSpaceMembers(space, listOf(id(ben.userId))))
      does(CollectionChange.RemoveSpaceMember(space, id(ben.userId)))
      does(CollectionChange.DeleteSpace(space)) { assertEquals(0, rows("shared_space").size) }
    }
  }

  @Test
  fun `albums of a space and their folders`() {
    assumeTrue(variant != "immich")
    val me = newUser("me")
    val (a, b) = List(2) { me.upload("photo $it") }
    app(me) {
      val space = does(CollectionChange.CreateSpace("Family")).created!!
      val album = does(CollectionChange.CreateAlbum("Alps", assets = listOf(id(a), id(b)))).created!!
      does(CollectionChange.LinkAlbums(space, listOf(album))) { assertEquals(2, app.collections.space(space).first()!!.photos) }
      does(CollectionChange.ShowAlbumInSpace(space, album, false)) { assertEquals(0, app.collections.space(space).first()!!.photos) }
      does(CollectionChange.ShowAlbumInSpace(space, album, true))
      val kept = app.collections.removeFromSpace(space, listOf(id(a)))
      assertEquals(listOf("Alps"), kept.albums)
      val made = does(CollectionChange.CreateSpaceAlbum(space, "Made here")).created!!
      val added = app.collections.add(CollectionTarget.SpaceAlbum(space, made), listOf(photo(a))).await()
      assertTrue("${added.error}", added.isSuccess)
      stays("photo into an album of a space") { assertEquals(1, app.collections.spaceAlbums(space).first().albums.single { it.id == made }.photos) }
      does(CollectionChange.EditAlbum(made, name = "Renamed"))
      if (hasFolders) {
        val top = does(CollectionChange.CreateFolder(space, "Trips")).created!!
        val nested = does(CollectionChange.CreateFolder(space, "2024", top)).created!!
        val deep = does(CollectionChange.CreateFolder(space, "March", nested)).created!!
        does(CollectionChange.MoveSpaceAlbum(space, album, nested))
        does(CollectionChange.RenameFolder(space, nested, "2025"))
        refuses(CollectionChange.CreateFolder(space, "Trips")) { it is AppError.Validation }
        refuses(CollectionChange.MoveFolder(space, top, deep)) { it is AppError.Validation }
        does(CollectionChange.MoveFolder(space, deep, null))
        does(CollectionChange.MoveFolder(space, deep, nested))
        does(CollectionChange.DeleteFolder(space, nested)) {
          assertEquals(top, app.collections.spaceAlbums(space).first().albums.single { it.id == album }.folder)
          assertEquals(top, app.collections.spaceAlbums(space).first().folders.single { it.id == deep }.parent)
        }
        does(CollectionChange.MoveSpaceAlbum(space, album, null))
        does(CollectionChange.HideAlbumFromMyTimeline(space, album, true))
        does(CollectionChange.HideAlbumFromMyTimeline(space, album, false))
        does(CollectionChange.CreateSpaceAlbum(space, "In a folder", top))
      }
      does(CollectionChange.UnlinkAlbum(space, album))
      does(CollectionChange.DeleteAlbum(made))
    }
  }

  @Test
  fun `a stranger's things are refused, and change nothing here`() {
    val me = newUser("me")
    val ben = newUser("ben")
    val album = id(ben.call("POST", "/albums", json("albumName" to "Ben's")).text("id"))
    app(me) {
      refuses(CollectionChange.EditAlbum(album, name = "Mine")) { it is AppError.Validation }
      refuses(CollectionChange.DeleteAlbum(album)) { it is AppError.Validation }
      if (variant != "immich") {
        val space = id(ben.call("POST", "/shared-spaces", json("name" to "Ben's")).text("id"))
        refuses(CollectionChange.EditSpace(space, "Mine")) { it == AppError.Forbidden }
        refuses(CollectionChange.AddSpaceMembers(space, listOf(id(me.userId)))) { it == AppError.Forbidden }
        refuses(CollectionChange.LinkAlbums(space, listOf(album))) { it == AppError.Forbidden }
      } else {
        refuses(CollectionChange.CreateSpace("None")) { it == AppError.Unsupported }
      }
    }
  }

  @Test
  fun `partners, each way`() {
    val me = newUser("me")
    val ben = newUser("ben")
    val bens = ben.upload("bens")
    ben.call("POST", "/partners", json("sharedWithId" to me.userId))
    app(me) {
      assertEquals(listOf("ben" to false), app.collections.partners.first().sharedBy.map { it.user.name to it.inTimeline })
      does(CollectionChange.ShowPartnerInTimeline(id(ben.userId), true)) { assertEquals(true, app.collections.partners.first().sharedBy.single().inTimeline) }
      assertEquals(listOf(bens), rows("remote_asset").map { it.text("id") })
      does(CollectionChange.AddPartner(id(ben.userId))) { assertEquals(listOf("ben"), app.collections.partners.first().sharedWith.map { it.user.name }) }
      refuses(CollectionChange.AddPartner(id(ben.userId))) { it == AppError.Validation("Partner already exists") }
      does(CollectionChange.RemovePartner(id(ben.userId))) { assertEquals(0, app.collections.partners.first().sharedWith.size) }
      does(CollectionChange.RemovePartner(id(ben.userId)))
      does(CollectionChange.ShowPartnerInTimeline(id(ben.userId), false))
      ben.call("DELETE", "/partners/${me.userId}")
      syncs()
      assertEquals(0, app.collections.partners.first().sharedBy.size)
      assertEquals("and no photo of theirs stays", 0, rows("remote_asset").size)
      refuses(CollectionChange.ShowPartnerInTimeline(id(ben.userId), true)) { it is AppError.Validation }
    }
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun servers() = listOf(arrayOf<Any>("gallery", 24811), arrayOf<Any>("old", 24812), arrayOf<Any>("immich", 24813))
  }
}
