package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.Backoff
import de.opennoodle.gallery.core.device.Phone
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.data
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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
import java.io.InputStream
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.random.Random

/**
 * Against the servers of `tools/testserver.sh up`, when `GNA_TESTSERVERS` is set (and `GNA_SET`, `GNA_PORT_OFFSET` as there). The
 * truth is what the server answers to another client of the same user.
 */
@RunWith(Parameterized::class)
class BackupEndToEndTest(private val variant: String, port: Int) {
  @get:Rule val folder = TemporaryFolder()

  private val address = "http://127.0.0.1:${port + (System.getenv("GNA_PORT_OFFSET")?.toInt() ?: 0)}/api"
  private val isGallery = variant != "immich"

  @Before
  fun wanted() = assumeTrue(System.getenv("GNA_TESTSERVERS") != null)

  private val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()

  private inner class Api(val token: String?, val userId: String = "") {
    fun call(method: String, path: String, body: JsonElement? = null): JsonElement? {
      val content = body?.toString()?.toRequestBody("application/json".toMediaType()) ?: if (method in setOf("POST", "PUT", "PATCH")) "".toRequestBody() else null
      val request = Request.Builder().url("$address$path").method(method, content).apply { token?.let { header("Authorization", "Bearer $it") } }
      return send(request.build()).let { (code, text) ->
        check(code in 200..299) { "$method $path $code $text" }
        if (text.isEmpty()) null else Json.parseToJsonElement(text)
      }
    }

    fun upload(bytes: ByteArray, name: String = "other.png", checksum: String? = null): Pair<Int, String> {
      val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("deviceAssetId", name).addFormDataPart("deviceId", "e2e")
        .addFormDataPart("fileCreatedAt", AT).addFormDataPart("fileModifiedAt", AT).addFormDataPart("assetData", name, bytes.toRequestBody()).build()
      val request = Request.Builder().url("$address/assets").header("Authorization", "Bearer $token").post(form)
      checksum?.let { request.header("x-immich-checksum", it) }
      return send(request.build())
    }

    fun id(upload: Pair<Int, String>) = Json.parseToJsonElement(upload.second).text("id").also { check(upload.first == 201) { "$upload" } }

    private fun send(request: Request) = http.newCall(request).execute().use { it.code to it.body.string() }

    fun asset(id: String) = call("GET", "/assets/$id")!!.jsonObject

    /** What the server has of these bytes. */
    fun find(bytes: ByteArray): JsonObject {
      val sha1 = Cloud.hex(bytes)
      val answer = call("POST", "/assets/bulk-upload-check", data("assets" to JsonArray(listOf(data("id" to "x", "checksum" to sha1)))))
      return answer!!.jsonObject.getValue("results").jsonArray.single().jsonObject
    }

    fun delete(id: String, force: Boolean) = call("DELETE", "/assets", data("ids" to ids(id), "force" to force))

    fun ids(vararg ids: String) = JsonArray(ids.map(::JsonPrimitive))

    fun count() = call("GET", "/assets/statistics")!!.text("total").toInt()
  }

  private fun JsonElement?.text(name: String) = this!!.jsonObject.getValue(name).jsonPrimitive.content

  private fun login(email: String): Api {
    val answer = Api(null).call("POST", "/auth/login", data("email" to email, "password" to "password"))
    return Api(answer.text("accessToken"), answer.text("userId"))
  }

  private val admin by lazy { login("alice@test.local") }

  private fun newUser(): Api {
    val email = "backup-${Random.nextLong(Long.MAX_VALUE)}@test.local"
    admin.call("POST", "/admin/users", data("email" to email, "password" to "password", "name" to "Me", "shouldChangePassword" to false))
    return login(email)
  }

  private fun container(service: String) = "gna-testserver${System.getenv("GNA_SET")?.let { "-$it" }.orEmpty()}-$variant-$service-1"

  private fun docker(vararg args: String): String {
    val process = ProcessBuilder("docker", *args).redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().readText()
    check(process.waitFor() == 0) { output }
    return output.trim()
  }

  private fun sql(statement: String) = docker("exec", container("database"), "psql", "-U", "postgres", "-d", "immich", "-tAc", statement)

  private fun restartServer() {
    docker("restart", "-t", "1", container("server"))
    val until = System.nanoTime() + 60_000_000_000
    while (runCatching { Api(null).call("GET", "/server/ping") }.isFailure) {
      check(System.nanoTime() < until) { "the server did not come back" }
      Thread.sleep(200)
    }
  }

