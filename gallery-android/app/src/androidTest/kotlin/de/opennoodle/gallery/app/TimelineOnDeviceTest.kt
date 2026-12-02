package de.opennoodle.gallery.app

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.api.ImageSettings
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SessionEndHook
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SessionStore
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.db.CoreDatabase
import de.opennoodle.gallery.core.db.DatabaseServerCache
import de.opennoodle.gallery.core.db.DatabaseTimelines
import de.opennoodle.gallery.core.http.ClientIdentity
import de.opennoodle.gallery.core.http.FileLog
import de.opennoodle.gallery.core.http.NetworkState
import de.opennoodle.gallery.core.http.Redactor
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.http.SessionManager
import de.opennoodle.gallery.core.http.galleryHttpClient
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.image.serverPictures
import de.opennoodle.gallery.core.image.Page
import de.opennoodle.gallery.core.image.PageGeometry
import de.opennoodle.gallery.core.image.Pages
import de.opennoodle.gallery.core.image.TileTier
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.sync.SyncCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneId
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** From a server's sync stream to pixels of a page, through everything in between, and once more without the server. */
class TimelineOnDeviceTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val dir = File(context.cacheDir, "timeline-test").apply { deleteRecursively(); mkdirs() }
  private val pictures = File(context.cacheDir, "pictures")
  private val viewer = UUID(7, 7).toString()
  private val web = MockWebServer()
  private val requests = CopyOnWriteArrayList<String>()
  private var stored = StoredSession()

  @After
  fun remove() {
    runCatching { web.close() }
    dir.deleteRecursively()
    pictures.deleteRecursively()
  }

  private fun colorOf(i: Int) = Color.HSVToColor(floatArrayOf(i * 25f, 1f, 1f))

  private fun png(color: Int): ByteArray = ByteArrayOutputStream().also { out ->
    Bitmap.createBitmap(120, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, out)
  }.toByteArray()

  private fun asset(i: Int): String {
    val at = "2024-01-${10 + i}T12:00:00.000Z"
    val checksum = Base64.getEncoder().encodeToString("checksum $i of twenty".toByteArray().copyOf(20))
    return """{"type":"AssetV2","data":{"id":"${UUID(1, i.toLong())}","ownerId":"$viewer","originalFileName":"IMG_$i.jpg","thumbhash":"1QcSHQRnh493V4dIh4eXh1h4kJUI","checksum":"$checksum","fileCreatedAt":"$at","fileModifiedAt":"$at","localDateTime":"$at","type":"IMAGE","deletedAt":null,"isFavorite":false,"visibility":"timeline","duration":null,"livePhotoVideoId":null,"stackId":null,"libraryId":null,"width":120,"height":90,"isEdited":false,"createdAt":"$at"},"ack":"AssetV2|$i"}""" + "\n"
  }

  private val server = object : Dispatcher() {
    override fun dispatch(request: RecordedRequest): MockResponse {
      requests += request.url.encodedPath
      val segments = request.url.pathSegments
      return when {
        request.url.encodedPath == "/api/sync/stream" -> MockResponse.Builder().addHeader("Content-Type", "application/jsonlines+json")
          .body((0 until PHOTOS).joinToString("", transform = ::asset) + """{"type":"SyncCompleteV1","data":{},"ack":"SyncCompleteV1|1"}""" + "\n").build()
        segments.last() == "thumbnail" -> MockResponse.Builder().addHeader("Content-Type", "image/png")
          .body(Buffer().write(png(colorOf(UUID.fromString(segments[2]).leastSignificantBits.toInt())))).build()
        request.url.encodedPath == "/api/sync/ack" -> MockResponse(code = 204)
        else -> MockResponse.Builder().addHeader("Content-Type", "application/json").body("""{"res":"pong","id":"$viewer","major":5,"minor":12,"patch":0}""").build()
      }
    }
  }

  private object Settings : ImageSettings {
    override val preferRemote = MutableStateFlow(false)
    override val thumbnailBytes = MutableStateFlow(ImageSettings.CACHE_BYTES)
    override val previewBytes = MutableStateFlow(ImageSettings.CACHE_BYTES)
    override suspend fun setPreferRemote(value: Boolean) = Unit
    override suspend fun setCacheBytes(thumbnails: Long, previews: Long) = Unit
  }

  /** The app's core over the same files: a second one is the next process. */
  private inner class Core : AutoCloseable {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = FileLog({ File(dir, "log") }, Redactor())
    private val store = object : SessionStore {
      override suspend fun load() = stored
      override suspend fun save(stored: StoredSession) {
        this@TimelineOnDeviceTest.stored = stored
      }

      override suspend fun destroySecret(reason: SessionEnd) = Unit
    }
    private val network = object : NetworkState {
      override val changes = MutableSharedFlow<Unit>()
      override fun isConnected() = true
      override fun fingerprint() = "home"
    }
    private val zone = MutableStateFlow(ZoneId.of("UTC"))
    private val db = runBlocking { CoreDatabase.open(BundledSQLiteDriver(), File(dir, "core.sqlite").path) }
    private var images: Images? = null
    val sessions = runBlocking { SessionManager.restore(scope, store, listOf(SessionEndHook { account, reason -> images!!.sessionEnd.onEnd(account, reason) })) { throw it } }
    private val connection =
      ServerConnection(scope, sessions, galleryHttpClient(ClientIdentity("5.12.0", "test"), log), { emptyList() }, network, MutableStateFlow(false), log)
    val sync = SyncCoordinator(scope, sessions, connection, db, DatabaseServerCache(db), MutableStateFlow(false), zone, { _, _, _ -> })
    val timelines = DatabaseTimelines(scope, db, sessions.state, zone)
    val pictures = serverPictures(context, scope, Settings, connection) { (sessions.state.value as? SessionState.Active)?.session }.also { images = it }

    override fun close() {
      scope.cancel()
      runBlocking { db.close() }
    }
  }

  private suspend fun TimelineSource.ready(): IndexSnapshot =
    withTimeout(10_000) { state.filterIsInstance<TimelineState.Ready>().first { it.snapshot.size == PHOTOS }.snapshot }

  private fun <T> onMain(block: () -> T): T {
    var out: Result<T>? = null
    instrumentation.runOnMainSync { out = runCatching(block) }
    return out!!.getOrThrow()
  }

  /** What a screen does, until the page is whole. */
  private fun fill(pages: Pages<Bitmap>, page: Page<Bitmap>): Bitmap {
    val until = SystemClock.uptimeMillis() + 15_000
    while (true) {
      val shown = onMain {
        pages.want(listOf(page), 1, false, 1L shl 26)
        pages.refresh(page, SystemClock.uptimeMillis())
        if (page.isComplete && page.before == null) page.shown?.copy(Bitmap.Config.ARGB_8888, false) else null
      }
      if (shown != null) return shown
      check(SystemClock.uptimeMillis() < until) { "never whole" }
      Thread.sleep(16)
    }
  }

  private fun assertPhotos(page: Page<Bitmap>, shown: Bitmap) {
    for (slot in 0 until PHOTOS) {
      val x = (page.geometry.left(slot) + page.geometry.cell / 2).toInt()
      val y = (page.geometry.top(slot) + page.geometry.cell / 2).toInt()
      val pixel = shown.getPixel(x, y)
      // The newest photo is the last one of the stream.
      val expected = colorOf(PHOTOS - 1 - slot)
      val off = listOf(16, 8, 0).maxOf { Math.abs((pixel shr it and 255) - (expected shr it and 255)) }
      assertTrue("slot $slot is ${Integer.toHexString(pixel)} and not ${Integer.toHexString(expected)}", off < 8)
    }
  }

  @Test
  fun from_the_stream_to_the_page_and_again_without_the_server() = runBlocking {
    web.dispatcher = server
    web.start()
    val geometry = PageGeometry(1, 4, 60f, 4f)
    Core().use { core ->
      core.sessions.signIn(AccountKey(RemoteId.parse(viewer)!!, "here"), SessionSecret("${web.url("/api")}", "token", SignedInUser("", "")))
      assertTrue(core.sync.sync())
      val source = core.timelines.open(TimelineScope.Main())!!
      val snapshot = source.ready()
      val pages = onMain { core.pictures.pages(source::details) {} }
      val page = onMain { pages.get(geometry, snapshot, 0, PHOTOS) }
      assertPhotos(page, fill(pages, page))
      assertEquals(PHOTOS, requests.count { it.endsWith("thumbnail") })

      // Out of sight nothing is held, and back it comes from the disk.
      onMain { core.pictures.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) }
      assertNull(page.shown)
      assertEquals(0L, core.pictures.squares.bytes)
      val again = onMain { pages.get(geometry, snapshot, 0, PHOTOS) }
      assertPhotos(again, fill(pages, again))
      assertEquals(PHOTOS, requests.count { it.endsWith("thumbnail") })

      val tiles = onMain { core.pictures.tiles(source::details) {} }
      withTimeout(10_000) {
        while (onMain { tiles.request(snapshot, 0, TileTier.Medium); tiles.endFrame(4); tiles.tile(snapshot, 0, TileTier.Medium) } == null) Thread.sleep(16)
      }
      onMain { tiles.close() }
      onMain { pages.close() }
    }
    web.close()
    Core().use { core ->
      val source = core.timelines.open(TimelineScope.Main())!!
      val snapshot = source.ready()
      val pages = onMain { core.pictures.pages(source::details) {} }
      val page = onMain { pages.get(geometry, snapshot, 0, PHOTOS) }
      assertPhotos(page, fill(pages, page))
      assertTrue(pictures.walk().any { it.isFile })
      core.sessions.signOut()
      assertEquals("nothing of the account is left", emptyList<File>(), pictures.walk().filter { it.isFile }.toList())
      onMain { pages.close() }
    }
  }

  private companion object {
    const val PHOTOS = 12
  }
}
