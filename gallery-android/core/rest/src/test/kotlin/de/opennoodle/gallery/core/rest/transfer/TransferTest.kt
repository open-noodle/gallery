package de.opennoodle.gallery.core.rest.transfer

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SessionStore
import de.opennoodle.gallery.core.api.ShareQuality
import de.opennoodle.gallery.core.api.SharedFile
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.api.TaskProgressStore
import de.opennoodle.gallery.core.api.TaskState
import de.opennoodle.gallery.core.api.facts
import de.opennoodle.gallery.core.api.shareQualities
import de.opennoodle.gallery.core.http.ClientIdentity
import de.opennoodle.gallery.core.http.FileLog
import de.opennoodle.gallery.core.http.NetworkState
import de.opennoodle.gallery.core.http.Redactor
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.http.SessionManager
import de.opennoodle.gallery.core.http.galleryHttpClient
import de.opennoodle.gallery.core.http.origin
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.LONG
import de.opennoodle.gallery.core.rest.awaitLong
import de.opennoodle.gallery.core.rest.patient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

/** Photos onto this phone, to another app, and as a link. */
class TransferTest {
  @get:Rule val folder = TemporaryFolder()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val me = id("me")

  /** What is kept under `/api`, as type and bytes; a missing one is a 404. */
  private val kept = HashMap<String, Pair<String, ByteArray>>()
  private val asked = CopyOnWriteArrayList<RecordedRequest>()
  private var before: (RecordedRequest) -> MockResponse? = { null }
  private val server = MockWebServer().apply {
    dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        if (path == "/api/users/me") return json("""{"id":"$me"}""")
        if (path == "/api/server/ping") return json("""{"res":"pong"}""")
        asked += request
        before(request)?.let { return it }
        val (type, bytes) = kept[path] ?: return json("""{"message":"Not found"}""", 404)
        return file(type, bytes)
      }
    }
    start()
  }

  private fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()
  private fun file(type: String, bytes: ByteArray) = MockResponse.Builder().addHeader("Content-Type", type).body(Buffer().write(bytes)).build()

  private val network = object : NetworkState {
    override val changes = MutableSharedFlow<Unit>()
    override fun isConnected() = true
    override fun fingerprint() = "home"
  }
  private val store = object : SessionStore {
    @Volatile var value = StoredSession()
    override suspend fun load() = value
    override suspend fun save(stored: StoredSession) {
      value = stored
    }

    override suspend fun destroySecret(reason: SessionEnd) = Unit
  }
  private val sessions = runBlocking { SessionManager.restore(scope, store, emptyList()) { throw it } }
  private val log by lazy { FileLog({ folder.root.resolve("log") }, Redactor()) }
  private val connection = ServerConnection(
    scope, sessions, galleryHttpClient(ClientIdentity("1", "m"), log).patient(), { emptyList() }, network, MutableStateFlow(false), log, waits = patient,
  )
  private val session: Session by lazy {
    runBlocking {
      val endpoint = server.url("/api")
      sessions.signIn(AccountKey(me, "here"), SessionSecret("$endpoint", "token", SignedInUser("", ""), setOf(endpoint.origin), setOf(endpoint.origin)))
    }
  }
  private val tasks = TaskProgressStore()

  private fun shown() = tasks.tasks.value.values

  @After
  fun stop() {
    scope.cancel()
    server.close()
  }

  private fun photo(
    name: String, file: String = "$name.jpg", onServer: Boolean = true, onDevice: Boolean = false, kind: AssetKind = AssetKind.Image, edited: Boolean = false,
    owner: String = "me",
  ) = AssetDetails(
    AssetRef(RowKey(0, name.hashCode().toLong()), if (onServer) id(name) else null, if (onDevice || !onServer) device(name) else null),
    if (onServer) id(owner) else null, kind, file, 0, 0, 1, 1, null, false, edited, null, false, false, AssetVisibility.Timeline, null, null, null, null, null,
    null, 0,
  )

  private fun device(name: String) = Phone.device(name)

  private fun original(name: String, bytes: ByteArray = name.toByteArray(), type: String = "image/jpeg") {
    kept["/api/assets/${id(name)}/original"] = type to bytes
  }

  private fun preview(name: String, type: String = "image/jpeg") {
    kept["/api/assets/${id(name)}/thumbnail"] = type to "preview of $name".toByteArray()
  }

  // Downloads

  private val phone = Phone()
  private val downloads by lazy { session.let { Downloads(scope, sessions, connection, phone, phone, tasks) } }

  private fun sha1(bytes: ByteArray) = MessageDigest.getInstance("SHA-1").digest(bytes).toList()

  @Test
  fun `what is only on the server comes onto the phone, whole, and is known to be the server's`() = runBlocking {
    val large = ByteArray(300_000) { it.toByte() }
    original("a", large)
    original("b", type = "video/mp4")
    val result = downloads.start(listOf(photo("a"), photo("here", onDevice = true), photo("b", "b.mp4", kind = AssetKind.Video), photo("phone", onServer = false))).await()
    assertEquals(listOf(id("a"), id("b")), result.done)
    assertEquals(1, result.alreadyHere)
    assertEquals(listOf("a.jpg", "b.mp4 video"), phone.files.values.map { it.first }.sorted())
    assertTrue(phone.files.getValue(device("a.jpg")).second.contentEquals(large))
    assertEquals("hashed as it came, so it is not backed up again", sha1(large), phone.checksums.getValue(device("a.jpg")).toList())
    assertEquals(2, phone.checksums.size)
    assertEquals(listOf("a.jpg", "b.mp4"), shown().map { it.label }.sorted())
    assertTrue(shown().all { it.state == TaskState.Done() })
    assertTrue(asked.all { it.url.encodedPath.endsWith("/original") && it.url.query == null })
  }

  @Test
  fun `one that fails takes nothing with it, and leaves nothing behind`() = runBlocking {
    original("a")
    before = { request ->
      when {
        "${id("gone")}" in request.url.encodedPath -> null
        "${id("locked")}" in request.url.encodedPath -> json("""{"message":"no"}""", 403)
        // It breaks off in the middle.
        "${id("half")}" in request.url.encodedPath ->
          MockResponse.Builder().addHeader("Content-Type", "image/jpeg").body(Buffer().write(ByteArray(500_000))).onResponseBody(SocketEffect.ShutdownConnection).build()
        "${id("page")}" in request.url.encodedPath -> file("text/html", "sign in".toByteArray())
        else -> null
      }
    }
    val result = downloads.start(listOf("a", "gone", "locked", "half", "page").map { photo(it) }).await()
    assertEquals(listOf(id("a")), result.done)
    assertEquals(AppError.Gone, result.failed[id("gone")])
    assertEquals(AppError.Forbidden, result.failed[id("locked")])
    assertEquals(4, result.failed.size)
    assertEquals(listOf("a.jpg"), phone.files.values.map { it.first })
    assertEquals(emptyList<String>(), phone.pending)
    assertEquals(4, shown().count { it.state is TaskState.Failed })
  }

  @Test
  fun `what is no file is not saved as one`() = runBlocking {
    original("text", type = "text/plain")
    original("json", type = "application/json")
    assertEquals(2, downloads.start(listOf(photo("text"), photo("json"))).await().failed.size)
    assertEquals(0, phone.files.size)
  }

  @Test
  fun `a full phone says so`() = runBlocking {
    original("a")
    phone.full = true
    assertEquals(mapOf(id("a") to AppError.DeviceFull), downloads.start(listOf(photo("a"))).await().failed)
    assertEquals(emptyList<String>(), phone.pending)
  }

  @Test
  fun `each can be cancelled by itself`() = runBlocking {
    val hold = CountDownLatch(1)
    original("a")
    original("b")
    before = { if ("${id("a")}" in it.url.encodedPath) null.also { hold.awaitLong() } else null }
    val running = downloads.start(listOf(photo("a"), photo("b")))
    withTimeout(LONG) { tasks.tasks.first { all -> all.values.any { it.label == "b.jpg" && it.state == TaskState.Done() } } }
    tasks.cancel(shown().single { it.label == "a.jpg" }.id)
    val result = withTimeout(LONG) { running.await() }
    hold.countDown()
    assertEquals(listOf(id("b")) to listOf(id("a")), result.done to result.cancelled)
    assertEquals(emptyMap<RemoteId, AppError>(), result.failed)
    assertEquals(emptyList<String>(), phone.pending)
    assertEquals(TaskState.Cancelled, shown().single { it.label == "a.jpg" }.state)
  }

  @Test
  fun `few at once, and all in the end`() = runBlocking {
    var most = 0
    var now = 0
    val two = CountDownLatch(2)
    val names = List(12) { "p$it" }
    names.forEach { original(it) }
    before = {
      synchronized(this@TransferTest) { most = maxOf(most, ++now) }
      // The first waits for a second beside it.
      two.countDown()
      two.awaitLong()
      Thread.sleep(20)
      synchronized(this@TransferTest) { now-- }
      null
    }
    assertEquals(12, downloads.start(names.map { photo(it) }).await().done.size)
    assertTrue("$most", most in 2..3)
  }

  @Test
  fun `a file that another app changed at once is hashed like any other`() = runBlocking {
    original("a")
    phone.edited = true
    assertEquals(1, downloads.start(listOf(photo("a"))).await().done.size)
    assertEquals(emptyMap<DeviceKey, ByteArray>(), phone.checksums)
  }

  @Test
  fun `the end of the session ends it`() = runBlocking {
    val hold = CountDownLatch(1)
    original("a")
    before = { null.also { hold.awaitLong() } }
    val running = downloads.start(listOf(photo("a")))
    while (asked.isEmpty()) delay(5)
    sessions.signOut()
    hold.countDown()
    val result = withTimeout(LONG) { running.await() }
    assertEquals(emptyList<RemoteId>(), result.done)
    assertEquals(0, phone.files.size)
    assertEquals(emptyList<String>(), phone.pending)
    assertEquals(mapOf(id("a") to AppError.Unauthorized), Downloads(scope, sessions, connection, phone, phone, tasks).start(listOf(photo("a"))).await().failed)
  }

  @Test
  fun `names are what a file may be called`() {
    assertEquals("a_b.jpg", fileName("a/b.jpg"))
    assertEquals("a_b.jpg", fileName("a\\b.jpg"))
    for (name in listOf("", "/", "//\\", ".", "..", "  ")) assertNull(name, fileName(name))
  }

  @Test
  fun `nor is what the server calls it, anywhere it is shown`() {
    assertEquals("photogpj.exe", fileName("photo\u202Egpj.exe"))
    assertEquals("a b.jpg", fileName("a\n\u0000\u200Bb.jpg"))
    val long = fileName("ü".repeat(5_000) + ".jpeg")!!
    assertTrue(long, long.endsWith(".jpeg") && long.toByteArray().size <= 240)
    assertTrue(fileName("x".repeat(5_000) + "." + "y".repeat(5_000))!!.toByteArray().size <= 240)
    original("a")
    runBlocking { Downloads(scope, session.let { sessions }, connection, phone, phone, tasks).start(listOf(photo("a", "Al\u202E\n\n${"x".repeat(5_000)}.jpg"))).await() }
    val title = shown().first().label
    assertTrue(title, title.length <= 200 && title.none { it.isISOControl() || it == '\u202E' })
    assertEquals(1, phone.files.size)
  }

  @Test
  fun `what another host answers is neither the server's word nor a reason to give up`() {
    val bucket = MockWebServer().apply { start() }
    for (code in listOf(401, 403, 404)) {
      bucket.enqueue(json("""{"message":"x"}""", code))
      before = { if (it.url.encodedPath.endsWith("/original")) MockResponse.Builder().code(302).addHeader("Location", "${bucket.url("/x")}").build() else null }
      val result = runBlocking { downloads.start(listOf(photo("a"))).await() }
      assertEquals(mapOf(id("a") to AppError.Unreachable), result.failed)
    }
    bucket.close()
  }

  // Shares

  private val outgoing by lazy { folder.root.resolve("outgoing") }
  private var clock = System.currentTimeMillis()
  private val shares by lazy { session.let { OutgoingShares(scope, sessions, connection, outgoing, tasks) { clock } } }

  private fun share(vararg photos: AssetDetails, quality: ShareQuality = ShareQuality.Original) = runBlocking { shares.prepare(photos.toList(), quality).await() }

  private fun texts(share: PreparedShare) = share.files.map { if (it is SharedFile.Copy) "${it.name}: ${it.file.readText()}" else "${it.name} on the phone" }
  private fun left() = outgoing.walkTopDown().filter { it.isFile }.map { it.name }.toList()

  @Test
  fun `the phone's own file goes as it is, the rest as copies`() {
    original("a")
    original("edited")
    val result = share(photo("a"), photo("here", onDevice = true), photo("phone", onServer = false), photo("edited", onDevice = true, edited = true))
    assertEquals(listOf("a.jpg: a", "here.jpg on the phone", "phone.jpg on the phone", "edited.jpg: edited"), texts(result))
    assertEquals(listOf("edited=false", "edited=true"), asked.map { it.url.query })
    assertEquals("image/jpeg", (result.files[0] as SharedFile.Copy).type)
    assertEquals(0 to null, result.failed to result.error)
    assertEquals(TaskState.Done(), shown().single().state)
  }

  @Test
  fun `a preview of a photo, and a video as it is`() {
    preview("a")
    preview("web", "image/webp")
    original("video")
    val result = share(photo("a", "a.heic"), photo("web"), photo("video", "v.mp4", kind = AssetKind.Video), photo("phone", onServer = false), quality = ShareQuality.Preview)
    assertEquals(listOf("a-preview.jpg: preview of a", "web-preview.webp: preview of web", "v.mp4: video", "phone.jpg on the phone"), texts(result))
    assertEquals("edited=false&size=preview", asked.first().url.let { url -> url.queryParameterNames.sorted().joinToString("&") { "$it=${url.queryParameter(it)}" } })
  }

  @Test
  fun `without a preview the phone's own file does, unless it is not what the photo looks like`() {
    assertEquals(listOf("a.jpg on the phone"), texts(share(photo("a", onDevice = true), quality = ShareQuality.Preview)))
    original("a")
    val edited = share(photo("a", onDevice = true, edited = true), quality = ShareQuality.Preview)
    assertEquals(emptyList<String>() to AppError.Gone, texts(edited) to edited.error)
    assertEquals(1, edited.failed)
  }

  @Test
  fun `no two files have one name, and the phone's own keeps its`() {
    for (name in listOf("a", "b", "c", "d")) original(name)
    preview("e")
    original("f")
    assertEquals(
      listOf("x (1).jpg: a", "x (2).jpg: b", "x.jpg on the phone", "x (3).jpg: c"),
      texts(share(photo("a", "x.jpg"), photo("b", "x.jpg"), photo("here", "x.jpg", onDevice = true), photo("c", "x.jpg"))),
    )
    assertEquals(listOf("x: d", "x (1): a"), texts(share(photo("d", "x"), photo("a", "x"))))
    assertEquals(
      listOf("e-preview.jpg: preview of e", "e-preview (1).jpg: f"),
      texts(share(photo("e"), photo("f", "e-preview.jpg", kind = AssetKind.Video), quality = ShareQuality.Preview)),
    )
  }

  @Test
  fun `a failed one takes no name, and an unusable name is replaced`() {
    original("b")
    original("c")
    val result = share(photo("a", "x.jpg"), photo("b", "x.jpg"), photo("c", "/"))
    assertEquals(listOf("x.jpg: b", "${id("c")}: c"), texts(result))
    assertEquals(1 to AppError.Gone, result.failed to result.error)
    assertEquals(TaskState.Failed(AppError.Gone), shown().single().state)
  }

  @Test
  fun `cancelled, nothing of it stays`() = runBlocking {
    val hold = CountDownLatch(1)
    original("a")
    original("b")
    before = { if ("${id("b")}" in it.url.encodedPath) null.also { hold.awaitLong() } else null }
    val running = shares.prepare(listOf(photo("a"), photo("b")), ShareQuality.Original)
    withTimeout(LONG) { tasks.tasks.first { it.values.singleOrNull()?.state == TaskState.Running(1_000, 2_000) } }
    assertEquals(listOf("a.jpg"), left())
    tasks.cancel(shown().single().id)
    running.join()
    hold.countDown()
    assertTrue(running.isCancelled)
    assertEquals(emptyList<String>(), left())
    assertEquals(TaskState.Cancelled, shown().single().state)
  }

  @Test
  fun `what was handed out stays until the next start, or for a day`() = runBlocking {
    original("a")
    val first = share(photo("a"))
    shares.clearLeftovers()
    assertEquals("the other app may still read it", listOf("a.jpg"), left())
    OutgoingShares(scope, sessions, connection, outgoing, tasks).clearLeftovers()
    assertEquals("after a start nobody does", emptyList<String>(), left())
    share(photo("a"))
    clock += 25 * 60 * 60_000L
    share(photo("a", "later.jpg"))
    assertEquals(listOf("later.jpg"), left())
    clock -= 25 * 60 * 60_000L
    share(photo("a", "done.jpg")).release()
    assertEquals(listOf("later.jpg"), left())
    first.release()
  }

  @Test
  fun `the choice of quality is for what has one`() {
    assertEquals(listOf(ShareQuality.Original), shareQualities(listOf(photo("v", kind = AssetKind.Video).facts())))
    assertEquals(ShareQuality.entries, shareQualities(listOf(photo("v", kind = AssetKind.Video), photo("a")).map { it.facts() }))
  }

  // Links

  private fun draft(space: String? = null) = LinkDraft.of(
    listOf(photo("a"), photo("theirs", owner = "peer"), photo("phone", onServer = false)).map { it.facts() }, me, space?.let(::id),
  )

  @Test
  fun `a link is of what is on the server, and counts others' photos where it covers them`() {
    assertEquals(listOf(id("a"), id("theirs")), draft().assets)
    assertEquals(0, draft().contributed)
    assertEquals(1, draft("space").contributed)
    assertEquals(0, LinkDraft.of(listOf(photo("a").facts()), me, id("space")).contributed)
  }

  @Test
  fun `a link is made, with what was chosen and nothing else, whatever the answer says of the photos`() = runBlocking {
    before = { json("""{"id":"l","key":"k","slug":null,"assets":[{"from":"an older server"}]}""", 201) }
    val caller = ApiCaller(connection.transport(session))
    val made = createLink(caller, draft())
    assertEquals("k", made.key)
    assertEquals(
      """{"allowDownload":true,"allowUpload":false,"assetIds":["${id("a")}","${id("theirs")}"],"showMetadata":true,"type":"INDIVIDUAL"}""",
      asked.single().body!!.utf8(),
    )
    createLink(caller, draft("space").copy(description = "d", password = "p", slug = "s", expiresAt = Instant.parse("2026-01-02T03:04:05Z"), allowUpload = true, allowDownload = false, showMetadata = false))
    assertEquals(
      """{"allowDownload":false,"allowUpload":true,"assetIds":["${id("a")}","${id("theirs")}"],"description":"d","expiresAt":"2026-01-02T03:04:05Z","password":"p","showMetadata":false,"slug":"s","spaceId":"${id("space")}","type":"INDIVIDUAL"}""",
      asked.last().body!!.utf8(),
    )
    before = { json("""{"message":"Not found or no asset.share access"}""", 400) }
    assertEquals(AppError.Validation("Not found or no asset.share access"), (runCatching { createLink(caller, draft()) }.exceptionOrNull() as AppException).error)
  }

  @Test
  fun `a link's address`() {
    val link = CreatedLink("l", "k", null)
    assertEquals("https://photos.test/share/k", link.address("https://photos.test", null))
    assertEquals("https://photos.test/share/k", link.address("https://photos.test/", ""))
    assertEquals("https://links.test/share/k", link.address("https://photos.test", "https://links.test/"))
    assertEquals("https://photos.test/s/summer", CreatedLink("l", "k", "summer").address("https://photos.test", null))
    assertEquals("https://photos.test/share/k", CreatedLink("l", "k", "").address("https://photos.test", null))
  }

  private companion object {
    fun id(name: String) = RemoteId.parse(UUID.nameUUIDFromBytes(name.toByteArray()).toString())!!
  }
}
