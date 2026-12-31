package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.PhotoTags
import de.opennoodle.gallery.core.api.zoneOf
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.random.Random

/**
 * Every change against the servers of `tools/testserver.sh up` (see [SyncEndToEndTest]): what is written here when the server has
 * confirmed it has to be what the server itself then streams.
 */
@RunWith(Parameterized::class)
class MutationEndToEndTest(private val variant: String, port: Int) {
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

    fun asset(id: String) = call("GET", "/assets/$id")!!.jsonObject

    fun upload(name: String): String {
      val image = BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB)
      for (x in 0 until 64) for (y in 0 until 48) image.setRGB(x, y, Random.nextInt())
      val bytes = ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
      val at = "2024-03-01T10:00:00.000Z"
      val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("deviceAssetId", name).addFormDataPart("deviceId", "e2e")
        .addFormDataPart("fileCreatedAt", at).addFormDataPart("fileModifiedAt", at)
        .addFormDataPart("assetData", "$name.jpg", bytes.toRequestBody("image/jpeg".toMediaType())).build()
      val request = Request.Builder().url("$address/assets").header("Authorization", "Bearer $token").post(form).build()
      return http.newCall(request).execute().use { Json.parseToJsonElement(it.body.string()).jsonObject.text("id") }
    }
  }

  private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
  private fun JsonElement?.text(name: String) = this!!.jsonObject.text(name)
  private fun json(vararg values: Pair<String, Any?>) = SyncServerModel.data(*values)
  private fun ids(vararg ids: String) = JsonArray(ids.map(::JsonPrimitive))
  private fun id(text: String) = RemoteId.parse(text)!!
  private fun some(vararg ids: String) = ids.map(::id)

  private fun login(email: String): Api = Api(null).call("POST", "/auth/login", json("email" to email, "password" to "password")).let { Api(it.text("accessToken"), it.text("userId")) }

  private val admin by lazy { login("alice@test.local") }

  private fun newUser(name: String): Api {
    val email = "$name-${Random.nextLong(Long.MAX_VALUE)}@test.local"
    admin.call("POST", "/admin/users", json("email" to email, "password" to "password", "name" to name, "shouldChangePassword" to false))
    return login(email)
  }

  private inner class App(user: Api) : AutoCloseable {
    val rig = Rig(folder.newFolder(), address.toHttpUrl())

    init {
      runBlocking {
        rig.sessions.signIn(
          AccountKey(id(user.userId), "here"), SessionSecret(address, login(user.call("GET", "/users/me").text("email")).token!!, SignedInUser("", "")),
        )
      }
    }

    /** As the app reads it: the endpoint and the stream came together. */
    val declared: Set<String>? by lazy {
      (admin.call("GET", "/server/features")!!.jsonObject["syncRequestTypes"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet()
    }
    val mutations = AssetMutations(
      rig.scope, rig.sessions, rig.connection, rig.db,
      { Capabilities(if (declared?.contains("AssetFavoritesV1") == true) setOf(Capability.ViewerFavorites, Capability.Trash) else setOf(Capability.Trash), true) },
      log = { _, text, e -> rig.logged += "$text $e" }, step = 2,
    )

    suspend fun perform(mutation: Mutation): MutationResult = mutations.start(mutation).await()

    suspend fun well(mutation: Mutation): MutationResult = perform(mutation).also { assertTrue("$variant: $mutation ${it.error} ${rig.logged}", it.isSuccess && it.failed.isEmpty()) }

    suspend fun syncs() = assertEquals(SyncResult.Complete(emptySet()), rig.sync())

    /** Until the server has read what was uploaded, and stays as it is. */
    suspend fun settles() = withTimeout(90_000) {
      do {
        delay(1_000)
        syncs()
        val exifs = rows("remote_exif").map { it.text("asset_id") }.toSet()
      } while (rows("remote_asset").any { it.text("id") !in exifs || it.text("thumb_hash") == "null" })
    }

    suspend fun rows(table: String) = (rig.tables()[table] as? JsonArray).orEmpty().map { it.jsonObject }
    suspend fun asset(id: String) = rows("remote_asset").singleOrNull { it.text("id") == id }
    suspend fun exif(id: String) = rows("remote_exif").single { it.text("asset_id") == id }
    suspend fun patches() = rig.db.read { long("SELECT count(*) FROM patch") }

    /** What is written of [tables], now and after the server has said how it is, apart from [ignored]. */
    suspend fun settled(vararg ids: String, ignored: Set<String> = emptySet(), stays: suspend () -> Unit) {
      stays()
      val before = ids.associateWith { asset(it)?.filterKeys { key -> key !in ignored } }
      syncs()
      stays()
      assertEquals(variant, before, ids.associateWith { asset(it)?.filterKeys { key -> key !in ignored } })
      syncs()
      assertEquals("$variant: nothing is left to settle", 0L, patches())
    }

    override fun close() = rig.close()
  }

  private fun app(user: Api, block: suspend App.() -> Unit) = runBlocking {
    App(user).use {
      it.settles()
      it.block()
    }
  }

  /** The server sets them itself. */
  private val times = setOf("updated_at", "deleted_at")

  @Test
  fun `favorite, archive and trash, and back`() {
    val me = newUser("me")
    val (a, b) = List(2) { me.upload("photo $it") }
    app(me) {
      well(Mutation.SetFavorite(some(a, b), true))
      settled(a, b, ignored = times) { assertEquals(listOf("true", "true"), listOf(a, b).map { asset(it)!!.text("is_favorite") }) }
      assertEquals("true", me.asset(a).text("isFavorite"))
      well(Mutation.SetFavorite(some(b), false))
      settled(a, b, ignored = times) { assertEquals(listOf("true", "false"), listOf(a, b).map { asset(it)!!.text("is_favorite") }) }

      val archived = well(Mutation.Archive(some(a, b)))
      settled(a, b, ignored = times) { assertEquals(listOf("archive", "archive"), listOf(a, b).map { asset(it)!!.text("visibility") }) }
      assertEquals("archive", me.asset(a).text("visibility"))
      well(archived.undo!!)
      settled(a, b, ignored = times) { assertEquals(listOf("timeline", "timeline"), listOf(a, b).map { asset(it)!!.text("visibility") }) }

      val trashed = well(Mutation.Trash(some(a)))
      settled(a, b, ignored = times) { assertTrue(asset(a)!!.text("deleted_at") != "null") }
      assertEquals("true", me.asset(a).text("isTrashed"))
      val restored = well(trashed.undo!!)
      settled(a, b, ignored = times) { assertEquals("null", asset(a)!!.text("deleted_at")) }
      assertEquals(Mutation.Trash(some(a)), restored.undo)
    }
  }

  @Test
  fun `what is locked, and what is deleted for good`() {
    val me = newUser("me")
    val (a, b, c) = List(3) { me.upload("photo $it") }
    app(me) {
      well(Mutation.Lock(some(a)))
      settled(a, ignored = times) { assertEquals("locked", asset(a)!!.text("visibility")) }
      // Without the PIN the server knows no locked photo.
      assertEquals(some(a).toSet(), perform(Mutation.Unlock(some(a))).failed.keys)
      assertEquals("locked", asset(a)!!.text("visibility"))

      well(Mutation.Trash(some(b, c)))
      well(Mutation.DeleteForever(some(b)))
      assertNull(asset(b))
      withTimeout(60_000) {
        do {
          delay(500)
          syncs()
          val here = asset(b)
          assertTrue("$variant: not back in the trash $here", here == null || here.text("visibility") == "hidden")
        } while (here != null || patches() > 0)
      }
      assertEquals(1, well(Mutation.EmptyTrash).count)
      assertNull(asset(c))
    }
  }

  @Test
  fun `all of the trash comes back`() {
    val me = newUser("me")
    val (a, b) = List(2) { me.upload("photo $it") }
    app(me) {
      well(Mutation.Trash(some(a, b)))
      assertEquals(2, well(Mutation.RestoreTrash).count)
      settled(a, b, ignored = times) { assertEquals(listOf("null", "null"), listOf(a, b).map { asset(it)!!.text("deleted_at") }) }
    }
  }

  @Test
  fun `someone else's photo among one's own`() {
    val me = newUser("me")
    val peer = newUser("peer")
    val (a, b) = List(2) { me.upload("photo $it") }
    val theirs = peer.upload("theirs")
    peer.call("POST", "/partners", json("sharedWithId" to me.userId))
    me.call("PUT", "/partners/${peer.userId}", json("inTimeline" to true))
    app(me) {
      val archived = perform(Mutation.Archive(some(a, theirs, b)))
      assertEquals("$variant ${archived.failed}", some(a, b).toSet() to some(theirs).toSet(), archived.done.toSet() to archived.failed.keys)
      settled(a, b, ignored = times) { assertEquals("archive", asset(a)!!.text("visibility")) }
      val liked = perform(Mutation.SetFavorite(some(theirs), true))
      if (variant == "gallery") {
        assertTrue(liked.isSuccess)
        settled(theirs, ignored = times) { assertEquals("true", asset(theirs)!!.text("is_favorite")) }
        assertEquals("it is mine, not theirs", "false", peer.asset(theirs).text("isFavorite"))
      } else {
        assertEquals("$variant takes it for own photos only", some(theirs).toSet(), liked.failed.keys)
        assertEquals("false", asset(theirs)!!.text("is_favorite"))
      }
    }
  }

  @Test
  fun `stacks and their covers`() {
    val me = newUser("me")
    val (a, b, c) = List(3) { me.upload("photo $it") }
    app(me) {
      well(Mutation.Stack(some(b, a)))
      val stack = asset(a)!!.text("stack_id")
      suspend fun cover() = rows("stack").single { it.text("id") == stack }.text("primary_asset_id")
      settled(a, b, c, ignored = times) { assertEquals(listOf(stack, "null"), listOf(b, c).map { asset(it)!!.text("stack_id") }) }
      assertEquals(b, cover())
      well(Mutation.SetStackCover(id(stack), id(a)))
      assertEquals(a, cover())
      syncs()
      assertEquals(a, cover())
      // One of a stack brings the stack along.
      well(Mutation.Stack(some(c, a)))
      val next = asset(c)!!.text("stack_id")
      syncs()
      for (photo in listOf(a, c)) assertEquals(next, asset(photo)!!.text("stack_id"))
      assertEquals("as the server has it", (me.asset(b)["stack"] as? JsonObject)?.text("id").toString(), asset(b)!!.text("stack_id"))
      well(Mutation.Unstack(some(a, c), setOf(id(next))))
      settled(a, c, ignored = times) { assertEquals("null", asset(a)!!.text("stack_id")) }
      assertEquals(me.call("GET", "/stacks")!!.jsonArray.size, rows("stack").size)
    }
  }

  @Test
  fun `the date is where the server puts it`() {
    val me = newUser("me")
    val a = me.upload("photo")
    app(me) {
      for (at in listOf("2020-05-06T07:08:09.010+02:00", "2021-01-01T00:30:00.000-03:30", "2022-02-02T12:00:00.000Z")) {
        well(Mutation.SetDateTime(some(a), OffsetDateTime.parse(at)))
        val here = asset(a)!!
        // The server reads it back from the file it writes it to.
        withTimeout(60_000) { while (Instant.parse(me.asset(a).text("localDateTime")).epochSecond != here.text("local_date_time").toLong() / 1000) delay(500) }
        syncs()
        syncs()
        val after = asset(a)!!
        assertEquals("$variant $at: the day", here.text("group_date"), after.text("group_date"))
        for (field in listOf("created_at", "local_date_time")) {
          assertEquals("$variant $at: $field, to the second", here.text(field).toLong() / 1000, after.text(field).toLong() / 1000)
        }
      }
    }
  }

  @Test
  fun `description, rating, place and tags`() {
    val me = newUser("me")
    val peer = newUser("peer")
    val (a, b) = List(2) { me.upload("photo $it") }
    val theirs = peer.upload("theirs")
    app(me) {
      suspend fun stays(field: String, value: String) {
        assertEquals("$variant $field", value, exif(a).text(field))
        syncs()
        assertEquals("$variant $field, from the server", value, exif(a).text(field))
      }
      well(Mutation.SetDescription(id(a), "Ünï \"🙂\""))
      stays("description", "Ünï \"🙂\"")
      well(Mutation.SetRating(id(a), 4))
      stays("rating", "4")
      well(Mutation.SetRating(id(a), null))
      stays("rating", "null")
      well(Mutation.SetLocation(some(a, b), 52.52, 13.405))
      stays("latitude", "52.52")
      stays("longitude", "13.405")
      val tagged = perform(Mutation.AddTags(some(a, b, theirs), emptySet(), setOf("trip/summer")))
      assertEquals("$variant ${tagged.error}", 2, tagged.count)
      val tag = me.call("GET", "/tags")!!.jsonArray.map { it.jsonObject }.single { it.text("value") == "trip/summer" }.text("id")
      assertEquals(listOf(tag), me.asset(a).getValue("tags").jsonArray.map { it.jsonObject.text("id") })
      assertEquals(emptyList<String>(), peer.asset(theirs)["tags"]?.jsonArray.orEmpty().map { it.jsonObject.text("id") })
      // The server reads the tag back from the file it writes it to, and would not know that it is gone.
      delay(5_000)
      well(Mutation.RemoveTag(some(a), id(tag)))
      withTimeout(20_000) { while (me.asset(a).getValue("tags").jsonArray.isNotEmpty()) delay(500) }
      syncs()
      syncs()
      assertEquals(0L, patches())
    }
  }

  @Test
  fun `the details sheet shows what was changed, and the tags the server has`() {
    val me = newUser("me")
    val peer = newUser("peer")
    val a = me.upload("photo")
    val theirs = peer.upload("theirs")
    app(me) {
      val details = CollectionRig(rig).collections
      well(Mutation.SetDateTime(some(a), OffsetDateTime.parse("2021-01-01T00:30:00.000-03:30")))
      well(Mutation.SetDescription(id(a), "By the lake"))
      well(Mutation.SetRating(id(a), 5))
      well(Mutation.SetLocation(some(a), 52.52, 13.405))
      assertEquals(2, perform(Mutation.AddTags(some(a), emptySet(), setOf("trip/summer", "Family"))).count)
      // The server writes the file and reads it back.
      withTimeout(60_000) {
        while (details.photoInfo(id(a)).first()?.exif?.timeZone == null) {
          delay(500)
          syncs()
        }
      }
      val exif = details.photoInfo(id(a)).first()!!.exif!!
      assertEquals(variant, Instant.parse("2021-01-01T04:00:00Z").toEpochMilli(), exif.takenAt)
      assertEquals("$variant ${exif.timeZone}", java.time.ZoneOffset.ofHoursMinutes(-3, -30), zoneOf(exif.timeZone)?.rules?.getOffset(Instant.EPOCH))
      assertEquals(variant, listOf("By the lake", "5"), listOf(exif.description, "${exif.rating}"))
      assertEquals(variant, de.opennoodle.gallery.core.model.GeoPoint(52.52, 13.405), exif.at)
      assertEquals(variant, "me", details.photoInfo(id(a)).first()!!.ownerName)
      val tags = (details.tags.on(id(a)) as PhotoTags.Known).tags
      assertEquals(variant, listOf("Family", "trip/summer"), tags.map { it.value })
      assertTrue(variant, details.tags.all()!!.map { it.value }.containsAll(listOf("Family", "trip/summer")))
      // Not the viewer's: the server says no, and the sheet says the tags are not known.
      assertTrue(variant, details.tags.on(id(theirs)) is PhotoTags.Failed)
      // The server reads the tags back from the file it writes, and for a while brings back one that was taken away (see above).
      delay(5_000)
      well(Mutation.RemoveTag(some(a), tags.first { it.value == "Family" }.id))
      withTimeout(20_000) { while ((details.tags.on(id(a)) as PhotoTags.Known).tags.map { it.value } != listOf("trip/summer")) delay(500) }
    }
  }

  @Test
  fun `albums, and the profile picture`() {
    val me = newUser("me")
    val (a, b) = List(2) { me.upload("photo $it") }
    val album = me.call("POST", "/albums", json("albumName" to "Holiday", "assetIds" to ids(a, b))).text("id")
    app(me) {
      suspend fun members() = rows("remote_album_asset").map { it.text("asset_id") }.toSet()
      assertEquals(setOf(a, b), members())
      well(Mutation.RemoveFromAlbum(id(album), some(a)))
      assertEquals(setOf(b), members())
      syncs()
      assertEquals(setOf(b), members())
      well(Mutation.SetAlbumCover(id(album), id(b)))
      syncs()
      assertEquals(b, rows("remote_album").single().text("thumbnail_asset_id"))
      val image = BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB)
      assertNull(mutations.setProfilePicture(ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()))
      val changed = rows("auth_user").single().text("profile_changed_at")
      syncs()
      assertEquals("true" to changed, rows("auth_user").single().let { it.text("has_profile_image") to it.text("profile_changed_at") })
    }
  }

  @Test
  fun `while a sync runs`() {
    val me = newUser("me")
    val photos = List(12) { me.upload("photo $it") }
    app(me) {
      repeat(6) { round ->
        // Something for the stream to bring about the same photos.
        me.call("PATCH", "/assets", json("ids" to ids(*photos.toTypedArray()), "isFavorite" to (round % 2 == 0)))
        val sync = rig.scope.async { rig.sync() }
        val half = photos.shuffled(Random(round)).take(6)
        val result = perform(if (round % 2 == 0) Mutation.Archive(half.map(::id)) else Mutation.Unarchive(half.map(::id)))
        assertTrue(result.isSuccess)
        val wanted = if (round % 2 == 0) "archive" else "timeline"
        sync.await()
        assertEquals("$variant round $round", setOf(wanted), half.map { asset(it)!!.text("visibility") }.toSet())
        syncs()
        syncs()
        assertEquals(0L, patches())
        for (photo in photos) {
          val server = me.asset(photo)
          assertEquals("$variant round $round", server.text("visibility") to server.text("isFavorite"), asset(photo)!!.let { it.text("visibility") to it.text("is_favorite") })
        }
      }
    }
  }

  private companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun variants() = listOf("gallery" to 24811, "old" to 24812, "immich" to 24813).map { arrayOf<Any>(it.first, it.second) }
  }
}