  /** A real photo, without EXIF. */
  private fun png(size: Int = 32): ByteArray {
    val image = BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
    for (x in 0 until size) for (y in 0 until size) image.setRGB(x, y, Random.nextInt())
    return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
  }

  private val install by lazy { Install(folder.newFolder()).also { it.phone.now = 1_700_000_000 } }

  private fun add(name: String, bytes: ByteArray = png(), folder: String = Phone.CAMERA): Phone.File {
    install.phone.now++
    return install.phone.add(name, folder).also { it.bytes = bytes }
  }

  private fun app(user: Api, block: suspend App.() -> Unit) = runBlocking {
    App(install, address.toHttpUrl(), limits = UploadLimits(parallel = 3)).use { app ->
      try {
        withTimeout(120_000) {
          if (install.stored.secret == null) {
            // Its own session, so that what `user` does elsewhere is another device.
            app.signIn(AccountKey(RemoteId.parse(user.userId)!!, "here"), login(user.call("GET", "/users/me").text("email")).token!!)
            app.turn(true)
            app.choose(Phone.CAMERA)
          }
          app.block()
        }
      } catch (e: Throwable) {
        println(app.logged.joinToString("\n"))
        throw e
      }
    }
  }

  private suspend fun App.totals() = status().totals!!

  /** The server leaves what it is still working on out of its streams. */
  private suspend fun App.settle(): BackupTotals {
    val end = System.nanoTime() + 60_000_000_000
    while (totals().confirming > 0 && System.nanoTime() < end) {
      delay(500)
      run()
    }
    return totals()
  }

  private val TRIPS = "Pictures/Trips/"

  private fun done(uploaded: Int, result: RunResult) = assertEquals("$variant $result", Stop.Done to uploaded, result.stop to result.uploaded)

  @Test
  fun `what is uploaded is what was on the phone, with all that is said of it`() {
    val me = newUser()
    app(me) {
      val names = listOf("plain.png", "Ünï 🙂 日本.png", "a \"quoted\" name.png", "UPPER.PNG")
      val files = names.map { add(it) }
      phone.favorite(files[1])
      // A video that is none: the server stores it all the same.
      val clip = add("clip.mp4", png())
      phone.row = { file -> Phone().row(file).copy(name = file.name, durationMs = if (file === clip) 12_345 else null) }
      add("strange.xyz")
      done(5, backUp())
      for (file in files + clip) {
        val found = me.find(file.data)
        val asset = me.asset(found.text("assetId"))
        assertEquals(Base64.getEncoder().encodeToString(Cloud.bytes(Cloud.hex(file.data))), asset.text("checksum"))
        if (file !== files[2]) assertEquals("$variant: name", file.name, asset.text("originalFileName"))
        assertEquals("$variant: favorite of ${file.name}", "${file === files[1]}", asset.text("isFavorite"))
        assertEquals("$variant: taken", java.time.Instant.ofEpochSecond(file.second), java.time.Instant.parse(asset.text("fileCreatedAt")))
        assertEquals(java.time.Instant.ofEpochSecond(file.second), java.time.Instant.parse(asset.text("fileModifiedAt")))
      }
      println("$variant: a name with quotes becomes ${me.asset(me.find(files[2].data).text("assetId")).text("originalFileName")}, a duration ${me.asset(me.find(clip.data).text("assetId"))["duration"]}")
      assertEquals(listOf(5, 5, 1), settle().let { listOf(it.total, it.backedUp, it.notSupported) })
      done(0, backUp())
      assertEquals(5, me.count())
    }
  }

  @Test
  fun `what another device uploaded is not sent, before and after the check`() {
    val me = newUser()
    app(me) {
      val known = add("known.png")
      me.id(me.upload(known.data))
      done(0, backUp())
      val later = add("later.png")
      index()
      syncs()
      me.id(me.upload(later.data))
      done(0, run())
      val between = add("between.png", png(400))
      index()
      onStep = { if (it == "upload: before") me.id(me.upload(between.data)) }
      // The server answers from the header alone, and the client has sent everything by then (finding 5).
      done(1, run())
      onStep = { }
      run()
      assertEquals(3, settle().backedUp)
      assertEquals(3, me.count())
    }
  }

  @Test
  fun `in the trash it stays, and deleted for good it comes back`() {
    val me = newUser()
    app(me) {
      val photo = add("a.png")
      done(1, backUp())
      val id = me.find(photo.data).text("assetId")
      me.delete(id, force = false)
      syncs()
      done(0, run())
      assertEquals(1, settle().inServerTrash)
      assertEquals(mapOf(VerifyGroup.InServerTrash to 1), verified())
      me.delete(id, force = true)
      withTimeout(60_000) { while (me.find(photo.data).text("action") != "accept") delay(300) }
      syncs()
      done(1, run())
      assertEquals(1, settle().backedUp)
      assertTrue(id != me.find(photo.data).text("assetId"))
    }
  }

