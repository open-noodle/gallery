package de.opennoodle.gallery.feature.widget

import android.app.Application
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.glance.appwidget.action.actionStartActivity
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.ListenableWorker.Result
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumDetails
import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.CollectionLists
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.ServerSpace
import de.opennoodle.gallery.core.api.ImageSettings
import de.opennoodle.gallery.core.api.PhotoExif
import de.opennoodle.gallery.core.api.PeopleCollection
import de.opennoodle.gallery.core.api.PeopleList
import de.opennoodle.gallery.core.api.PeopleOrigin
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.PhotoInfo
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.image.ServerImages
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.memories.DayMemory
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import de.opennoodle.gallery.ui.design.theme.ColorPreset
import de.opennoodle.gallery.ui.design.theme.ThemeSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** The application as widgets see it. */
class TestHost : Application(), WidgetHost {
  var widgets: Widgets? = null
  override suspend fun widgets(): Widgets = checkNotNull(widgets) { "does not start" }
  override fun strings() = StringsLoader(this).load(AppLocale.English)
  override fun localized(base: Context) = base
}

/** Work, receivers and what the app tells its widgets. */
@RunWith(AndroidJUnit4::class)
@Config(application = TestHost::class)
class WidgetWorkTest {
  private val app: TestHost = ApplicationProvider.getApplicationContext()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val folder = File(app.noBackupFilesDir, "widgets")
  private val store = WidgetStore(folder)
  private val shelfFolder = File(app.noBackupFilesDir, "widget-shelf")
  // Written at once: what follows backup is seen to write, or not to.
  private val shelf = WidgetShelf(shelfFolder, Dispatchers.Unconfined)
  private val sessions = FakeSessions()
  private val timelines = FakeTimelines()
  private val sync = MutableStateFlow(SyncStatus())
  private val link = MutableStateFlow<ServerLink?>(ServerLink("https://photos.example", ServerState.Reachable))
  private val server = FakeServer().apply { memories = listOf(DayMemory(id(90), 2020, listOf(id(2)))) }
  private val asked get() = server.asked
  private var pictures: Boolean = true
  private val problems = CopyOnWriteArrayList<Throwable>()
  private val reached = CopyOnWriteArrayList<Unit>()
  private val manager = AppWidgetManager.getInstance(app)

  private object Settings : ImageSettings {
    override val preferRemote = MutableStateFlow(false)
    override val thumbnailBytes = MutableStateFlow(ImageSettings.CACHE_BYTES)
    override val previewBytes = MutableStateFlow(ImageSettings.CACHE_BYTES)
    override suspend fun setPreferRemote(value: Boolean) = Unit
    override suspend fun setCacheBytes(thumbnails: Long, previews: Long) = Unit
  }

  private val syncPort = object : SyncStatusPort {
    override val status = sync
    override val preferences = flowOf(null)
    override val edited = flowOf<RemoteId>()
    override suspend fun sync() = true
    override fun request() = Unit
    override suspend fun resync() = true
  }

  private fun album(n: Int, name: String) = Album(id(n), name, "", 0, 0, null, false, AlbumOrder.NewestFirst, 1, null, null, null, null, false)

