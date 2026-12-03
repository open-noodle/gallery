package de.opennoodle.gallery.app

import android.app.Instrumentation
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.dp
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.ImageSettings
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.PhotoGridSettings
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.db.CoreDatabase
import de.opennoodle.gallery.core.db.DatabaseTimelines
import de.opennoodle.gallery.core.db.DeviceAssetRow
import de.opennoodle.gallery.core.db.RemoteAssetRow
import de.opennoodle.gallery.core.db.RemoteTable
import de.opennoodle.gallery.core.db.Seed
import de.opennoodle.gallery.core.db.putDeviceAlbum
import de.opennoodle.gallery.core.db.putDeviceAsset
import de.opennoodle.gallery.core.db.setChecksum
import de.opennoodle.gallery.core.db.startSession
import de.opennoodle.gallery.core.db.upsert
import de.opennoodle.gallery.core.db.upsertAssets
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.image.ServerImages
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.feature.photos.PhotosModel
import de.opennoodle.gallery.feature.photos.PhotosPictures
import de.opennoodle.gallery.feature.photos.PhotosTab
import de.opennoodle.gallery.ui.design.shell.DockFold
import de.opennoodle.gallery.ui.design.shell.ShellRoom
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** The Photos tab over the real index, without a server: what rows become on the screen, as a screen reader finds them. */
class PhotosOnDeviceTest {
  private val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val dir = File(context.cacheDir, "photos-test").apply { deleteRecursively(); mkdirs() }
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val viewer = id("viewer")
  private var session = Session(AccountKey(viewer, "here"), 1)
  private val zone = ZoneId.of("UTC")
  private lateinit var db: CoreDatabase
  private var scenario: ActivityScenario<ComponentActivity>? = null
  private val settings = object : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings(photoGrid = PhotoGridSettings(density = 1)))
    override fun change(edit: (AppSettings) -> AppSettings) {
      state.value = edit(state.value)
    }
  }
  private val link = MutableStateFlow<ServerLink?>(ServerLink("https://photos.example.org", ServerState.Unreachable))
  private val status = MutableStateFlow<SyncStatus?>(SyncStatus(completedAt = 1))
  @Volatile private var drawnAt = 0L

  @After
  fun end() {
    scenario?.close()
    scope.cancel()
    runBlocking { db.close() }
    dir.deleteRecursively()
  }

  private object Pictures : ImageSettings {
    override val preferRemote = MutableStateFlow(false)
    override val thumbnailBytes = MutableStateFlow(ImageSettings.CACHE_BYTES)
    override val previewBytes = MutableStateFlow(ImageSettings.CACHE_BYTES)
    override suspend fun setPreferRemote(value: Boolean) = Unit
    override suspend fun setCacheBytes(thumbnails: Long, previews: Long) = Unit
  }

  private fun id(name: String): RemoteId = RemoteId.parse(UUID.nameUUIDFromBytes(name.toByteArray()).toString())!!
  private fun sha1(text: String): ByteArray = MessageDigest.getInstance("SHA-1").digest(text.toByteArray())
  private fun millis(day: Int) = Instant.parse("2024-03-%02dT12:00:00Z".format(day)).toEpochMilli()

  private fun open() {
    db = runBlocking { CoreDatabase.open(BundledSQLiteDriver(), File(dir, "core.sqlite").path) }
    runBlocking { db.write { startSession(session) } }
  }

  private fun show() {
    val timelines = DatabaseTimelines(scope, db, MutableStateFlow<SessionState>(SessionState.Active(session)), MutableStateFlow(zone))
    scenario = ActivityScenario.launch(ComponentActivity::class.java).onActivity { activity ->
      val images = Images(activity.applicationContext, scope, Pictures, ServerImages { throw AppException(AppError.Offline) }, link)
      val model = PhotosModel(scope, timelines, settings, status, link)
      val pictures = PhotosPictures.of(images, model::details)
      val host = TabHost(Tab.Photos, DockFold(activity.resources.displayMetrics.density)).apply {
        room = ShellRoom(100.dp, 100.dp)
        isShown = true
        policy = Policy()
      }
      activity.setContent {
        ProvideStrings(rememberStringsLoader()) {
          GalleryTheme {
            CompositionLocalProvider {
              PhotosTab(host, model, pictures)
              Row { host.actions?.invoke(this) }
            }
          }
        }
      }
    }
  }

  private suspend fun CoreDatabase.remote(name: String, day: Int, owner: String = "viewer", checksum: String = name) = write {
    upsertAssets(
      listOf(
        RemoteAssetRow(
          id(name), id(owner), sha1(checksum), "$name.jpg", "image", "timeline", millis(day), millis(day), millis(day), millis(day), null, 4000, 3000, null,
          false, false, null, null, null, null,
        ),
      ),
      viewer, millis(30), zone,
    )
  }

  private suspend fun CoreDatabase.deviceFile(name: String, day: Int) = write {
    val album = putDeviceAlbum("external_primary", "camera", "Camera", true, 0)
    val row = putDeviceAsset(
      DeviceAssetRow(DeviceKey("external_primary", "v1", day.toLong()), album, name, ".jpg", "image", "image", 1_000, millis(day), 1, millis(day)), zone,
    )!!
    setChecksum(row, 1_000, millis(day), sha1(name))
  }

  private suspend fun CoreDatabase.member(space: String, shown: Boolean = true) = write {
    upsert(RemoteTable.SharedSpace, id(space), space, null, "green", id("peer"), null, null, true, true, null, 0L, 0L)
    upsert(RemoteTable.SharedSpaceMember, id(space), viewer, "viewer", 0L, shown)
  }

  private suspend fun CoreDatabase.inSpace(space: String, asset: String) = write { upsert(RemoteTable.SharedSpaceAsset, id(space), id(asset)) }

  // ---- what a screen reader finds

  private fun nodes(): List<AccessibilityNodeInfo> {
    val out = ArrayList<AccessibilityNodeInfo>()
    fun walk(node: AccessibilityNodeInfo?) {
      node ?: return
      out += node
      for (i in 0 until node.childCount) walk(node.getChild(i))
    }
    walk(instrumentation.uiAutomation.rootInActiveWindow)
    return out
  }

  /** Photos by the day they say. */
  private fun photos(): Map<String, AccessibilityNodeInfo> = nodes().filter { it.className == "android.widget.ImageView" && it.contentDescription?.startsWith("Image") == true }
    .associateBy { Regex("March (\\d+)").find(it.contentDescription)?.groupValues?.get(1) ?: it.contentDescription.toString() }

  private fun until(what: String, ms: Long = 10_000, check: (Map<String, AccessibilityNodeInfo>) -> Boolean): Map<String, AccessibilityNodeInfo> {
    val end = SystemClock.uptimeMillis() + ms
    while (true) {
      val found = photos()
      if (check(found)) return found
      assertTrue("never: $what, but ${found.mapValues { it.value.contentDescription }}", SystemClock.uptimeMillis() < end)
      SystemClock.sleep(50)
    }
  }

  private fun AccessibilityNodeInfo.place() = Rect().also(::getBoundsInScreen)

  @Test
  fun a_photo_taken_offline_appears_is_marked_and_keeps_its_place_when_it_is_backed_up() {
    open()
    runBlocking { for (day in 1..6) db.remote("photo $day", day) }
    show()
    until("six photos") { it.size == 6 }
    val taken = SystemClock.uptimeMillis()
    runBlocking { db.deviceFile("new", 20) }
    val found = until("the new one", 2_000) { "20" in it }
    Log.i("GalleryPhotos", "a new photo is there after ${SystemClock.uptimeMillis() - taken} ms")
    assertTrue(found.getValue("20").contentDescription.toString(), found.getValue("20").contentDescription.contains("Not backed up yet"))
    assertTrue("only it", found.values.count { it.contentDescription.contains("Not backed up yet") } == 1)
    val before = found.getValue("20").place()
    // It is uploaded, and the server tells of it.
    runBlocking { db.remote("server's", 20, checksum = "new") }
    val merged = until("backed up") { "20" in it && !it.getValue("20").contentDescription.contains("Not backed up yet") }
    assertEquals(7, merged.size)
    assertEquals(before, merged.getValue("20").place())
  }

  @Test
  fun what_the_library_view_spaces_hides_and_partners_make_of_it() {
    open()
    runBlocking {
      db.remote("mine", 1)
      db.remote("mine in a space", 2)
      db.remote("theirs", 3, owner = "peer")
      db.remote("theirs, hidden", 4, owner = "peer")
      db.remote("a partner's", 5, owner = "partner")
      db.remote("a stranger's", 6, owner = "stranger")
      db.member("space")
      db.member("quiet", shown = false)
      db.inSpace("space", "mine in a space")
      db.inSpace("space", "theirs")
      db.inSpace("quiet", "theirs, hidden")
      db.write { upsert(RemoteTable.Partner, id("partner"), viewer, true) }
    }
    show()
    until("all of mine, theirs and the partner's") { it.keys == setOf("1", "2", "3", "5") }
    val spaces = until("the space's are marked") { found -> found.filterValues { it.contentDescription.contains("In a space") }.keys == setOf("2", "3") }
    assertEquals(4, spaces.size)
    settings.change { it.copy(photoGrid = it.photoGrid.copy(libraryView = LibraryView.Personal)) }
    until("not in a space") { it.keys.none { day -> day == "2" || day == "3" } && "1" in it }
    settings.change { it.copy(photoGrid = it.photoGrid.copy(libraryView = LibraryView.Spaces)) }
    until("only in a space") { it.keys == setOf("2", "3") }
    settings.change { it.copy(photoGrid = it.photoGrid.copy(libraryView = LibraryView.Both)) }
    until("all again") { it.keys == setOf("1", "2", "3", "5") }
    // Hidden from my timeline: what is in it goes, mine too; the partner's stays.
    runBlocking { db.member("space", shown = false) }
    until("the space is hidden") { it.keys == setOf("1", "5") }
    runBlocking { db.member("quiet", shown = true) }
    until("the other one is not") { it.keys == setOf("1", "4", "5") }
  }

  @Test
  fun a_stack_is_its_cover() {
    open()
    runBlocking {
      for (day in 1..3) db.remote("photo $day", day)
      db.write {
        upsert(RemoteTable.Stack, id("stack"), 0L, 0L, viewer, id("photo 3"))
        execute("UPDATE remote_asset SET stack_id = ?1 WHERE id IN (?2, ?3)", id("stack"), id("photo 2"), id("photo 3"))
      }
    }
    show()
    until("the second one is behind its cover") { found -> found.keys.none { it == "2" } && "1" in found }
  }

  /** From a closed database of 200,000 to photos on the screen: what a cold start takes beyond the process and the first screen. */
  @Test
  fun a_large_library_from_nothing() {
    val seed = Seed()
    session = seed.session
    db = runBlocking { CoreDatabase.open(BundledSQLiteDriver(), File(dir, "core.sqlite").path) }
    runBlocking {
      seed.fill(db)
      db.close()
    }
    val start = SystemClock.uptimeMillis()
    db = runBlocking { CoreDatabase.open(BundledSQLiteDriver(), File(dir, "core.sqlite").path) }
    val opened = SystemClock.uptimeMillis()
    val timelines = DatabaseTimelines(scope, db, MutableStateFlow<SessionState>(SessionState.Active(session)), MutableStateFlow(zone))
    val model = PhotosModel(scope, timelines, settings, status, link)
    scenario = ActivityScenario.launch(ComponentActivity::class.java).onActivity { activity ->
      val images = Images(activity.applicationContext, scope, Pictures, ServerImages { throw AppException(AppError.Offline) }, link)
      val pictures = PhotosPictures.of(images, model::details)
      val host = TabHost(Tab.Photos, DockFold(activity.resources.displayMetrics.density)).apply { isShown = true }
      activity.setContent { ProvideStrings(rememberStringsLoader()) { GalleryTheme { PhotosTab(host, model, pictures) } } }
    }
    until("photos of a large library", 30_000) { found ->
      nodes().any { it.className == "android.widget.GridView" && (it.collectionInfo?.rowCount ?: 0) > 100 } || found.size > 4
    }
    drawnAt = SystemClock.uptimeMillis()
    Log.i("GalleryPhotos", "200,000: opened after ${opened - start} ms, photos found after ${drawnAt - start} ms")
    assertTrue("${drawnAt - start}", drawnAt - start < 20_000)
  }
}