  /** The names of the user's own albums, each with how many there are of it and what is in it. */
  private fun Api.albums(): Map<String, List<Set<String>>> = call("GET", "/albums")!!.jsonArray.map { it.jsonObject }.filter { album -> album.getValue("albumUsers").jsonArray.any { it.jsonObject["role"]?.jsonPrimitive?.content == "owner" && it.jsonObject.getValue("user").text("id") == userId } }
    .groupBy({ it.text("albumName") }) { album -> albumAssets(album.text("id")) }

  private fun Api.albumAssets(id: String): Set<String> =
    call("POST", "/search/metadata", data("albumIds" to ids(id), "size" to 1000))!!.jsonObject.getValue("assets").jsonObject.getValue("items").jsonArray
      .map { it.text("originalFileName") }.toSet()

  @Test
  fun `device albums go into server albums of their names, once, and what the user took out stays out`() {
    val me = newUser()
    val byHand = me.id(me.upload(png(), "by hand.png"))
    me.call("POST", "/albums", data("albumName" to "Trips", "assetIds" to me.ids(byHand)))
    app(me) {
      choose(TRIPS)
      engine.choose(account, BackupSettings(true, syncAlbums = true))
      add("a.png", folder = TRIPS)
      add("b.png", folder = TRIPS)
      val elsewhere = add("elsewhere.png", folder = TRIPS)
      me.id(me.upload(elsewhere.data, "elsewhere.png"))
      add("c.png")
      done(3, backUp())
      settle()
      engine.organize()
      assertEquals("$variant", mapOf("Trips" to listOf(setOf("by hand.png", "a.png", "b.png", "elsewhere.png")), "Camera" to listOf(setOf("c.png"))), me.albums())
      val trips = me.call("GET", "/albums")!!.jsonArray.map { it.jsonObject }.single { it.text("albumName") == "Trips" }.text("id")
      me.call("DELETE", "/albums/$trips/assets", data("ids" to me.ids(me.find(install.phone.files.single { it.name == "a.png" }.data).text("assetId"))))
      assertEquals(Organized.Done(0), engine.organize())
      assertEquals(setOf("by hand.png", "b.png", "elsewhere.png"), me.albums().getValue("Trips").single())
      me.call("DELETE", "/albums/$trips")
      add("d.png", folder = TRIPS)
      done(1, backUp())
      assertEquals(Organized.Done(0), engine.organize())
      assertNull(me.albums()["Trips"])
      assertEquals(Organized.Done(4), engine.organize(relink = true))
      assertEquals(listOf(setOf("a.png", "b.png", "elsewhere.png", "d.png")), me.albums()["Trips"])
    }
  }

  @Test
  fun `two phones that begin at once make one album`() {
    val me = newUser()
    val other = Install(folder.newFolder()).also { it.phone.now = 1_800_000_000 }
    runBlocking {
      val apps = listOf(install, other).map { App(it, address.toHttpUrl(), limits = UploadLimits(parallel = 3)) }
      try {
        for ((i, app) in apps.withIndex()) {
          app.signIn(AccountKey(RemoteId.parse(me.userId)!!, "here"), login(me.call("GET", "/users/me").text("email")).token!!)
          app.turn(true)
          app.choose(TRIPS)
          app.engine.choose(app.account, BackupSettings(true, syncAlbums = true))
          app.phone.now++
          app.phone.add("$i.png", TRIPS).also { it.bytes = png() }
          app.index()
          app.syncs()
        }
        // Both have looked for the album before either makes it.
        val both = CompletableDeferred<Unit>()
        var waiting = 2
        for (app in apps) app.onStep = { step ->
          if (step == "create album: before") {
            if (synchronized(both) { --waiting } == 0) both.complete(Unit)
            withTimeout(30_000) { both.await() }
          }
        }
        withTimeout(120_000) { coroutineScope { apps.map { async { it.run() } }.forEach { it.await() } } }
        assertTrue("both made one", both.isCompleted)
        for (app in apps) app.engine.organize()
      } finally {
        apps.forEach { it.close() }
      }
    }
    assertEquals("$variant", mapOf("Trips" to listOf(setOf("0.png", "1.png"))), me.albums())
  }

  private suspend fun App.verified() = settle().let { (engine.verify() as VerifyOutcome.Checked).result.also { assertFalse("$variant", it.resynced) }.counts }

