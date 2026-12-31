package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.db.MainTimeline
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.junit.Assert.assertFalse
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
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.random.Random

/**
 * Against the servers of `tools/testserver.sh up`, when `GNA_TESTSERVERS` is set (and `GNA_SET`, `GNA_PORT_OFFSET` as there). The
 * truth is what the server answers to the same user, not what was sent to it.
 */
@RunWith(Parameterized::class)
class SyncEndToEndTest(private val variant: String, port: Int) {
  @get:Rule val folder = TemporaryFolder()

  private val address = "http://127.0.0.1:${port + (System.getenv("GNA_PORT_OFFSET")?.toInt() ?: 0)}/api"
  private val isGallery = variant != "immich"

  @Before
  fun wanted() = assumeTrue(System.getenv("GNA_TESTSERVERS") != null)

  // The server, as another client of a user would use it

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

    fun tryCall(method: String, path: String): JsonObject? = runCatching { call(method, path) }.getOrNull() as? JsonObject

    fun upload(name: String, at: String = "2024-03-01T10:00:00.000Z"): String {
      val image = BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB)
      for (x in 0 until 64) for (y in 0 until 48) image.setRGB(x, y, Random.nextInt())
      val bytes = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
      val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("deviceAssetId", name).addFormDataPart("deviceId", "e2e")
        .addFormDataPart("fileCreatedAt", at).addFormDataPart("fileModifiedAt", at)
        .addFormDataPart("assetData", "$name.png", bytes.toRequestBody("image/png".toMediaType())).build()
      val request = Request.Builder().url("$address/assets").header("Authorization", "Bearer $token").post(form).build()
      return http.newCall(request).execute().use { Json.parseToJsonElement(it.body.string()).jsonObject.text("id") }
    }

    fun ids(vararg ids: String) = JsonArray(ids.map(::JsonPrimitive))
  }

  private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
  private fun json(vararg values: Pair<String, Any?>) = SyncServerModel.data(*values)
  private fun JsonElement?.text(name: String) = this!!.jsonObject.text(name)

  private fun login(email: String): Api {
    val answer = Api(null).call("POST", "/auth/login", json("email" to email, "password" to "password"))
    return Api(answer.text("accessToken"), answer.text("userId"))
  }

  private val admin by lazy { login("alice@test.local") }

  private fun newUser(name: String): Api {
    val email = "$name-${Random.nextLong(Long.MAX_VALUE)}@test.local"
    admin.call("POST", "/admin/users", json("email" to email, "password" to "password", "name" to name, "shouldChangePassword" to false))
    return login(email)
  }

  private fun database(sql: String) = docker("exec", container("database"), "psql", "-U", "postgres", "-d", "immich", "-tAc", sql)

  private fun container(service: String) = "gna-testserver${System.getenv("GNA_SET")?.let { "-$it" }.orEmpty()}-$variant-$service-1"

  private fun docker(vararg args: String): String {
    val process = ProcessBuilder("docker", *args).redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().readText()
    check(process.waitFor() == 0) { output }
    return output.trim()
  }

  private fun restartServer() {
    docker("restart", "-t", "1", container("server"))
    val until = System.nanoTime() + 60_000_000_000
    while (runCatching { Api(null).call("GET", "/server/ping") }.isFailure) {
      check(System.nanoTime() < until) { "the server did not come back" }
      Thread.sleep(200)
    }
  }

  // The app of a user

  private suspend fun app(user: Api, dir: File = folder.newFolder(), stored: StoredSession = StoredSession(), faults: Faults = Faults { }): Rig {
    val rig = Rig(dir, address.toHttpUrl(), stored = stored, faults = faults)
    if (stored == StoredSession()) {
      // Its own session, so that what `user` does elsewhere is another device.
      rig.sessions.signIn(AccountKey(RemoteId.parse(user.userId)!!, "here"), SessionSecret(address, sessionOf(user), SignedInUser("", "")))
    }
    return rig
  }

  private fun sessionOf(user: Api): String = login(user.call("GET", "/users/me").text("email")).token!!

  private suspend fun Rig.syncs() = assertEquals(SyncResult.Complete(emptySet()), sync())

  /** Until the server has read what was uploaded, which it does when it gets to it. */
  private suspend fun Rig.settles() = withTimeout(60_000) {
    do {
      delay(1_000)
      syncs()
      val exifs = rows("remote_exif").map { it.text("asset_id") }.toSet()
    } while (assets().keys.any { it !in exifs })
  }

  private suspend fun Rig.rows(table: String) = (tables()[table] as? JsonArray).orEmpty().map { it.jsonObject }

  private suspend fun Rig.assets() = rows("remote_asset").associateBy { it.text("id") }

  private suspend fun Rig.timeline(): Set<String> = db.read {
    val keys = MainTimeline(session.account).snapshot(this, 1).let { s -> List(s.size) { s.keyLow(it) } }
    val ids = query("SELECT row_key, id FROM remote_asset") { it.long(0) to "${it.id(1)}" }.toMap()
    keys.mapTo(HashSet()) { ids.getValue(it) }
  }

  // The same by the server's account

  private fun serverTimeline(user: Api): Set<String> {
    val query = "visibility=timeline&withPartners=true&withStacked=true" + if (isGallery) "&withSharedSpaces=true" else ""
    return user.call("GET", "/timeline/buckets?$query")!!.jsonArray.flatMapTo(HashSet()) { bucket ->
      user.call("GET", "/timeline/bucket?$query&timeBucket=${bucket.jsonObject.text("timeBucket")}")!!.jsonObject
        .getValue("id").jsonArray.map { it.jsonPrimitive.content }
    }
  }

  private fun millis(time: JsonElement?) = (time as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { Instant.parse(it.content).toEpochMilli().toString() } ?: "null"

  private fun check(user: Api, rig: Rig) = runBlocking {
    assertEquals("$variant: the timeline", serverTimeline(user), rig.timeline())
    val exifs = rig.rows("remote_exif").associateBy { it.text("asset_id") }
    val albums = user.call("GET", "/albums")!!.jsonArray.map { it.jsonObject } +
      user.call("GET", "/albums?shared=true")!!.jsonArray.map { it.jsonObject }
    assertEquals("$variant: albums", albums.associate { it.text("id") to it.text("albumName") }, rig.rows("remote_album").associate { it.text("id") to it.text("name") })
    for ((id, row) in rig.assets()) {
      val asset = user.tryCall("GET", "/assets/$id") ?: continue
      fun same(what: String, server: String, here: String) = assertEquals("$variant: $what of ${row.text("name")}", server, here)
      same("name", asset.text("originalFileName"), row.text("name"))
      same("checksum", asset.text("checksum"), row.text("checksum"))
      same("owner", asset.text("ownerId"), row.text("owner_id"))
      same("favorite", asset.text("isFavorite"), row.text("is_favorite"))
      same("visibility", asset.text("visibility"), row.text("visibility"))
      same("taken", millis(asset["fileCreatedAt"]), row.text("created_at"))
      same("wall clock", millis(asset["localDateTime"]), row.text("local_date_time"))
      same("width", asset.text("width"), row.text("width"))
      same("height", asset.text("height"), row.text("height"))
      same("trash", asset.text("isTrashed"), "${row.text("deleted_at") != "null"}")
      same("stack", ((asset["stack"] as? JsonObject)?.text("id")).toString(), row.text("stack_id"))
      val exif = exifs.getValue(id)
      val server = asset["exifInfo"] as? JsonObject ?: continue
      for ((theirs, ours) in mapOf("description" to "description", "city" to "city", "make" to "make", "rating" to "rating", "fileSizeInByte" to "file_size")) {
        same(theirs, (server[theirs] as? JsonPrimitive)?.content ?: "null", exif.text(ours))
      }
    }
    assertEquals("$variant: stacks", user.call("GET", "/stacks")!!.jsonArray.associate { it.text("id") to it.text("primaryAssetId") }, rig.rows("stack").filter { it.text("owner_id") == user.userId }.associate { it.text("id") to it.text("primary_asset_id") })
    if (isGallery) checkSpaces(user, rig)
  }

  private fun checkSpaces(user: Api, rig: Rig) = runBlocking {
    val spaces = user.call("GET", "/shared-spaces")!!.jsonArray.map { it.jsonObject }
    assertEquals("$variant: spaces", spaces.associate { it.text("id") to it.text("name") }, rig.rows("shared_space").associate { it.text("id") to it.text("name") })
    for (space in spaces) {
      val id = space.text("id")
      val members = user.call("GET", "/shared-spaces/$id/members")!!.jsonArray.associate { it.text("userId") to it.text("role") }
      assertEquals("$variant: members", members, rig.rows("shared_space_member").filter { it.text("space_id") == id }.associate { it.text("user_id") to it.text("role") })
      val albums = user.call("GET", "/shared-spaces/$id/albums")!!.jsonArray.map { it.jsonObject }.map { it["id"]?.jsonPrimitive?.content ?: it.text("albumId") }.toSet()
      assertEquals("$variant: albums of ${space.text("name")}", albums, rig.rows("shared_space_album_link").filter { it.text("space_id") == id }.map { it.text("album_id") }.toSet())
      val query = "visibility=timeline&spaceId=$id"
      val server = user.call("GET", "/timeline/buckets?$query")!!.jsonArray.flatMapTo(HashSet()) { bucket ->
        user.call("GET", "/timeline/bucket?$query&timeBucket=${bucket.jsonObject.text("timeBucket")}")!!.jsonObject.getValue("id").jsonArray.map { it.jsonPrimitive.content }
      }
      val known = rig.assets().filterValues { it.text("visibility") == "timeline" && it.text("deleted_at") == "null" }
      val direct = rig.rows("shared_space_asset").filter { it.text("space_id") == id }.map { it.text("asset_id") }
      val byAlbum = rig.rows("shared_space_album_asset").filter { it.text("album_id") in albums }.map { it.text("asset_id") }
      val libraries = rig.rows("shared_space_library").filter { it.text("space_id") == id }.map { it.text("library_id") }
      val byLibrary = known.filterValues { it.text("library_id") in libraries }.keys
      assertEquals("$variant: photos of ${space.text("name")}", server, (direct + byAlbum + byLibrary).filter { it in known }.toSet())
    }
  }

  // Given

  private inner class Home {
    val me = newUser("me")
    val peer = newUser("peer")
    val mine = (1..5).map { me.upload("mine $it", "2024-03-0${it}T10:00:00.000Z") }
    val theirs = (1..4).map { peer.upload("theirs $it", "2024-04-0${it}T23:30:00.000Z") }
    val album = me.call("POST", "/albums", json("albumName" to "Holiday", "assetIds" to me.ids(mine[0], mine[1]))).text("id")
    var space = ""
    var spaceAlbum = ""

    init {
      me.call("PATCH", "/assets", json("ids" to me.ids(mine[1]), "isFavorite" to true))
      me.call("PATCH", "/assets", json("ids" to me.ids(mine[2]), "visibility" to "archive", "description" to "Ünï 🙂", "rating" to 4))
      me.call("POST", "/stacks", json("assetIds" to me.ids(mine[3], mine[4])))
      val shared = me.upload("in the trash")
      me.call("DELETE", "/assets", json("ids" to me.ids(shared), "force" to false))
      if (isGallery) {
        space = peer.call("POST", "/shared-spaces", json("name" to "Family")).text("id")
        peer.call("POST", "/shared-spaces/$space/members", json("userId" to me.userId, "role" to "editor"))
        peer.call("POST", "/shared-spaces/$space/assets", json("assetIds" to peer.ids(theirs[0])))
        spaceAlbum = peer.call("POST", "/albums", json("albumName" to "Space album", "assetIds" to peer.ids(theirs[1]))).text("id")
        peer.call("PUT", "/shared-spaces/$space/albums/$spaceAlbum")
      }
    }

    fun partner() {
      peer.call("POST", "/partners", json("sharedWithId" to me.userId))
      me.call("PUT", "/partners/${peer.userId}", json("inTimeline" to true))
    }
  }

  @Test
  fun `everything a user has, and what changes about it`() = runBlocking {
    val home = Home()
    val me = home.me
    val peer = home.peer
    app(me).use { rig ->
      rig.settles()
      check(me, rig)
      rig.syncs()
      check(me, rig)

      me.call("PATCH", "/assets", json("ids" to me.ids(home.mine[0]), "isFavorite" to true, "dateTimeOriginal" to "2020-05-06T07:08:09.000+02:00"))
      me.call("PATCH", "/assets", json("ids" to me.ids(home.mine[2]), "visibility" to "timeline"))
      me.call("DELETE", "/assets", json("ids" to me.ids(home.mine[1]), "force" to true))
      me.call("PATCH", "/albums/${home.album}", json("albumName" to "Renamed"))
      me.call("DELETE", "/albums/${home.album}/assets", json("ids" to me.ids(home.mine[0])))
      me.call("PUT", "/albums/${home.album}/assets", json("ids" to me.ids(home.mine[3])))
      me.upload("later")
      home.partner()
      rig.settles()
      check(me, rig)
      assertTrue("a partner's photos", home.theirs.all { it in rig.assets() })
      assertFalse("deleted for good", home.mine[1] in rig.assets())

      if (isGallery) {
        // Favorites are per viewer.
        if (variant == "gallery") me.call("PUT", "/assets/favorites", json("ids" to me.ids(home.theirs[2]), "isFavorite" to true))
        peer.call("POST", "/shared-spaces/${home.space}/assets", json("assetIds" to peer.ids(home.theirs[3])))
        peer.call("DELETE", "/shared-spaces/${home.space}/albums/${home.spaceAlbum}")
        rig.syncs()
        check(me, rig)
      }

      peer.call("DELETE", "/partners/${me.userId}")
      me.call("DELETE", "/albums/${home.album}")
      rig.syncs()
      check(me, rig)
      if (isGallery) {
        assertEquals("what only the partner path showed is gone", setOf(home.theirs[0], home.theirs[3]), home.theirs.filter { it in rig.assets() }.toSet())
        peer.call("DELETE", "/shared-spaces/${home.space}/members/${me.userId}")
        rig.syncs()
        check(me, rig)
      }
      assertEquals(emptyList<String>(), home.theirs.filter { it in rig.assets() })
    }
  }

  @Test
  fun `two users of one server see their own`() = runBlocking {
    val home = Home()
    home.partner()
    if (variant == "gallery") home.me.call("PUT", "/assets/favorites", json("ids" to home.me.ids(home.theirs[0]), "isFavorite" to true))
    val mine = app(home.me)
    val theirs = app(home.peer)
    for (rig in listOf(mine, theirs)) rig.settles()
    check(home.me, mine)
    check(home.peer, theirs)
    if (variant == "gallery") {
      assertEquals("true", mine.assets().getValue(home.theirs[0]).text("is_favorite"))
      assertEquals("false", theirs.assets().getValue(home.theirs[0]).text("is_favorite"))
    }
    // The same phone, the other user: nothing of the first is left.
    val before = mine.assets().keys
    mine.sessions.signIn(AccountKey(RemoteId.parse(home.peer.userId)!!, "here"), SessionSecret(address, sessionOf(home.peer), SignedInUser("", "")))
    assertEquals(emptyMap<String, JsonObject>(), mine.assets())
    assertTrue(before.isNotEmpty())
    listOf(mine, theirs).forEach { it.close() }
  }

  @Test
  fun `the server restarts in the middle of a stream`() = runBlocking {
    val home = Home()
    home.partner()
    var restarts = 0
    app(home.me, faults = { step ->
      if (step == "written AssetV2" && restarts++ == 0) restartServer()
    }).use { rig ->
      // Whether the acknowledgement reaches the new process or not, nothing is lost.
      val first = runCatching { rig.sync() }
      assertEquals(1, restarts)
      println("$variant: restarted in mid-stream: $first")
      rig.settles()
      check(home.me, rig)
    }
  }

  @Test
  fun `killed in the middle and started again`() = runBlocking {
    val home = Home()
    home.partner()
    val dir = folder.newFolder()
    val rig = app(home.me, dir, faults = { step -> if (step == "written PartnerAssetV2") throw Error("killed") })
    assertTrue(runCatching { rig.sync() }.isFailure)
    val copy = folder.newFolder()
    for (file in listOf("core.sqlite", "core.sqlite-wal")) File(dir, file).copyTo(File(copy, file))
    val stored = rig.stored
    rig.close()
    app(home.me, copy, stored).use {
      it.settles()
      check(home.me, it)
    }
  }

  @Test
  fun `the server asks for a reset`() = runBlocking {
    val home = Home()
    app(home.me).use { rig ->
      rig.settles()
      val before = rig.assets().keys
      // Deleted a month ago, and the server has forgotten that it did.
      home.me.call("DELETE", "/assets", json("ids" to home.me.ids(home.mine[0]), "force" to true))
      val audit = "asset_audit WHERE \"assetId\" = '${home.mine[0]}'"
      withTimeout(60_000) { while (database("SELECT count(*) FROM $audit") == "0") delay(200) }
      database("DELETE FROM $audit")
      rig.syncs()
      assertEquals("nothing says it is gone", before, rig.assets().keys)
      database("UPDATE session SET \"isPendingSyncReset\" = true WHERE \"userId\" = '${home.me.userId}'")
      val seen = mutableListOf<Int>()
      rig.onStep = { if (it.startsWith("written")) seen += runBlocking { rig.assets().size } }
      rig.syncs()
      assertTrue("$seen", seen.size > 2 && seen.dropLast(1).all { it >= before.size })
      assertFalse(home.mine[0] in rig.assets())
      check(home.me, rig)
    }
  }

  @Test
  fun `events bring an upload, an album and the config`() = runBlocking {
    val home = Home()
    val rig = app(home.me)
    val changes = MutableStateFlow(0)
    val coordinator = SyncCoordinator(
      rig.scope, rig.sessions, rig.connection, rig.db, rig.cache, rig.foreground, MutableStateFlow(ZoneId.of("UTC")), { _, text, e -> rig.logged += "$text $e" },
    ) { changes.value++ }
    rig.use {
      rig.foreground.value = true
      withTimeout(20_000) { coordinator.status.first { it.completedAt != null && !it.isRunning } }
      withTimeout(20_000) { changes.first { it == 1 } }
      delay(3_000)
      val uploaded = home.me.upload("by another device")
      withTimeout(40_000) { while (uploaded !in rig.assets()) delay(100) }
      home.me.call("PATCH", "/albums/${home.album}", json("albumName" to "By another device"))
      home.me.call("DELETE", "/assets", json("ids" to home.me.ids(home.mine[0]), "force" to false))
      withTimeout(40_000) { while (rig.assets().getValue(home.mine[0]).text("deleted_at") == "null") delay(100) }
      rig.settles()
      check(home.me, rig)
      val config = admin.call("GET", "/system-config")!!.jsonObject
      admin.call("PUT", "/system-config", config)
      withTimeout(20_000) { changes.first { it > 1 } }
      // Off the air, then back.
      restartServer()
      val later = home.me.upload("after the restart")
      withTimeout(60_000) { while (later !in rig.assets()) delay(100) }
    }
  }

  @Test
  fun `a library linked to a space`() = runBlocking {
    assumeTrue(isGallery)
    val home = Home()
    val path = "/e2e-${Random.nextLong(Long.MAX_VALUE)}"
    val files = folder.newFolder()
    for (i in 1..3) {
      val image = BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB).apply { for (x in 0 until 32) setRGB(x, x, Random.nextInt()) }
      ImageIO.write(image, "png", File(files, "library $i.png"))
    }
    docker("cp", files.path, "${container("server")}:$path")
    val library = admin.call("POST", "/libraries", json("ownerId" to admin.userId, "name" to "Library", "importPaths" to admin.ids(path))).text("id")
    admin.call("POST", "/libraries/$library/scan")
    val until = System.nanoTime() + 60_000_000_000
    while (admin.call("GET", "/libraries/$library/statistics").text("total") != "3" && System.nanoTime() < until) delay(500)
    val space = admin.call("POST", "/shared-spaces", json("name" to "With a library")).text("id")
    admin.call("POST", "/shared-spaces/$space/members", json("userId" to home.me.userId, "role" to "viewer"))
    admin.call("PUT", "/shared-spaces/$space/libraries", json("libraryId" to library))
    app(home.me).use { rig ->
      rig.settles()
      check(home.me, rig)
      assertEquals(3, rig.assets().values.count { it.text("library_id") == library })
      admin.call("DELETE", "/shared-spaces/$space/libraries/$library")
      rig.syncs()
      check(home.me, rig)
      assertEquals(0, rig.assets().values.count { it.text("library_id") == library })
    }
  }

  private companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun variants() = listOf("gallery" to 24811, "old" to 24812, "immich" to 24813).map { arrayOf<Any>(it.first, it.second) }
  }
}