  private val collections = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CollectionsPort::class.java)) { _, method, arguments ->
    when (method.name) {
      "getAlbums" -> flowOf(listOf(album(50, "Zug")))
      "album" -> flowOf(AlbumDetails(album(50, "Zug"), emptyList()))
      "getSpaces" -> spaces
      "photoInfo" -> flowOf(PhotoInfo(arguments[0] as RemoteId, ben.userId, "Ben", PhotoExif(city = "Dolomites"), emptyList(), emptyList()))
      "getLists" -> lists
      "getPeople" -> peopleCollection
      else -> error(method.name)
    }
  } as CollectionsPort

  /** The People page's list, as the server said it. */
  private val people = MutableStateFlow(PeopleList())

  private val peopleCollection = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(PeopleCollection::class.java)) { _, method, _ ->
    when (method.name) {
      "list" -> people
      else -> error(method.name)
    }
  } as PeopleCollection

  /** A Space person's photos, as the server lists them, by Space and person. */
  private val spacePersonPhotos = HashMap<Pair<RemoteId, RemoteId>, FakeServerList<List<RemoteId>>>()

  private val spaces = MutableStateFlow(listOf(Space(id(60), "Climbing crew", null, "green", ben.userId, null, null, false, false, null, 0, 0, emptyList(), 3, 0, emptyList(), null, false)))

  /** The server's Spaces list, which a read fills with [FakeServerList.next]; none until then. */
  private val spacesList = FakeServerList<List<ServerSpace>>()

  private val lists = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CollectionLists::class.java)) { _, method, arguments ->
    when (method.name) {
      "getSpaces" -> spacesList
      "photosOf" -> spacePersonPhotos.getValue(arguments!![0] as RemoteId to arguments[1] as RemoteId)
      else -> error(method.name)
    }
  } as CollectionLists

  @Before
  fun start() {
    WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
    app.widgets = widgets(store)
    timelines.put(TimelineScope.Main(), listOf(photo(1)))
    timelines.put(TimelineScope.Favorites, listOf(photo(3, favorite = true)))
    timelines.put(TimelineScope.RemoteAssets(listOf(id(2))), listOf(photo(2)))
  }

  private val images by lazy {
    val png = ByteArrayOutputStream().also { bitmap(60, 40).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    Images(app, scope, Settings, ServerImages { fetched += it.path.joinToString("/"); if (pictures) png else throw AppException(AppError.Offline) }, flowOf(null))
  }

  /** The paths of the pictures fetched from the server. */
  private val fetched = CopyOnWriteArrayList<String>()

  private val backup = MutableStateFlow<ShelfBackup?>(null)
  private var screenOn = true
  private var clock = 1_800_000_000_000L

  private fun widgets(store: WidgetStore, shelf: WidgetShelf = this.shelf) = Widgets(
    // Unconfined: when it is started it watches, and does not only mean to.
    app, CoroutineScope(scope.coroutineContext + Dispatchers.Unconfined), sessions, timelines, collections, syncPort, link, images, server, store, shelf,
    app::strings, MutableStateFlow(ThemeSettings()), { Intent("open").setPackage(app.packageName) }, { reached += Unit }, { problems += it },
    backup, { screenOn }, { clock }, cleanup = { cleanupHub },
  )

  /** The Cleanup calls as the server answers them, behind the session's hub. */
  private val cleanupServer = FakeCleanup()
  private val cleanupHub by lazy {
    de.opennoodle.gallery.core.rest.cleanup.CleanupHub(
      CoroutineScope(scope.coroutineContext + Dispatchers.Unconfined), cleanupServer,
      de.opennoodle.gallery.core.rest.cleanup.MarksStore({ File(app.noBackupFilesDir, "cleanup") }), anna.userId,
      { de.opennoodle.gallery.core.rest.cleanup.ServerKind.Gallery }, { true },
    )
  }

  @After
  fun stop() {
    assertEquals(emptyList<Throwable>(), problems)
    scope.cancel()
    folder.deleteRecursively()
    shelfFolder.deleteRecursively()
  }

  private fun bind(kind: WidgetKind): Int {
    val receiver = receiverOf(kind)
    val shadow = shadowOf(manager)
    return shadow.createWidget(receiver, R.layout.widget_loading).also { id ->
      shadow.addBoundWidget(id, AppWidgetProviderInfo().apply { provider = ComponentName(app, receiver) })
      // A Space pulse or Backup widget is drawn at once when it is added (its receiver asks): that is over before the test goes on.
      val work = WorkManager.getInstance(app)
      while (work.getWorkInfosForUniqueWork(WidgetWork.once(id)).get().any { !it.state.isFinished }) Thread.sleep(10)
    }
  }

  /** As the system does, which waits for what a receiver goes on with. */
  private fun deliver(receiver: PhotoWidgetReceiver, action: String, widget: Int) = shadowOf(receiver).onReceive(
    app,
    Intent(action).putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(widget)).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget)
      .putExtra(AppWidgetManager.EXTRA_APPWIDGET_OPTIONS, Bundle()),
    AtomicBoolean(),
  )

  private fun run(id: Int, kind: WidgetKind): Result = runBlocking {
    TestListenableWorkerBuilder<RefreshWorker>(app).setInputData(WidgetWork.data(id, kind, again = false)).build().doWork()
  }

  private fun work(name: String) = WorkManager.getInstance(app).getWorkInfosForUniqueWork(name).get()
  private fun state(name: String) = work(name).singleOrNull()?.state

  private fun eventually(what: String, check: () -> Boolean) {
    val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(120)
    while (!check()) {
      assertTrue(what, System.nanoTime() < until)
      Thread.sleep(10)
    }
  }

  @Test
  fun `the work of a random widget shows a photo, after asking whether the server is there and whether it may`() {
    val widget = bind(WidgetKind.Random)
    assertEquals(Result.success(), run(widget, WidgetKind.Random))
    assertEquals(id(1), store[widget].shown!!.asset)
    assertEquals(listOf("photo 1"), asked)
    assertEquals(1, reached.size)
  }

  @Test
  fun `each widget has its own settings`() {
    val (one, two) = bind(WidgetKind.Random) to bind(WidgetKind.Random)
    blocking { app.widgets().set(two, WidgetSettings(PhotoChoice.Favorites, showName = true)) }
    run(one, WidgetKind.Random)
    run(two, WidgetKind.Random)
    assertEquals(id(1) to null, store[one].shown!!.asset to store[one].shown!!.title)
    assertEquals(id(3) to PhotoTitle.Favorites, store[two].shown!!.asset to store[two].shown!!.title)
  }

  @Test
  fun `the work of a memories widget shows one of the day`() {
    val widget = bind(WidgetKind.Memories)
    run(widget, WidgetKind.Memories)
    assertEquals(id(2) to id(90), store[widget].shown!!.asset to store[widget].shown!!.memory)
    assertEquals("memories ${LocalDate.now()}", asked.first())
  }

  @Test
  fun `a photo that the server has locked since is not shown, and the widget says nothing of it`() {
    server.refused += id(1)
    val widget = bind(WidgetKind.Random)
    run(widget, WidgetKind.Random)
    assertEquals(null to NoPhoto.Empty, store[widget].shown to store[widget].without)
    assertEquals(listOf("widgets.json"), folder.list()!!.toList())
  }

  @Test
  fun `an app that does not start, and work of a later version, fail quietly`() {
    val widget = bind(WidgetKind.Random)
    app.widgets = null
    assertEquals(Result.success(), run(widget, WidgetKind.Random))
    assertEquals(Result.failure(), blocking { TestListenableWorkerBuilder<RefreshWorker>(app).build().doWork() })
  }

  @Test
  fun `a widget is scheduled when it is added, every 20 minutes, without the system's network and not on a low battery`() {
    val widget = bind(WidgetKind.Random)
    deliver(RandomWidgetReceiver(), AppWidgetManager.ACTION_APPWIDGET_UPDATE, widget)
    val info = work(WidgetWork.periodic(widget)).single()
    assertEquals(WorkInfo.State.ENQUEUED, info.state)
    assertEquals(TimeUnit.MINUTES.toMillis(20), info.periodicityInfo!!.repeatIntervalMillis)
    assertEquals(NetworkType.NOT_REQUIRED, info.constraints.requiredNetworkType)
    assertNull(info.constraints.requiredNetworkRequest)
    assertTrue(info.constraints.requiresBatteryNotLow())
    // After a start of the phone it is asked again, and goes on as it did.
    deliver(RandomWidgetReceiver(), AppWidgetManager.ACTION_APPWIDGET_UPDATE, widget)
    assertEquals(info.id, work(WidgetWork.periodic(widget)).single().id)
  }

  @Test
  fun `a resized widget is drawn anew once it rests`() {
    val widget = bind(WidgetKind.Memories)
    repeat(3) { deliver(MemoriesWidgetReceiver(), AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED, widget) }
    val info = work(WidgetWork.resized(widget)).single { it.state == WorkInfo.State.ENQUEUED }
    assertEquals(1_000, info.initialDelayMillis)
  }

  @Test
  fun `a widget that is taken away is asked for no more, and forgotten`() {
    val widget = bind(WidgetKind.Random)
    blocking { app.widgets().set(widget, WidgetSettings(PhotoChoice.Favorites)) }
    deliver(RandomWidgetReceiver(), AppWidgetManager.ACTION_APPWIDGET_UPDATE, widget)
    run(widget, WidgetKind.Random)
    assertNotNull(store[widget].shown)
    val other = widget + 1
    blocking { store.show(other, store[widget].shown!!, byteArrayOf(1)) }
    deliver(RandomWidgetReceiver(), AppWidgetManager.ACTION_APPWIDGET_DELETED, other)
    run(other, WidgetKind.Random)
    assertEquals(setOf(widget), store.state.value.keys)
    assertEquals(WorkInfo.State.ENQUEUED, state(WidgetWork.periodic(widget)))
  }

  @Test
  fun `work for a widget that is not there ends itself`() {
    WidgetWork.schedule(app, 77, WidgetKind.Random)
    assertEquals(Result.success(), run(77, WidgetKind.Random))
    assertEquals(WorkInfo.State.CANCELLED, state(WidgetWork.periodic(77)))
    assertEquals("nothing asked for it", emptyList<String>(), asked)
  }

  @Test
  fun `what is set is kept, and shown at once`() {
    val widget = bind(WidgetKind.Random)
    blocking { app.widgets().set(widget, WidgetSettings(PhotoChoice.Favorites)) }
    assertEquals(PhotoChoice.Favorites, store[widget].settingsOf(anna).choice)
    assertTrue(work(WidgetWork.once(widget)).isNotEmpty() && work(WidgetWork.periodic(widget)).isNotEmpty())
  }

  @Test
  fun `whoever is signed out sets nothing, and the widget is there`() {
    sessions.state.value = SessionState.SignedOut
    val widget = bind(WidgetKind.Random)
    blocking { app.widgets().set(widget, WidgetSettings(PhotoChoice.Favorites)) }
    assertEquals(emptyMap<Int, StoredWidget>(), store.state.value)
    assertTrue(work(WidgetWork.periodic(widget)).isNotEmpty())
  }

  // While the app runs

  private fun started(vararg ids: Int) {
    blocking { app.widgets().start() }
    ids.forEach { assertEquals(emptyList<WorkInfo>(), work(WidgetWork.once(it))) }
  }

  @Test
  fun `a photo that may not be shown any more goes at once, and another follows`() {
    val widget = bind(WidgetKind.Random)
    run(widget, WidgetKind.Random)
    val named = TimelineScope.RemoteAssets(listOf(id(1)))
    timelines.put(named, listOf(photo(1)))
    started(widget)
    Thread.sleep(100)
    assertNotNull(store[widget].shown)
    // A timeline that says otherwise is not believed.
    timelines.put(named, listOf(photo(1, visibility = AssetVisibility.Locked)))
    eventually("gone") { store[widget].shown == null }
    eventually("its file, too") { folder.list()!!.filter { it != "widgets.json.new" } == listOf("widgets.json") }
    eventually("another") { work(WidgetWork.once(widget)).isNotEmpty() }
    eventually("not watched any more") { named in timelines.closed }
  }

  @Test
  fun `somebody signs in`() {
    sessions.state.value = SessionState.SignedOut
    val widget = bind(WidgetKind.Random)
    started(widget)
    Thread.sleep(100)
    sessions.state.value = SessionState.Active(Session(ben, 2))
    eventually("asked for") { work(WidgetWork.once(widget)).isNotEmpty() }
  }

  @Test
  fun `the first photos of an account, for a widget that has none`() {
    val (with, without) = bind(WidgetKind.Random) to bind(WidgetKind.Random)
    run(with, WidgetKind.Random)
    started(with, without)
    sync.value = SyncStatus(completedAt = 5)
    eventually("asked for") { work(WidgetWork.once(without)).isNotEmpty() }
    assertEquals(emptyList<WorkInfo>(), work(WidgetWork.once(with)))
  }

  @Test
  fun `the server is back, for a widget that waits for it`() {
    val (with, without) = bind(WidgetKind.Random) to bind(WidgetKind.Random)
    run(with, WidgetKind.Random)
    pictures = false
    link.value = ServerLink("https://photos.example", ServerState.Unreachable)
    timelines.put(TimelineScope.Main(), listOf(photo(4)))
    // As a sync that brought it does.
    blocking { app.widgets().write() }
    run(without, WidgetKind.Random)
    assertEquals(NoPhoto.Unreachable, store[without].without)
    started(with, without)
    Thread.sleep(100)
    link.value = ServerLink("https://photos.example", ServerState.Reachable)
    eventually("asked for") { work(WidgetWork.once(without)).isNotEmpty() }
    assertEquals(emptyList<WorkInfo>(), work(WidgetWork.once(with)))
  }

  @Test
  fun `the app's shortcuts name the Space with the most new photos, with no widget placed, and go when nobody is signed in`() {
    spaces.value = listOf(Space(id(60), "Climbing crew", null, "green", ben.userId, null, null, false, false, 5, 0, 0, emptyList(), 3, 0, emptyList(), null, false, newPhotos = 23))
    started()
    blocking { app.widgets().write() }
    fun shortcuts() = ShortcutManagerCompat.getDynamicShortcuts(app).sortedBy { it.rank }
    eventually("published") { shortcuts().map { it.id } == listOf("search", "space", "backup", "memories") }
    assertEquals("Climbing crew", "${shortcuts()[1].shortLabel}")
    assertEquals("Climbing crew · 23 new photos", "${shortcuts()[1].longLabel}")
    sessions.state.value = SessionState.SignedOut
    eventually("gone") { shortcuts().isEmpty() }
  }

  @Test
  fun `nothing of the session is left on the phone after it`() {
    val widget = bind(WidgetKind.Memories)
    blocking { store.set(widget, anna, WidgetSettings(PhotoChoice.Album(id(50)))) }
    run(widget, WidgetKind.Memories)
    val secrets = listOf(id(2), id(90)).map { "$it" }
    fun found() = app.dataDir.walkTopDown().filter { it.isFile && "pictures" !in it.path }.filter { file -> file.readBytes().decodeToString().let { text -> secrets.any { it in text } } }.toList()
    assertEquals("only where it is said", setOf(File(folder, "widgets.json"), File(shelfFolder, "shelf.json")), found().toSet())
    blocking {
      store.sessionEnd { }.onEnd(anna, SessionEnd.Expired)
      shelf.sessionEnd().onEnd(anna, SessionEnd.Expired)
    }
    assertEquals(ShelfContents.SignedOut, shelf.contents.value)
    assertEquals(emptyList<File>(), found())
    assertFalse(folder.list()!!.any { it.endsWith(".jpg") })
  }

  // End to end

  /** The order `fixtures/README.md` ("Widgets") gives, written here from it: SplitMix64 and Fisher-Yates from the last place down. */
  private fun readmeOrder(items: List<RemoteId>, seed: Long): List<RemoteId> {
    var state = seed.toULong()
    fun next(): ULong {
      state += 0x9E3779B97F4A7C15uL
      var z = state
      z = (z xor (z shr 30)) * 0xBF58476D1CE4E5B9uL
      z = (z xor (z shr 27)) * 0x94D049BB133111EBuL
      return z xor (z shr 31)
    }
    val out = items.toMutableList()
    for (i in out.size - 1 downTo 1) {
      val j = (next() % (i + 1).toULong()).toInt()
      out[i] = out[j].also { out[j] = out[i] }
    }
    return out
  }

  @Test
  fun `the database fills the shelf, and an album widget's work draws the photo the shared order has for its state`() {
    val widget = bind(WidgetKind.Random)
    val album = id(50)
    timelines.put(TimelineScope.Album(album), listOf(photo(40), photo(41), photo(42, owner = ben)))
    blocking { store.set(widget, anna, WidgetSettings(PhotoChoice.Album(album), showName = true)) }
    // Begun 45 minutes ago and moved on twice: place 2 + 2 of three photos, the second round's second photo.
    val state = WidgetState(seed = 7, start = System.currentTimeMillis() - 45 * 60_000, offset = 2)
    blocking { store.keepState(WidgetStateKey("random", "album:$album", "systemSmall"), state) }
    blocking { app.widgets().write() }
    val file = ShelfFile.read(File(shelfFolder, "shelf.json").readText()) as ShelfContents.Ready
    val written = file.shelf.sets.getValue("album:$album").photos.map { it.id }
    assertEquals("all of the album, whoever added them", setOf(id(40), id(41), id(42)), written.toSet())
    assertEquals(Result.success(), run(widget, WidgetKind.Random))
    val expected = readmeOrder(written, state.seed + 1)[1]
    val shown = store[widget].shown!!
    assertEquals(expected, shown.asset)
    assertEquals(PhotoTitle.Album("Zug") to album, shown.title to shown.album)
    assertEquals("the one photo about to be shown is asked of the server", listOf("photo ${expected.low}"), asked)
    // As a launcher draws it: that photo's picture, its name, and a tap that opens it in its album.
    val widgets = blocking { app.widgets() }
    val bitmap = android.graphics.BitmapFactory.decodeFile(store.picture(shown).path)
    val views = blocking {
      @OptIn(ExperimentalGlanceRemoteViewsApi::class)
      GlanceRemoteViews().compose(app, DpSize(110.dp, 110.dp)) {
        WidgetContent(widgets.view(widget), bitmap, widgets.strings(), widgetColors(ColorPreset.Indigo), actionStartActivity(Intent("open")))
      }.remoteViews
    }
    val drawn = views.apply(app, FrameLayout(app))
    fun all(view: View): List<View> = listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { all(group.getChildAt(it)) } } ?: emptyList())
    assertTrue("a picture", all(drawn).any { it is android.widget.ImageView && it.drawable != null })
    assertEquals(listOf("Zug"), all(drawn).filterIsInstance<TextView>().map { it.text.toString() })
    assertEquals("noodle-gallery://asset?id=$expected&in=album:$album", WidgetView.Photo(shown).route()?.let(::linkTo))
  }


  /** As a launcher draws it: the widget's RemoteViews, applied. */
  @OptIn(ExperimentalGlanceRemoteViewsApi::class)
  private fun texts(widget: Int): List<String> {
    val widgets = blocking { app.widgets() }
    val views = blocking {
      GlanceRemoteViews().compose(app, DpSize(110.dp, 110.dp)) {
        WidgetContent(widgets.view(widget), null, widgets.strings(), widgetColors(ColorPreset.Indigo), actionStartActivity(Intent("open")))
      }.remoteViews
    }
    val drawn = views.apply(app, FrameLayout(app))
    fun texts(view: View): List<String> = when (view) {
      is TextView -> listOf(view.text.toString())
      is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
      else -> emptyList()
    }
    return texts(drawn)
  }

  @Test
  fun `after an update an empty album says so, never all photos, and a widget set by a later version is kept as it was`() {
    val (album, later) = bind(WidgetKind.Random) to bind(WidgetKind.Random)
    val space = """{"choice":{"type":"place","name":"Lisbon","extra":1},"caption":"placeAndDate"}"""
    folder.mkdirs()
    // As this version's predecessor wrote it, and a later one beside it.
    File(folder, "widgets.json").writeText(
      """{"widgets":{"$album":{"settings":{"anna":{"choice":{"type":"album","id":"${id(50)}"},"showName":true}}},"$later":{"settings":{"anna":$space},"next":1}}}""",
    )
    val updated = WidgetStore(folder) { problems += it }
    app.widgets = widgets(updated)
    timelines.put(TimelineScope.Album(id(50)), emptyList())
    assertEquals(Result.success(), run(album, WidgetKind.Random))
    assertEquals(null to NoPhoto.AlbumEmpty, updated[album].shown to updated[album].without)
    assertEquals(listOf("This album has no photos"), texts(album))
    assertEquals(Result.success(), run(later, WidgetKind.Random))
    assertEquals(listOf("Album not found"), texts(later))
    val kept = Json.parseToJsonElement(File(folder, "widgets.json").readText()).jsonObject.getValue("widgets").jsonObject.getValue("$later").jsonObject
    assertEquals(Json.parseToJsonElement(space), kept.getValue("settings").jsonObject.getValue("anna"))
    assertEquals("1", kept.getValue("next").toString())
    assertEquals("nothing was shown, nor asked for", emptyList<String>(), asked)
  }

  @Test
  fun `a large Space frame, the writer fills the shelf, the work draws the shared order's photo, and next twice moves it on as the plan says`() {
    val widget = bind(WidgetKind.Random)
    // Four cells by four, held upright.
    manager.updateAppWidgetOptions(
      widget,
      Bundle().apply {
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 330)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 330)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 330)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 330)
      },
    )
    val space = id(60)
    timelines.put(TimelineScope.Space(space), listOf(photo(60, owner = ben), photo(61, visibility = AssetVisibility.Archive), photo(62, owner = ben)))
    blocking { store.set(widget, anna, WidgetSettings(PhotoChoice.Space(space), caption = Caption.Place)) }
    val key = WidgetStateKey("random", "space:$space", "systemLarge")
    val start = System.currentTimeMillis()
    blocking { store.keepState(key, WidgetState(seed = 7, start = start)) }
    blocking { app.widgets().write() }
    val file = ShelfFile.read(File(shelfFolder, "shelf.json").readText()) as ShelfContents.Ready
    val written = file.shelf.sets.getValue("space:$space").photos
    assertEquals("all of the Space, archived too", setOf(id(60), id(61), id(62)), written.map { it.id }.toSet())
    assertEquals("Ben" to "Dolomites", written.first { it.id == id(60) }.ownerName to written.first().place)
    assertEquals(ShelfCollection("space:$space", "Climbing crew", "space", "spaces"), file.shelf.collection(WidgetSource.Space(space)))
    val order = readmeOrder(written.map { it.id }, 7)
    assertEquals(Result.success(), run(widget, WidgetKind.Random))
    assertEquals(order[0], store[widget].shown!!.asset)
    // As a launcher draws the large size: the badge, the caption and the three buttons.
    val widgets = blocking { app.widgets() }
    fun drawn(): View {
      val shown = store[widget].shown!!
      val bitmap = android.graphics.BitmapFactory.decodeFile(store.picture(shown).path)
      val views = blocking {
        @OptIn(ExperimentalGlanceRemoteViewsApi::class)
        GlanceRemoteViews().compose(app, DpSize(330.dp, 330.dp)) {
          WidgetContent(widgets.view(widget), bitmap, widgets.strings(), widgetColors(ColorPreset.Indigo), actionStartActivity(Intent("open")), controls = ::frameControl)
        }.remoteViews
      }
      return views.apply(app, FrameLayout(app))
    }
    fun all(view: View): List<View> = listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { all(group.getChildAt(it)) } } ?: emptyList())
    val first = all(drawn())
    val texts = first.filterIsInstance<TextView>().map { it.text.toString() }
    assertTrue("$texts", "Climbing crew" in texts && "Dolomites" in texts)
    val labels = first.mapNotNull { it.contentDescription?.toString() }
    assertTrue("$labels", labels.containsAll(listOf("Previous photo", "Shuffle", "Next photo")))
    // The button, as the launcher runs it.
    val glance = blocking { GlanceAppWidgetManager(app).getGlanceIdBy(widget) }
    for (place in 1..2) {
      blocking { FrameControl().onAction(app, glance, actionParametersOf(FrameControl.STEP to WidgetStep.Next.name)) }
      assertEquals("after next $place times", order[place], store[widget].shown!!.asset)
    }
    assertEquals(WidgetState(7, start, 2), store.widgetState(key))
    assertEquals("the photo about to be shown is asked of the server each time", order.map { "photo ${it.low}" }, asked)
    assertEquals("noodle-gallery://asset?id=${order[2]}&in=space:$space", WidgetView.Photo(store[widget].shown!!).route()?.let(::linkTo))
  }

  private fun all(view: View): List<View> = listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { all(group.getChildAt(it)) } } ?: emptyList())

  @OptIn(ExperimentalGlanceRemoteViewsApi::class)
  private fun texts(size: DpSize, content: @androidx.compose.runtime.Composable () -> Unit): List<String> {
    val views = blocking { GlanceRemoteViews().compose(app, size) { content() }.remoteViews }
    return all(views.apply(app, FrameLayout(app))).filterIsInstance<TextView>().map { it.text.toString() }
  }

  @Test
  fun `a pulse, the server's Spaces list and the database fill the shelf, and the widget draws what is new and who added it`() {
    val widget = bind(WidgetKind.Pulse)
    val space = id(60)
    // Noon today on the machine's own clock: "2 hr. ago" stays today whatever hour the test runs (at 01:00 it was yesterday).
    val now = java.time.LocalDate.now().atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    timelines.put(TimelineScope.Space(space), listOf(photo(60, owner = ben), photo(61, visibility = AssetVisibility.Locked), photo(62, owner = ben)))
    spaces.value = listOf(
      Space(
        space, "Climbing crew", null, "green", ben.userId, null, null, false, false, now - 2 * 3_600_000, 0, 0, emptyList(), 3, 0, emptyList(), null, false,
        newPhotos = 2, lastContributor = "Ben", lastContributorId = ben.userId,
      ),
    )
    spacesList.next = listOf(ServerSpace(space, "Climbing crew", ben.userId, photos = 3, recent = listOf(id(61), id(60), id(62)), newPhotos = 2, lastContributor = "Ben", lastContributorId = ben.userId))
    val widgets = blocking { app.widgets() }
    blocking { widgets.write() }
    assertEquals("a write in the app reads no list: the screens do", 0, spacesList.refreshes)
    blocking { widgets.write(background = true) }
    assertEquals("a background run asks the server, as no screen does", 1, spacesList.refreshes)
    val written = (shelf.contents.value as ShelfContents.Ready).shelf
    val facts = written.facts.getValue("space:$space")
    assertEquals(2 to ShelfContributor(ben.userId, "Ben"), facts.newCount to facts.lastContributor)
    assertEquals("the newest by date taken, the locked one left out", listOf(id(62), id(60)), facts.recent?.map { it.id })
    assertEquals(false, facts.neverOpened)
    // The work of a pulse draws what is there: it asks nothing of its own.
    assertEquals(Result.success(), run(widget, WidgetKind.Pulse))
    assertEquals(emptyList<String>(), asked)
    // As a launcher draws four cells by two.
    val plan = PulsePlanner.plan(WidgetSource.Spaces, widgets.shelf.contents.value, WidgetRefresher.MEDIUM, now)
    val pictures = blocking { widgets.cells(plan.photoIds(), PulseWidget.CELL_DP) }
    assertEquals("each photo once, from the database", setOf(id(62), id(60)), pictures.keys)
    val texts = texts(DpSize(330.dp, 150.dp)) { PulseContent(plan, widgets.strings(), widgetColors(ColorPreset.Indigo), now, pictures) { actionStartActivity(Intent("open")) } }
    assertEquals(listOf("Climbing crew", "2", "new from Ben", "Last added 2 hr. ago"), texts)
  }

  @Test
  fun `a Space mosaic, the writer fills its newest photos, the server is asked about each shown, and the widget draws those it may show`() {
    val widget = bind(WidgetKind.Mosaic)
    val space = id(60)
    timelines.put(
      TimelineScope.Space(space),
      listOf(photo(70, owner = ben, uploadedAt = 3), photo(71, uploadedAt = 2), photo(72, owner = ben, uploadedAt = 1), photo(73, visibility = AssetVisibility.Locked, uploadedAt = 9)),
    )
    spacesList.next = listOf(ServerSpace(space, "Climbing crew", ben.userId, photos = 3, recent = emptyList(), newPhotos = 0))
    server.refused += id(71)
    val widgets = blocking { app.widgets() }
    blocking { widgets.store.set(widget, anna, WidgetSettings(choice = PhotoChoice.Space(space))) }
    blocking { widgets.write(background = true) }
    assertEquals("a mosaic of a Space asks for the Spaces list in a background run", 1, spacesList.refreshes)
    fun facts() = (shelf.contents.value as ShelfContents.Ready).shelf.facts.getValue("space:$space")
    assertEquals("newest added first; the locked one never written, the one the server refuses swept", listOf(id(70), id(72)), facts().newest?.map { it.id })
    assertEquals(listOf("photo 70", "photo 71", "photo 72"), asked)
    // The work draws what is there, asking again only after 20 minutes.
    assertEquals(Result.success(), run(widget, WidgetKind.Mosaic))
    assertEquals(3, asked.size)
    clock += WidgetPlanner.STEP + 1
    assertEquals(Result.success(), run(widget, WidgetKind.Mosaic))
    assertEquals(listOf("photo 70", "photo 71", "photo 72", "photo 70", "photo 72"), asked)
    val plan = MosaicPlanner.plan(WidgetSource.Space(space), widgets.shelf.contents.value, WidgetRefresher.MEDIUM, clock)
    val pictures = blocking { mosaicPictures(mapOf(WidgetRefresher.MEDIUM to plan)) { ids, side -> widgets.cells(ids, side) } }
    assertEquals("each photo once, from the database", setOf(id(70), id(72)), pictures.keys)
    val texts = texts(DpSize(330.dp, 150.dp)) { MosaicContent(plan, widgets.strings(), widgetColors(ColorPreset.Indigo), clock, pictures) { actionStartActivity(Intent("open")) } }
    assertEquals(listOf("Climbing crew · 3"), texts)
    assertEquals(listOf("asset?id=${id(70)}&in=space:$space", "asset?id=${id(72)}&in=space:$space"), plan.cells.map { it.link })
  }

  @Test
  fun `a mosaic set to an album the shelf has no photos for is written for at its first work, and offline its photos stay`() {
    val widget = bind(WidgetKind.Mosaic)
    timelines.put(TimelineScope.Album(id(50)), listOf(photo(80, uploadedAt = 1)))
    val widgets = blocking { app.widgets() }
    blocking { widgets.store.set(widget, anna, WidgetSettings(choice = PhotoChoice.Album(id(50)))) }
    server.error = AppError.Offline
    assertEquals(Result.success(), run(widget, WidgetKind.Mosaic))
    val facts = (shelf.contents.value as ShelfContents.Ready).shelf.facts.getValue("album:${id(50)}")
    assertEquals("Zug" to 1, facts.name to facts.count)
    assertEquals(listOf(id(80)), facts.newest?.map { it.id })
  }

  @Test
  fun `a Space person with a birthday in three days, the writer fills their facts, the work draws the birthday, and the day's end is set to wake it`() {
    val zone = TimeZone.getDefault()
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    try {
      // Friday 15 January 2027, 08:00 UTC; Lea was born on Monday 18 January 2021.
      assertEquals(LocalDate.of(2027, 1, 15), LocalDate.ofInstant(java.time.Instant.ofEpochMilli(clock), ZoneOffset.UTC))
      val widget = bind(WidgetKind.Person)
      val space = id(60)
      val lea = id(81)
      people.value = PeopleList(
        listOf(
          Person(PersonRef(id(80)), "Mia", photos = 12),
          Person(PersonRef(lea, space), "Lea", LocalDate.of(2021, 1, 18), updatedAt = 77, photos = 31),
        ),
        PeopleOrigin.Server, readAt = clock,
      )
      spacePersonPhotos[space to lea] = FakeServerList<List<RemoteId>>().apply { next = listOf(id(90), id(91), id(92), id(93)) }
      timelines.put(
        TimelineScope.RemoteAssets(listOf(id(90), id(91), id(92), id(93))),
        listOf(photo(90, owner = ben, uploadedAt = clock - 3_600_000), photo(91, uploadedAt = clock - 8 * 86_400_000), photo(92, owner = ben), photo(93, visibility = AssetVisibility.Locked, uploadedAt = clock)),
      )
      server.refused += id(91)
      val widgets = blocking { app.widgets() }
      blocking { widgets.store.set(widget, anna, WidgetSettings(choice = PhotoChoice.SpacePerson(space, lea))) }
      blocking { widgets.write(background = true) }
      val facts = (shelf.contents.value as ShelfContents.Ready).shelf.facts.getValue("space-person:$space:$lea")
      assertEquals("Lea" to 31, facts.name to facts.count)
      assertEquals("2021-01-18", facts.birthDate)
      assertEquals("newest taken first; the locked one never written, the one the server refuses swept", listOf(id(92), id(90)), facts.recent?.map { it.id })
      assertEquals("added this week, the locked one not counted", 1, facts.addedThisWeek)
      assertEquals("no Space person's facts for Mia, whom no widget shows", null, (shelf.contents.value as ShelfContents.Ready).shelf.facts["person:${id(80)}"])
      // The work draws it, and the phone is to wake it when the day ends.
      assertEquals(Result.success(), run(widget, WidgetKind.Person))
      val alarm = shadowOf(app.getSystemService(android.app.AlarmManager::class.java)).peekNextScheduledAlarm()
      assertEquals("at the next midnight, Saturday 00:00 UTC", java.time.Instant.parse("2027-01-16T00:00:00Z").toEpochMilli(), alarm?.triggerAtMs)
      assertEquals(android.app.AlarmManager.RTC, alarm?.getType())
      // As a launcher draws two cells by two, and four by two.
      val plans = listOf(WidgetRefresher.SMALL, WidgetRefresher.MEDIUM).associateWith { PersonPlanner.plan(WidgetSource.SpacePerson(space, lea), widgets.shelf.contents.value, it, clock) }
      val pictures = blocking { personPictures(plans, { ids -> widgets.cells(ids, PersonWidget.CELL_DP) }) { plan -> widgets.face(plan.source!!, plan.face!!, PersonWidget.FACE_DP) } }
      assertNotNull("the face, from the Space's people", pictures.face)
      assertTrue(fetched.toString(), "shared-spaces/$space/people/$lea/thumbnail" in fetched)
      assertEquals(setOf(id(92), id(90)), pictures.photos.keys)
      val link = "people?id=$lea&space=$space"
      fun drawn(size: DpSize, family: String) = texts(size) {
        PersonContent(plans.getValue(family), widgets.strings(), widgetColors(ColorPreset.Indigo), clock, pictures) { actionStartActivity(Intent(it)) }
      }
      assertEquals(listOf("Birthday", "Lea turns 6", "on Monday"), drawn(DpSize(110.dp, 110.dp), WidgetRefresher.SMALL))
      assertEquals(listOf("Lea", "Turns 6 on Monday", "1 new this week"), drawn(DpSize(330.dp, 150.dp), WidgetRefresher.MEDIUM))
      assertEquals(link, plans.getValue(WidgetRefresher.SMALL).link)
      // At midnight the alarm comes: the work is asked for at once.
      val before = work(WidgetWork.once(widget)).map { it.id }
      MidnightReceiver().onReceive(app, Intent(Midnight.ACTION))
      eventually("the work after midnight") { work(WidgetWork.once(widget)).map { it.id }.let { it.isNotEmpty() && it != before } }
    } finally {
      TimeZone.setDefault(zone)
    }
  }

  @Test
  fun `a Birthdays widget, the writer fills its list, the work draws tomorrow's, and at midnight the alarm comes and it draws today's`() {
    val zone = TimeZone.getDefault()
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    try {
      // Friday 15 January 2027, 08:00 UTC. Mia turns 4 tomorrow; Lea, of the Space, 6 on Monday; Rex the dog in March; Ana has no birthday.
      val widget = bind(WidgetKind.Birthdays)
      val space = id(60)
      val (mia, lea, rex) = Triple(id(80), id(81), id(82))
      people.value = PeopleList(
        listOf(
          Person(PersonRef(mia), "Mia", LocalDate.of(2023, 1, 16), updatedAt = 7, isFavorite = true),
          Person(PersonRef(lea, space), "Lea", LocalDate.of(2021, 1, 18)),
          Person(PersonRef(rex), "Rex", LocalDate.of(2019, 3, 2), isPet = true),
          Person(PersonRef(id(83)), "Ana"),
        ),
        PeopleOrigin.Server, readAt = clock,
      )
      val widgets = blocking { app.widgets() }
      blocking { widgets.store.set(widget, anna, WidgetSettings(choice = PhotoChoice.Birthdays(null))) }
      blocking { widgets.write(background = true) }
      val list = (shelf.contents.value as ShelfContents.Ready).shelf.birthdays.getValue(BirthdaysPlanner.EVERYONE)
      assertEquals(listOf("Mia", "Lea", "Rex"), list.map { it.name })
      assertEquals(ShelfBirthday("space-person:$space:$lea", "Lea", "2021-01-18", ShelfWriter.faceOf(lea, null), "Climbing crew"), list[1])
      // The work draws it, and the phone is to wake it when the day ends.
      assertEquals(Result.success(), run(widget, WidgetKind.Birthdays))
      val alarms = shadowOf(app.getSystemService(android.app.AlarmManager::class.java))
      assertEquals("at the next midnight, Saturday 00:00 UTC", java.time.Instant.parse("2027-01-16T00:00:00Z").toEpochMilli(), alarms.peekNextScheduledAlarm()?.triggerAtMs)
      assertEquals(android.app.AlarmManager.RTC, alarms.peekNextScheduledAlarm()?.getType())
      fun drawn(size: DpSize): List<String> {
        val family = WidgetRefresher.familyOf(size.width.value.toInt(), size.height.value.toInt())
        val plans = listOf(WidgetRefresher.SMALL, WidgetRefresher.MEDIUM, WidgetRefresher.LARGE).associateWith { BirthdaysPlanner.plan(WidgetSource.Birthdays(null), widgets.shelf.contents.value, it, clock) }
        val faces = blocking { birthdayFaces(plans) { row -> widgets.face(row.source, row.face!!, BirthdaysWidget.FACE_DP) } }
        return texts(size) { BirthdaysContent(plans.getValue(family), widgets.strings(), widgetColors(ColorPreset.Indigo), clock, faces) { actionStartActivity(Intent(it)) } }
      }
      assertEquals(listOf("Tomorrow", "Mia turns 4"), drawn(DpSize(110.dp, 110.dp)))
      assertTrue(fetched.toString(), "people/$mia/thumbnail" in fetched)
      assertTrue(fetched.toString(), "shared-spaces/$space/people/$lea/thumbnail" in fetched)
      // Midnight: the alarm comes, the work is asked for at once, and draws the day that began.
      clock = java.time.Instant.parse("2027-01-16T00:01:00Z").toEpochMilli()
      val before = work(WidgetWork.once(widget)).map { it.id }
      MidnightReceiver().onReceive(app, Intent(Midnight.ACTION))
      eventually("the work after midnight") { work(WidgetWork.once(widget)).map { it.id }.let { it.isNotEmpty() && it != before } }
      assertEquals(Result.success(), run(widget, WidgetKind.Birthdays))
      assertEquals("the next midnight", java.time.Instant.parse("2027-01-17T00:00:00Z").toEpochMilli(), alarms.peekNextScheduledAlarm()?.triggerAtMs)
      assertEquals(listOf("Today", "Mia turns 4"), drawn(DpSize(110.dp, 110.dp)))
      assertEquals(listOf("Birthdays", "Sat, Jan 16", "Mia turns 4", "Today"), drawn(DpSize(330.dp, 150.dp)))
      assertEquals(
        listOf("Birthdays", "Next 30 days", "Mia turns 4", "Today", "Lea turns 6", "Mon, Jan 18 · Climbing crew"), drawn(DpSize(330.dp, 330.dp)),
      )
    } finally {
      TimeZone.setDefault(zone)
    }
  }

  @Test
  fun `the clock set, another time zone, a start of the phone or an update, the widgets that say the day are drawn anew, which sets the alarm again`() {
    val person = bind(WidgetKind.Person)
    val frame = bind(WidgetKind.Random)
    fun ids(widget: Int) = work(WidgetWork.once(widget)).map { it.id }.toSet()
    val actions = listOf(Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Midnight.ACTION)
    for (action in actions) {
      val before = ids(person)
      MidnightReceiver().onReceive(app, Intent(action))
      eventually(action) { (ids(person) - before).isNotEmpty() }
    }
    val before = ids(person)
    MidnightReceiver().onReceive(app, Intent(Intent.ACTION_DATE_CHANGED))
    assertEquals("not the date's broadcast, which a manifest receiver does not get", before, ids(person))
    assertEquals("a photo frame has its own clock", emptySet<java.util.UUID>(), ids(frame))
  }

  @Test
  fun `when the app starts, the midnight alarm is set for a birthday that is close`() {
    val zone = TimeZone.getDefault()
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    try {
      val widget = bind(WidgetKind.Person)
      val mia = WidgetSource.Person(id(80))
      blocking { store.set(widget, anna, WidgetSettings(choice = PhotoChoice.Person(id(80)))) }
      val photo = ShelfPhoto(id(90), ShelfWriter.fileOf(id(90)), "asset?id=${id(90)}")
      // Friday 15 January 2027; Mia turns 6 on Monday.
      blocking {
        shelf.write(
          Shelf(clock, anna.local, collections = listOf(ShelfCollection(mia.identity, "Mia", ShelfCollection.PERSON)), facts = mapOf(mia.identity to ShelfFacts("Mia", birthDate = "2021-01-18", recent = listOf(photo)))),
        )
      }
      val alarms = shadowOf(app.getSystemService(android.app.AlarmManager::class.java))
      assertNull(alarms.peekNextScheduledAlarm())
      app.widgets!!.start()
      assertEquals(java.time.Instant.parse("2027-01-16T00:00:00Z").toEpochMilli(), alarms.peekNextScheduledAlarm()?.triggerAtMs)
    } finally {
      TimeZone.setDefault(zone)
    }
  }

  @Test
  fun `no person widget placed, no alarm and no people list`() {
    bind(WidgetKind.Random)
    blocking { app.widgets().write(background = true) }
    assertNull(shadowOf(app.getSystemService(android.app.AlarmManager::class.java)).peekNextScheduledAlarm())
  }

  @Test
  fun `no pulse placed, no list is asked for`() {
    bind(WidgetKind.Random)
    blocking { app.widgets().write(background = true) }
    assertEquals(0, spacesList.refreshes)
  }

  @Test
  fun `backup moves, the Backup widget and the tile follow, at once for a state, at most once a minute for counts and only with the screen on`() {
    bind(WidgetKind.Backup)
    val widgets = blocking { app.widgets() }
    blocking { widgets.write() }
    val first = (shelf.contents.value as ShelfContents.Ready).shelf
    widgets.start()
    fun drawn(): ShelfBackup? = (shelf.contents.value as ShelfContents.Ready).shelf.backup
    val running = ShelfBackup(100, 40, 60, "running", lastUploadAt = clock)
    backup.value = running
    assertEquals(running, drawn())
    assertEquals("the rest of the shelf stays, and how old it is", first.writtenAt to first.sets, (shelf.contents.value as ShelfContents.Ready).shelf.let { it.writtenAt to it.sets })
    // Uploads go on: not drawn per upload.
    clock += 30_000
    backup.value = running.copy(done = 50, waiting = 50)
    assertEquals(running, drawn())
    clock += 31_000
    backup.value = running.copy(done = 60, waiting = 40)
    assertEquals(running.copy(done = 60, waiting = 40), drawn())
    // The screen is off: the counts wait, the end of the run does not.
    screenOn = false
    clock += 120_000
    backup.value = running.copy(done = 90, waiting = 10)
    assertEquals(running.copy(done = 60, waiting = 40), drawn())
    val ended = ShelfBackup(100, 100, 0, "idle", lastUploadAt = clock)
    backup.value = ended
    assertEquals(ended, drawn())
    // A sync writes the rest: while backup's state cannot be read, what was there stays.
    backup.value = null
    blocking { widgets.write() }
    assertEquals(ended, drawn())
    // What the widget and the tile show of it.
    val plan = BackupPlanner.plan(shelf.contents.value, WidgetRefresher.MEDIUM)
    val texts = texts(DpSize(330.dp, 150.dp)) { BackupContent(plan, widgets.strings(), widgetColors(ColorPreset.Indigo), clock) { _, _ -> actionStartActivity(Intent("open")) } }
    assertEquals(listOf("100%", "All backed up", "100 of 100 backed up · now", "Back up now"), texts)
    assertEquals(TileState("Back up", "All backed up", active = false), tileOf(drawn(), widgets.strings()))
  }

  @Test
  fun `nothing of backup is followed while no Backup widget or tile is there`() {
    bind(WidgetKind.Random)
    val widgets = blocking { app.widgets() }
    blocking { widgets.write() }
    widgets.start()
    backup.value = ShelfBackup(100, 40, 60, "running")
    assertNull((shelf.contents.value as ShelfContents.Ready).shelf.backup)
  }
  @Test
  fun `a Cleanup widget, the background run asks the overview's figures, the writer puts them on the shelf, the work draws them, and a day on they say their age`() {
    val zone = TimeZone.getDefault()
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    try {
      val widget = bind(WidgetKind.Cleanup)
      cleanupServer.asked.clear()
      val hogs = 70
      timelines.put(TimelineScope.RemoteAssets(listOf(id(hogs))), listOf(photo(hogs)))
      cleanupServer.counts += mapOf(
        de.opennoodle.gallery.core.rest.cleanup.CleanupQueue.SpaceHogs to de.opennoodle.gallery.core.rest.cleanup.QueueCount(6, 1_288_490_189),
        de.opennoodle.gallery.core.rest.cleanup.CleanupQueue.Duplicates to de.opennoodle.gallery.core.rest.cleanup.QueueCount(12, 314_572_800),
        de.opennoodle.gallery.core.rest.cleanup.CleanupQueue.Blurry to de.opennoodle.gallery.core.rest.cleanup.QueueCount(38, 104_857_600),
      )
      cleanupServer.firsts[de.opennoodle.gallery.core.rest.cleanup.CleanupQueue.SpaceHogs] = cleanupPhoto(hogs, video = true)
      cleanupServer.firsts[de.opennoodle.gallery.core.rest.cleanup.CleanupQueue.Blurry] = cleanupPhoto(71)
      val widgets = blocking { app.widgets() }
      blocking { widgets.write(background = true) }
      val written = (shelf.contents.value as ShelfContents.Ready).shelf.cleanup!!
      assertEquals(clock to 1_707_920_589L, written.fetchedAt to written.bytes)
      assertEquals(listOf(ShelfWriter.fileOf(id(hogs)), null, null), written.queues.filter { it.count > 0 }.map { it.picture })
      assertEquals("one fetch of the overview's calls", 1, cleanupServer.asked.count { it == "count space_hogs" })
      // The work draws what the shelf has, asking the server nothing more.
      val asked = cleanupServer.asked.size
      assertEquals(Result.success(), run(widget, WidgetKind.Cleanup))
      assertEquals(asked, cleanupServer.asked.size)
      fun drawn(size: DpSize): List<String> {
        val plans = CleanupWidget.FAMILIES.associateWith { CleanupPlanner.plan(widgets.shelf.contents.value, it, clock) }
        val pictures = blocking { cleanupPictures(plans) { ids, side -> widgets.cells(ids, side) } }
        val family = WidgetRefresher.familyOf(size.width.value.toInt(), size.height.value.toInt())
        return texts(size) { CleanupContent(plans.getValue(family), widgets.strings(), widgetColors(ColorPreset.Indigo), clock, pictures) { actionStartActivity(Intent(it)) } }
      }
      assertEquals(listOf("1.6 GiB", "you could free", "Review"), drawn(DpSize(110.dp, 110.dp)))
      assertEquals(listOf("Cleanup", "1.6 GiB to free", "Space hogs", "6 files", "Duplicates", "12 groups", "Blurry & botched", "38"), drawn(DpSize(330.dp, 150.dp)))
      assertTrue("the queue's picture, at a cell's size, of the photo the database has", fetched.any { it.startsWith("assets/${id(hogs)}/thumbnail") })
      // A day and a moment on, offline: the figures stay and say the day they are of.
      clock += 24 * 3_600_000L + 1
      cleanupServer.refused += de.opennoodle.gallery.core.rest.cleanup.CleanupQueue.quickWins.associateWith { AppError.Offline }
      blocking { widgets.write(background = true) }
      assertEquals(written, (shelf.contents.value as ShelfContents.Ready).shelf.cleanup)
      assertEquals(listOf("1.6 GiB", "you could free", "as of yesterday", "Review"), drawn(DpSize(110.dp, 110.dp)))
    } finally {
      TimeZone.setDefault(zone)
    }
  }

  @Test
  fun `a Cleanup queue's picture the server refuses is swept, and the queue keeps its figures and draws its symbol`() {
    bind(WidgetKind.Cleanup)
    timelines.put(TimelineScope.RemoteAssets(listOf(id(70))), listOf(photo(70)))
    cleanupServer.counts[de.opennoodle.gallery.core.rest.cleanup.CleanupQueue.SpaceHogs] = de.opennoodle.gallery.core.rest.cleanup.QueueCount(6, 600)
    cleanupServer.firsts[de.opennoodle.gallery.core.rest.cleanup.CleanupQueue.SpaceHogs] = cleanupPhoto(70)
    server.refused += id(70)
    val widgets = blocking { app.widgets() }
    blocking { widgets.write(background = true) }
    assertTrue("the server is asked about the cover", "photo 70" in asked)
    val hogs = (shelf.contents.value as ShelfContents.Ready).shelf.cleanup!!.queues.first { it.id == "space_hogs" }
    assertEquals(ShelfCleanupQueue("space_hogs", 6, 600), hogs)
  }

  @Test
  fun `no Cleanup widget placed, the background run asks nothing of Cleanup`() {
    bind(WidgetKind.Random)
    blocking { app.widgets().write(background = true) }
    assertEquals(emptyList<String>(), cleanupServer.asked)
    assertNull((shelf.contents.value as ShelfContents.Ready).shelf.cleanup)
  }

  @Test
  fun `a Cleanup widget placed with nothing of Cleanup on the shelf asks for it at its first work, and only then`() {
    // Its receiver asks for its work when it is added.
    val widget = bind(WidgetKind.Cleanup)
    assertEquals(1, cleanupServer.asked.count { it == "calendar" })
    assertNotNull((shelf.contents.value as ShelfContents.Ready).shelf.cleanup)
    assertEquals(Result.success(), run(widget, WidgetKind.Cleanup))
    assertEquals("the next work draws what is there", 1, cleanupServer.asked.count { it == "calendar" })
  }
}