  @Test
  fun `trashed by another device since the last sync it is found to be`() {
    val me = newUser()
    app(me) {
      val photo = add("a.png")
      index()
      syncs()
      val id = me.id(me.upload(photo.data))
      me.delete(id, force = false)
      done(0, run())
      run()
      assertEquals(1, settle().inServerTrash)
    }
  }

  @Test
  fun `a duplicate that was resolved is not sent, and its state follows the one that was kept`() {
    assumeTrue(isGallery && sql("SELECT count(*) FROM information_schema.tables WHERE table_name = 'asset_duplicate_checksum'") == "1")
    val me = newUser()
    app(me) {
      val kept = me.id(me.upload(png()))
      val photo = add("a.png")
      sql("INSERT INTO asset_duplicate_checksum (\"assetId\", \"ownerId\", checksum) VALUES ('$kept', '${me.userId}', decode('${Cloud.hex(photo.data)}', 'hex'))")
      done(0, backUp())
      assertEquals(1, settle().keptAsDuplicate)
      assertEquals(mapOf(VerifyGroup.KeptAsDuplicate to 1), verified())
      me.delete(kept, force = false)
      syncs()
      run()
      assertEquals(1, totals().needsAttention)
      assertEquals(mapOf(VerifyGroup.NeedsAttention to 1), verified())
      me.delete(kept, force = true)
      withTimeout(60_000) { while (me.find(photo.data).text("action") != "accept") delay(300) }
      repeat(4) {
        syncs()
        run()
      }
      assertEquals(1, settle().backedUp)
    }
  }

  @Test
  fun `an edit goes on top of what it replaces`() {
    val me = newUser()
    app(me) {
      val photo = add("a.png")
      done(1, backUp())
      val original = me.find(photo.data).text("assetId")
      settle()
      phone.edit(photo, png())
      done(1, backUp())
      val edited = me.find(photo.data).text("assetId")
      settle()
      fun stack() = me.call("GET", "/stacks")!!.jsonArray.single().jsonObject
      assertEquals(edited, stack().text("primaryAssetId"))
      assertEquals(setOf(original, edited), stack().getValue("assets").jsonArray.map { it.text("id") }.toSet())
      settle()
      phone.edit(photo, png())
      done(1, backUp())
      settle()
      assertEquals(3, stack().getValue("assets").jsonArray.size)
      assertEquals(emptyList<PendingFollowup>(), journal.followups(account))
      assertEquals(1, settle().backedUp)
    }
  }

  @Test
  fun `locked photos are backed up and not checkable`() {
    val me = newUser()
    app(me) {
      val photo = add("a.png")
      done(1, backUp())
      me.call("PUT", "/assets", data("ids" to me.ids(me.find(photo.data).text("assetId")), "visibility" to "locked"))
      syncs()
      done(0, run())
      assertEquals(1, settle().backedUp)
      assertEquals(mapOf(VerifyGroup.BackedUpNotCheckable to 1), verified())
    }
  }

  @Test
  fun `the server goes away in the middle of an upload`() {
    val me = newUser()
    app(me) {
      val photo = add("large.png", png(1_000))
      index()
      syncs()
      val half = CompletableDeferred<Unit>()
      phone.faults["large.png"] = { file -> slow(file.data, half) }
      coroutineScope {
        val running = async { run() }
        half.await()
        restartServer()
        println("$variant: ${running.await()}")
      }
      assertEquals("$variant: nothing torn", "accept", me.find(photo.data).text("action"))
      val attempt = journal.attempts(account).single()
      assertEquals(AttemptPhase.Checking, attempt.phase)
      phone.faults.clear()
      install.clock = attempt.nextAt
      connection.check()
      done(1, run())
      run()
      assertEquals(1, settle().backedUp)
      assertEquals(1, me.count())
    }
  }

  /** Half of it, then nothing for three seconds, then the rest, slowly. */
  private fun slow(bytes: ByteArray, half: CompletableDeferred<Unit>) = object : InputStream() {
    private val from = bytes.inputStream()
    private var read = 0
    override fun read(): Int = throw UnsupportedOperationException()
    override fun read(b: ByteArray, off: Int, len: Int): Int {
      if (read > bytes.size / 2) {
        if (half.complete(Unit)) Thread.sleep(3_000)
        Thread.sleep(50)
      }
      return from.read(b, off, len).also { read += maxOf(it, 0) }
    }
  }

  @Test
  fun `the process ends while the server has it and before it is written down`() {
    val me = newUser()
    install.phone.now++
    val photo = add("a.png")
    runBlocking {
      App(install, address.toHttpUrl(), killAt = { it == "upload: after" }).use { app ->
        app.signIn(AccountKey(RemoteId.parse(me.userId)!!, "here"), login(me.call("GET", "/users/me").text("email")).token!!)
        app.turn(true)
        app.choose(Phone.CAMERA)
        app.index()
        assertTrue(runCatching { app.run() }.exceptionOrNull() is Killed)
      }
    }
    assertEquals("reject", me.find(photo.data).text("action"))
    app(me) {
      assertEquals(AttemptPhase.Sending, journal.attempts(account).single().phase)
      assertEquals(0, run().uploaded)
      run()
      assertEquals(1, settle().backedUp)
      assertEquals(1, me.count())
    }
  }

  @Test
  fun `other bytes than those that were hashed do not become a photo`() {
    val me = newUser()
    app(me) {
      val photo = add("a.png")
      index()
      syncs()
      val before = photo.data
      // Within the second and as long as before: nothing but its bytes tells.
      val bytes = before.clone().also { it[it.size - 20]++ }
      photo.bytes = bytes
      assertEquals(0, run().uploaded)
      assertEquals(0, me.count())
      install.clock += Backoff.LONGEST
      done(1, run())
      assertEquals("reject", me.find(bytes).text("action"))
      assertEquals("accept", me.find(before).text("action"))
    }
    // What the server itself does with a wrong header.
    val (code, text) = me.upload(png(), checksum = Cloud.hex(png()))
    println("$variant: other bytes than the header says: $code $text")
    if (variant == "gallery") assertEquals(400, code)
  }

  @Test
  fun `a full quota`() {
    val me = newUser()
    admin.call("PUT", "/admin/users/${me.userId}", data("quotaSizeInBytes" to 2_000))
    app(me) {
      add("a.png", png(64))
      val result = backUp()
      assertEquals("$variant", Stop.Blocked(GlobalReason.QuotaFull) to 0, result.stop to result.uploaded)
      admin.call("PUT", "/admin/users/${me.userId}", data("quotaSizeInBytes" to 10_000_000))
      done(1, run())
    }
  }

  @Test
  fun `what the user asks for goes where it is to go`() {
    val me = newUser()
    app(me) {
      turn(false)
      val photo = add("private.png", folder = "Pictures/Private/")
      index()
      val album = me.call("POST", "/albums", data("albumName" to "Holiday")).text("id")
      val destinations = mutableListOf<Destination>(Destination.Album(RemoteId.parse(album)!!))
      var space = ""
      if (isGallery) {
        space = me.call("POST", "/shared-spaces", data("name" to "Family")).text("id")
        destinations += Destination.Space(RemoteId.parse(space)!!)
      }
      engine.request(listOf(key(photo)), destinations)
      assertEquals(1, run().uploaded)
      val id = me.find(photo.data).text("assetId")
      val inAlbum = me.call("GET", "/timeline/buckets?albumId=$album")!!.jsonArray.sumOf { it.text("count").toInt() }
      assertEquals("$variant", 1, inAlbum)
      if (isGallery) assertEquals(1, me.call("GET", "/timeline/buckets?spaceId=$space")!!.jsonArray.sumOf { it.text("count").toInt() })
      assertEquals(emptyList<PendingFollowup>(), journal.followups(account))
      assertEquals(id, me.asset(id).text("id"))
      assertNull(journal.attempts(account).singleOrNull())
    }
  }

  @Test
  fun `everything is verified, and what a restored server forgot is uploaded again`() {
    val me = newUser()
    app(me) {
      val photos = List(5) { add("$it.png") }
      done(5, backUp())
      assertEquals(mapOf(VerifyGroup.BackedUp to 5), verified())
      // As after a restore: gone, and no one is told.
      val id = me.find(photos[0].data).text("assetId")
      sql("ALTER TABLE asset DISABLE TRIGGER USER; DELETE FROM asset WHERE id = '$id'; ALTER TABLE asset ENABLE TRIGGER USER")
      syncs()
      assertEquals("believed as before", 5, totals().backedUp)
      val result = (engine.verify() as VerifyOutcome.Checked).result
      assertEquals(mapOf(VerifyGroup.BackedUp to 4, VerifyGroup.Missing to 1), result.counts)
      assertTrue("$variant", result.resynced)
      done(1, run())
      assertEquals(mapOf(VerifyGroup.BackedUp to 5), verified())
    }
  }

  companion object {
    private const val AT = "2024-03-01T10:00:00.000Z"

    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun servers() = listOf(arrayOf<Any>("gallery", 24811), arrayOf<Any>("old", 24812), arrayOf<Any>("immich", 24813))
  }
}
