package de.opennoodle.gallery.bench.host

import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import de.opennoodle.gallery.bench.probe.Point
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.ActionContext
import de.opennoodle.gallery.feature.actions.ActionTransfers
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.GridPlace
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.PageTimelines
import de.opennoodle.gallery.core.api.PeopleQuery
import de.opennoodle.gallery.ui.timeline.PhotoPlaces
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.Surface
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TileMarks
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.api.ViewerSettings
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.model.Bar
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Page
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.rest.cleanup.CleanupHub
import de.opennoodle.gallery.core.rest.cleanup.MarksStore
import de.opennoodle.gallery.core.rest.cleanup.ServerKind
import de.opennoodle.gallery.core.rest.cleanup.Support
import de.opennoodle.gallery.core.rest.cleanup.monthDayOf
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.EditAction
import de.opennoodle.gallery.core.rest.editor.EditCalls
import de.opennoodle.gallery.core.rest.editor.EditSession
import de.opennoodle.gallery.core.rest.editor.EditTools
import de.opennoodle.gallery.core.rest.editor.EditedPhoto
import de.opennoodle.gallery.core.rest.editor.PhotoSize
import de.opennoodle.gallery.core.rest.editor.Trim
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.PersonFace
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchServer
import de.opennoodle.gallery.core.rest.search.SearchWarmUp
import de.opennoodle.gallery.core.rest.search.TypingAction
import de.opennoodle.gallery.core.rest.search.TypingModel
import de.opennoodle.gallery.core.rest.search.standard
import de.opennoodle.gallery.feature.actions.ActionPorts
import de.opennoodle.gallery.feature.actions.Downloaded
import de.opennoodle.gallery.feature.actions.SelectionActions
import de.opennoodle.gallery.feature.actions.SelectionActionsLayer
import de.opennoodle.gallery.feature.actions.Shared
import de.opennoodle.gallery.feature.cleanup.cleanupRows
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.feature.collections.albums.AlbumsModel
import de.opennoodle.gallery.feature.collections.albums.AlbumsTab
import de.opennoodle.gallery.feature.collections.spaces.SpacesModel
import de.opennoodle.gallery.feature.collections.spaces.SpacesTab
import de.opennoodle.gallery.feature.editor.EditorClip
import de.opennoodle.gallery.feature.editor.EditorOverlay
import de.opennoodle.gallery.feature.editor.EditorPorts
import de.opennoodle.gallery.feature.editor.EditorStage
import de.opennoodle.gallery.feature.editor.editorPicture
import de.opennoodle.gallery.feature.folders.folderRows
import de.opennoodle.gallery.core.model.grid.WidgetSize
import de.opennoodle.gallery.feature.library.CollectionsSection
import de.opennoodle.gallery.feature.library.CollectionsViews
import de.opennoodle.gallery.feature.library.CollectionsWidgetId
import de.opennoodle.gallery.feature.library.FittedRows
import de.opennoodle.gallery.feature.library.PlainHeading
import de.opennoodle.gallery.feature.library.SectionFrame
import de.opennoodle.gallery.feature.library.WidgetShapes
import de.opennoodle.gallery.feature.library.albumsWidget
import de.opennoodle.gallery.feature.library.spacesWidget
import de.opennoodle.gallery.feature.memories.MemoriesLaidOut
import de.opennoodle.gallery.feature.people.PersonInPlace
import de.opennoodle.gallery.feature.library.LibraryFacts
import de.opennoodle.gallery.feature.library.LibraryModel
import de.opennoodle.gallery.feature.library.LibraryPage
import de.opennoodle.gallery.feature.library.LibraryPictures
import de.opennoodle.gallery.feature.library.LibraryShelf
import de.opennoodle.gallery.feature.library.LibrarySlots
import de.opennoodle.gallery.feature.library.ShelfTitle
import de.opennoodle.gallery.feature.library.albumsShelf
import de.opennoodle.gallery.feature.library.deviceRow
import de.opennoodle.gallery.feature.library.listRows
import de.opennoodle.gallery.feature.library.spacesShelf
import de.opennoodle.gallery.feature.locked.lockedRows
import de.opennoodle.gallery.feature.memories.LoadedMemoryPictures
import de.opennoodle.gallery.feature.memories.LocalMemoryStage
import de.opennoodle.gallery.feature.memories.MemoryAction
import de.opennoodle.gallery.feature.memories.MemoryActions
import de.opennoodle.gallery.feature.memories.MemoryLane
import de.opennoodle.gallery.feature.memories.MemoryPlayer
import de.opennoodle.gallery.feature.memories.MemoryRow
import de.opennoodle.gallery.feature.memories.MemoryStage
import de.opennoodle.gallery.feature.memories.Offer
import de.opennoodle.gallery.feature.memories.TimelineVisit
import de.opennoodle.gallery.feature.people.LoadedFaces
import de.opennoodle.gallery.feature.people.PeopleModel
import de.opennoodle.gallery.feature.people.PeopleShelf
import de.opennoodle.gallery.feature.photos.PhotosHooks
import de.opennoodle.gallery.feature.photos.PhotosModel
import de.opennoodle.gallery.feature.photos.PhotosPictures
import de.opennoodle.gallery.feature.photos.PhotosTab
import de.opennoodle.gallery.feature.search.LocalSearchCovers
import de.opennoodle.gallery.feature.search.LocalSearchFaces
import de.opennoodle.gallery.feature.search.PageSearch
import de.opennoodle.gallery.feature.search.PageSearchChrome
import de.opennoodle.gallery.feature.search.PageSearchCount
import de.opennoodle.gallery.feature.search.SearchModel
import de.opennoodle.gallery.feature.search.SearchSession
import de.opennoodle.gallery.feature.sharing.sharingRows
import de.opennoodle.gallery.feature.shell.AccountMark
import de.opennoodle.gallery.feature.shell.Connection
import de.opennoodle.gallery.feature.shell.Shell
import de.opennoodle.gallery.feature.shell.ShellActions
import de.opennoodle.gallery.feature.shell.ShellContent
import de.opennoodle.gallery.feature.shell.ShellState
import de.opennoodle.gallery.feature.shell.skeletonPage
import de.opennoodle.gallery.feature.viewer.ClipSources
import de.opennoodle.gallery.feature.viewer.PhotoDetails
import de.opennoodle.gallery.feature.viewer.SlideshowOverlay
import de.opennoodle.gallery.feature.viewer.ViewerOverlay
import de.opennoodle.gallery.feature.viewer.ViewerPicture
import de.opennoodle.gallery.feature.viewer.ViewerStage
import de.opennoodle.gallery.ui.design.components.FacePicture
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.shell.TabPage
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.design.theme.ThemeMode
import de.opennoodle.gallery.ui.design.theme.ThemeSettings
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.ProvideMotionPolicy
import de.opennoodle.gallery.ui.timeline.FrameHooks
import de.opennoodle.gallery.ui.timeline.Levels
import de.opennoodle.gallery.ui.timeline.LocalFrameHooks
import de.opennoodle.gallery.ui.timeline.LocalGridPlace
import de.opennoodle.gallery.ui.timeline.TimelineView
import de.opennoodle.gallery.ui.timeline.overview.OverviewState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

/**
 * The app as it is signed in, with the made-up library in place of its core (`AppCore`), for every scene of the harness: the shell, its
 * Photos tab and the other tabs of the bar, the search, and over them the memory player, the viewer with its details, the editor and
 * the slideshow, each the app's own and put together as `AppContent.SignedIn` and `Registry` put them. The server is a current Gallery
 * server that answers at once; every picture comes through the app's pipeline.
 */
class BenchApp(private val activity: ComponentActivity, val core: FakeCore, val images: Images, private val hooks: FrameHooks, val search: SearchServer) {
  /** The core's own work, off the main thread. */
  private val work = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  /** What the app's screens remember while they are there. */
  private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  val settings = object : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) = state.update(edit)
  }

  /** The Photos tab's list, as the database hands it to the app; a sync writes the next one here. */
  val photosList = MutableStateFlow<TimelineState>(TimelineState.Ready(core.first))

  /** Worked out once and off the main thread, as the database's indexes have them: what is measured is the page, not this stand-in. */
  private val parts = ConcurrentHashMap<TimelineScope, Deferred<IndexSnapshot>>()

  private val port = object : TimelinePort {
    override fun open(scope: TimelineScope): TimelineSource = if (scope is TimelineScope.Main) Main(scope) else Listed(scope, parts.getOrPut(scope) { work.async { part(scope) } })
    override suspend fun rowOf(asset: RemoteId): RowKey? = null
  }

  private inner class Main(override val scope: TimelineScope) : TimelineSource {
    override val capabilities = setOf(TimelineCapability.Days, TimelineCapability.DevicePhotos)
    override val state: StateFlow<TimelineState> = photosList
    override val changes: Flow<RowChange> = emptyFlow()
    override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> = core.details(rows.toList())
    override fun marks(rows: List<RowKey>): Flow<List<TileMarks>> = flowOf(core.marks(rows))
    override fun refresh() = Unit
  }

  /** Library's lists: a filter over all of the photos, as the database's would be. */
  private inner class Listed(override val scope: TimelineScope, snapshot: Deferred<IndexSnapshot>) : TimelineSource {
    override val capabilities = setOf(TimelineCapability.Days)
    override val state = MutableStateFlow<TimelineState>(TimelineState.Loading).also { state -> work.launch { state.value = TimelineState.Ready(snapshot.await()) } }
    override val changes: Flow<RowChange> = emptyFlow()
    override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> = core.details(rows.toList())
    override fun refresh() = Unit
  }

  private fun part(scope: TimelineScope): IndexSnapshot {
    val all = core.first
    val keep: (Int) -> Boolean = when (scope) {
      TimelineScope.Favorites -> { i -> all.flags[i] and TileFlags.FAVORITE != 0 }
      TimelineScope.Videos -> { i -> all.flags[i] and TileFlags.VIDEO != 0 }
      TimelineScope.Archive -> { i -> i % 97 == 0 }
      TimelineScope.Trash -> { i -> i % 401 == 0 }
      is TimelineScope.DeviceAlbum -> { i -> i % 13 == 0 }
      else -> { i -> i % 7 == 0 }
    }
    val positions = (0 until all.size).filter(keep)
    val days = IntArray(positions.size) { all.days[positions[it]] }
    val starts = positions.indices.filter { it == 0 || days[it] != days[it - 1] }.toIntArray()
    return IndexSnapshot(
      1, positions.size, null, LongArray(positions.size) { all.keyLow(positions[it]) }, days, IntArray(positions.size) { all.colors[positions[it]] },
      IntArray(positions.size) { all.flags[positions[it]] }, starts,
    )
  }

  private val link = flowOf(ServerLink("https://photos.example.org", ServerState.Reachable))
  private val online = MutableStateFlow(true)
  /** A sync that finished: what the app's tabs show once it has. */
  private val status = flowOf(SyncStatus(completedAt = 1))
  /** Everything a current Gallery server offers. */
  val capabilities = Capabilities(Capability.entries.toSet(), loaded = true)
  private val collectionContext = settings.state.map { CollectionContext(VIEWER, capabilities, Policy(readOnly = it.readOnly), true) }
  private val actionContext = settings.state.map { ActionContext(VIEWER, capabilities, Policy(readOnly = it.readOnly), isOnline = true) }

  val pages = PageTimelines(port, work)
  val photos = PhotosModel(work, pages.of(PHOTOS), settings, status, link)
  val pictures = PhotosPictures.of(images, photos::details)
  val collections = BenchCollections(core)
  private val faces = LoadedFaces(images.loader)

  val editor = EditorStage(main, Editing())
  private val metrics = activity.resources.displayMetrics
  val viewer = ViewerStage(
    main, pages.viewing(),
    { photo, purpose, side -> images.loader.load(ImageRequest(ImageSubject.Photo.of(photo), purpose, side)).let { ViewerPicture(it.picture, it.isExact) } },
    ClipSources.None, BenchViewerActions { editor }, online, settings.state.map { it.viewer }.stateIn(main, SharingStarted.Eagerly, ViewerSettings()),
    { min(metrics.widthPixels, metrics.heightPixels) }, changeSettings = { edit -> settings.change { it.copy(viewer = edit(it.viewer)) } }, extras = Depths,
  )
  private val details = BenchDetails(images, faces)
  val memories = MemoryStage(main, collections.memories, LoadedMemoryPictures(images.loader), de.opennoodle.gallery.feature.memories.ClipSources.None, Remembered, online)

  private val albumsModel = AlbumsModel(work, collections, settings, collectionContext, status) {}
  private val spacesModel = SpacesModel(work, collections, settings, collectionContext, status) {}
  private val listSearch = ListSearch()
  private val collectionPictures = object : CollectionPictures {
    override suspend fun photo(asset: RemoteId, side: Int) = images.cover(asset, side)
    override suspend fun avatar(user: RemoteId, version: Long) = null
  }

  private val deviceAlbums = listOf("Camera", "Screenshots", "WhatsApp", "Downloads").mapIndexed { i, name ->
    DeviceAlbum(DeviceAlbumId("v", if (i == 0) "cam" else name), name, i == 0, 2_000 / (i + 1), null, null, AlbumSelection.None, true)
  }
  private val library = LibraryModel(work, port, settings, flowOf(LibraryFacts(capabilities, true, 30)), flowOf(deviceAlbums), collections.partners)
  private val libraryPictures = LibraryPictures.of(images.loader)
  private val cleanup = MutableStateFlow<CleanupHub?>(
    CleanupHub(
      main, BenchCleanupServer(), MarksStore({ activity.noBackupFilesDir.resolve("bench-cleanup") }), VIEWER, { ServerKind.Gallery },
      { Capability.Trash in capabilities },
    ),
  )
  private val people = PeopleModel(work, collections, settings, collectionContext, fixed = PeopleQuery())

  /** Library's rows in the order of `Registry.library`. */
  private val rows = listOf(
    listRows(library, PhotoList.RecentlyTaken, PhotoList.Archive),
    lockedRows(flowOf(capabilities)),
    listRows(library, PhotoList.Trash),
    sharingRows(collections.partners, SharingFromPipeline(images)),
    folderRows(),
    deviceRow(library),
    cleanupRows(cleanup) { monthDayOf(LocalDate.now()) },
  )

  /**
   * Library's shelves as `Registry.librarySlots` has them. Places is left out: its map needs MapLibre's engine and a style server,
   * which only the app's core has.
   */
  private val slots = LibrarySlots(
    albums = albumsShelf(collections.albums, libraryPictures),
    spaces = spacesShelf(collections.spaces, libraryPictures),
    people = LibraryShelf { scope ->
      LaunchedEffect(scope) { scope.taps.collect { people.retry() } }
      PeopleShelf(people, faces, { scope.open(Route.Person(it.id, it.space)) }, { scope.open(Route.People) }, face = if (scope.isWide) 96.dp else 76.dp)
    },
    memories = LibraryShelf { scope ->
      val stage = LocalMemoryStage.current ?: return@LibraryShelf
      val isOn by collections.memories.isOn.collectAsStateWithLifecycle(false)
      val lane by collections.memories.lane.collectAsStateWithLifecycle(null)
      if (!isOn) return@LibraryShelf
      LaunchedEffect(scope) { scope.taps.collect { collections.memories.again() } }
      ShelfTitle(tr(S.memories), Modifier.testTag("memories-shelf"), tr(S.all)) { scope.open(Route.Memories) }
      MemoryRow(lane.orEmpty(), stage)
    },
    rows = rows,
    views = sizedViews(),
  )

  /** The sections at the sizes besides their shelves', as `collectionsViews` draws them; Places is left out as above. */
  private fun sizedViews(): CollectionsViews = CollectionsViews().apply {
    for (size in listOf(WidgetSize.Small, WidgetSize.Large, WidgetSize.ExtraLarge)) {
      register(CollectionsSection.Albums, size, albumsWidget(collections.albums, libraryPictures, size))
      register(CollectionsSection.Spaces, size, spacesWidget(collections.spaces, libraryPictures, size))
      register(CollectionsSection.People, size) { scope ->
        val state by people.state.collectAsStateWithLifecycle()
        val shape = WidgetShapes.people(size)
        val shown = state.list.people.take(shape.columns * shape.rows)
        val all = { scope.open(Route.People) }
        SectionFrame(tr(S.people), "people-widget", all, heading = { PlainHeading(tr(S.people), "people-all", all) }) {
          FittedRows(shown.size, shape) { i, place -> PersonInPlace(shown[i], faces, state.rules.isOnline, { scope.open(Route.Person(it.id, it.space)) }, place) }
        }
      }
      register(CollectionsSection.Memories, size) { scope ->
        val stage = LocalMemoryStage.current ?: return@register
        val isOn by collections.memories.isOn.collectAsStateWithLifecycle(false)
        val lane by collections.memories.lane.collectAsStateWithLifecycle(null)
        if (!isOn) return@register
        val shape = WidgetShapes.memories(size)
        SectionFrame(tr(S.memories), "memories-widget", { scope.open(Route.Memories) }) {
          MemoriesLaidOut(lane.orEmpty().take(shape.columns * shape.rows), stage) { count, card -> FittedRows(count, shape, WidgetShapes.MEMORY_GAP, item = card) }
        }
      }
    }
  }

  /**
   * `--es sizes albums:large,people:xlarge,pin-videos:medium`: the Collections page with those sections at those sizes, and those lists
   * pinned and placed on the page at theirs, as its edit mode would make it.
   */
  fun sized(spec: String) {
    val pairs = spec.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { it.substringBefore(':') to it.substringAfter(':') }
    val pins = pairs.mapNotNull { (name, _) -> name.removePrefix("pin-").takeIf { name.startsWith("pin-") } }
      .mapNotNull { list -> PhotoList.entries.firstOrNull { it.name.equals(list, ignoreCase = true) } }
    for (list in pins) library.pin(Route.Photos(list))
    val c = library.layoutContext()
    var layout = library.layout.value
    var at = 1
    for ((name, wire) in pairs) {
      if (name.startsWith("pin-")) {
        val list = PhotoList.entries.firstOrNull { it.name.equals(name.removePrefix("pin-"), ignoreCase = true) } ?: continue
        val size = WidgetSize.entries.firstOrNull { it.wire == wire } ?: continue
        val text = de.opennoodle.gallery.feature.library.Pins.write(listOf(Route.Photos(list))).single()
        layout = layout.place(text, at++, c, size)
        continue
      }
      val section = CollectionsSection.of(name) ?: continue
      val size = WidgetSize.entries.firstOrNull { it.wire == wire } ?: continue
      val id = CollectionsWidgetId.Section(section)
      // Albums and Spaces follow the bar until touched: hidden and brought back, as edit mode would, after the Pinned row.
      if (section.followsBar && !layout.isShown(c)(id)) layout = layout.hide(id, c).restore(id, c).let { it.move(id, 1, c) }
      layout = layout.resize(id, size, c)
    }
    library.setLayout(layout)
  }

  var navigation by mutableStateOf(Navigation())
  /** A new one makes the Photos tab anew, as at the start of the app. */
  var photosGeneration by mutableStateOf(0)
  /** A new one makes the Library anew, as at its first opening. */
  var libraryGeneration by mutableStateOf(0)
  /** The next search opens with its Filters page in edit mode, as a long press on a quick filter opens it. */
  var filtersAtStart by mutableStateOf(false)
  /** The search shown, as the app's `rememberSearchSession` has it while one is open. */
  var session: SearchSession? = null
    private set
  private val warmUp = SearchWarmUp(search)

  /** The Photos tab's host while it is there: what the shell says of it, and Years and Months through it. */
  var photosHost: TabHost? = null
    private set

  val overview: OverviewState? get() = photosHost?.grouping as? OverviewState

  private var photoPlaces: () -> PhotoPlaces? = { null }
  private val photosHooks = PhotosHooks(
    open = { row, _ -> viewer.open(TimelineScope.Main(photos.state.value.view), row, { photoPlaces() }) },
    preload = { row -> viewer.preload(TimelineScope.Main(photos.state.value.view), row) },
    lane = {
      // The memory lane hides while the Photos tab is searched.
      val searched by pages.searched.collectAsState()
      if (PHOTOS !in searched) LocalMemoryStage.current?.let { MemoryLane(collections.memories, it) }
    },
    places = { photoPlaces = it },
    actions = { selection, host -> Actions(selection, host) },
  )

  /** A selection's bar and sheet, as the app's `PhotoActions` draws them, with what every slice offers there. */
  @Composable
  private fun androidx.compose.foundation.layout.BoxScope.Actions(selection: Selection, host: TabHost) {
    val scope = rememberCoroutineScope()
    val actions = remember(selection) { SelectionActions(scope, selection, Surface.Photos(), actionContext, ActionPorts(Changes, Transfers, photos::details)) }
    SelectionActionsLayer(actions, host.room.bottom)
  }

  lateinit var view: ComposeView
    private set

  fun open(): View {
    view = ComposeView(activity).apply { setContent { App() } }
    return view
  }

  fun close() {
    view.disposeComposition()
    pictures.close()
    work.cancel()
    main.cancel()
  }

  /** The Photos tab's grid, while it is there. */
  fun grid(): TimelineView? = shownGrid?.takeIf { it.isAttachedToWindow } ?: find(view).also { shownGrid = it }

  /** Found once while it stays: the scrubber's finger asks for it every frame. */
  private var shownGrid: TimelineView? = null

  private fun find(at: View): TimelineView? = when (at) {
    is TimelineView -> at
    is ViewGroup -> (0 until at.childCount).firstNotNullOfOrNull { find(at.getChildAt(it)) }
    else -> null
  }

  /** The tab as the app starts it: All, the first list from its top, at the density of the settings, nothing selected, nothing open. */
  fun reset() {
    viewer.close()
    photos.selection.value?.clear()
    overview?.takeIf { it.current != Grouping.All }?.choose(Grouping.All)
    core.reset()
    photosList.value = TimelineState.Ready(core.first)
    photos.change { it.copy(density = null) }
    grid()?.let {
      it.snapTo(Levels.of(photos.grid.value.tilesPerRow))
      it.jumpTo(0)
    }
  }

  /** A button of the viewer's top bar, where it is drawn; worked out beside the menu at the top end while its chrome is hidden. */
  fun viewerButton(tag: String): Point = tagged(view, tag) ?: run {
    val density = metrics.density
    val insets = view.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.systemBars())
    Point(view.width - (insets?.right ?: 0) - (8 + 48 + 24) * density, (insets?.top ?: 0) + (8 + 24) * density)
  }

  /** The Photos tab's place in the bar, or another tab's. */
  fun tab(tab: Tab): Point? = tagged(view, "tab:${tab.name}")

  /** The navigation with a search open on the Photos tab, as the dock's Search makes it (the app's `startSearch`). */
  fun startSearch(now: Navigation, policy: Policy): Navigation =
    PageSearch.start(now, policy, photos.state.value.view, USER) { SearchSession.anchorOf(pages, it) }

  @Composable
  private fun App() {
    val rtl = activity.intent.getBooleanExtra("rtl", false)
    // --ez light true: light whatever the system's (contact sheets).
    val light = activity.intent.getBooleanExtra("light", false)
    ProvideStrings(rememberStringsLoader()) {
      ProvideMotionPolicy {
        CompositionLocalProvider(
          LocalHaptics provides Haptics(LocalView.current), LocalFrameHooks provides hooks,
          LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
        ) {
          GalleryTheme(if (light) ThemeSettings(ThemeMode.Light) else ThemeSettings()) { SignedIn() }
        }
      }
    }
  }

  @Composable
  private fun SignedIn() {
    val app by settings.state.collectAsStateWithLifecycle()
    // As the app's `rememberSearchSession`: the session follows the navigation, keeps what is asked in it, and types with the actions
    // and the albums and spaces of the account.
    val coroutines = rememberCoroutineScope()
    val search = remember {
      SearchSession(
        coroutines, pages,
        open = { scope, state, warmed, inside -> SearchModel(scope, this.search, inside, state, settings, USER, online, warmed = warmed) },
        warmed = warmUp::warmed,
        save = { state -> navigation = navigation.searched { at -> at.copy(state = state) } },
        typing = TypingModel(coroutines).apply {
          actions = TypingAction.standard
          lists = flowOf(SearchStage.LISTS)
        },
      )
    }
    DisposableEffect(search) {
      session = search
      onDispose {
        search.follow(null)
        session = null
      }
    }
    LaunchedEffect(search, navigation.search) { search.follow(navigation.search) }
    val covering = remember { Covering() }
    val faces = remember { { face: PersonFace, side: Int -> RemoteId.parse(face.id)?.let { picture("face:${face.id}:$side", it, side) } } }
    val covers = remember { { cover: String, side: Int -> RemoteId.parse(cover)?.let { picture("cover:$cover:$side", it, side) } } }
    val content = remember(search) {
      val tabs = Tab.entries.map { tab ->
        when (tab) {
          Tab.Photos -> TabPage(tab) { host ->
            SideEffect { photosHost = host }
            // As the app's Photos tab: the Library's options read ahead when it first shows, and its grid known to the pages (`AsPage`).
            LaunchedEffect(Unit) { work.launch { warmUp.warm(SearchScope.Photos(photos.state.value.view)) } }
            val place = remember { { grid: GridPlace -> pages.attach(PHOTOS, grid) } }
            CompositionLocalProvider(LocalGridPlace provides place) { key(photosGeneration) { PhotosTab(host, photos, pictures, hooks = photosHooks) } }
          }
          Tab.Albums -> TabPage(tab) { AlbumsTab(it, albumsModel, collectionPictures, search = listSearch) }
          Tab.Spaces -> TabPage(tab) { SpacesTab(it, spacesModel, collectionPictures, search = listSearch) }
          Tab.Library -> TabPage(tab) { host -> key(libraryGeneration) { LibraryPage(host, library, libraryPictures, slots) } }
          // Not in the bar the app starts with.
          else -> skeletonPage(tab)
        }
      }
      val searchPage = de.opennoodle.gallery.feature.shell.SearchPage(
        start = ::startSearch,
        chrome = { close ->
          CompositionLocalProvider(LocalSearchFaces provides faces, LocalSearchCovers provides covers) {
            PageSearchChrome(search, close, filtersOpened = filtersAtStart, filtersEditing = filtersAtStart)
          }
        },
        count = { grouping -> PageSearchCount(search, pages, grouping) },
      )
      ShellContent(
        tabs, searchPage,
        over = { host ->
          MemoryPlayer(memories) { host.covers = covering.memory(it) }
          // Above a memory, whose photos it may show.
          ViewerOverlay(viewer, { host.covers = covering.viewer(it) }, details = { PhotoDetails(it, details) })
          // Above the viewer, which stays open beneath it.
          EditorOverlay(editor, { host.covers = covering.editor(it) })
          SlideshowOverlay(viewer, { host.covers = covering.show(it) })
        },
      ) { _, _ -> }
    }
    val actions = remember {
      object : ShellActions {
        override fun navigate(change: (Navigation) -> Navigation) {
          navigation = change(navigation)
        }
        override fun openAccount() = Unit
        override fun toggleReadOnly() = Unit
      }
    }
    val hub by cleanup.collectAsStateWithLifecycle()
    val hasCleanup = hub?.support?.collectAsStateWithLifecycle()?.value is Support.Supported
    CompositionLocalProvider(LocalMemoryStage provides memories) {
      Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        Shell(
          ShellState(
            navigation, capabilities, Policy(readOnly = app.readOnly), Connection.Fine, false, AccountMark("Bench", "pink", null, null, false),
            bar = Bar.parse(app.bar), barWide = Bar.parse(app.barWide), hasCleanup = hasCleanup,
          ),
          content, actions,
        )
      }
    }
  }

  /** A photo of the made-up library, through the app's own pipeline, for a face or a cover; the server's crops are photos too. */
  private fun picture(key: String, id: RemoteId, side: Int) = FacePicture(key, { null }) { images.cover(id, side) }

  /** Whether the memory player or the viewer hides everything beneath them (the app's `Covering`). */
  private class Covering {
    private var byMemory = false
    private var byViewer = false
    private var byEditor = false
    private var byShow = false
    private val any get() = byMemory || byViewer || byEditor || byShow

    fun memory(on: Boolean): Boolean {
      byMemory = on
      return any
    }

    fun viewer(on: Boolean): Boolean {
      byViewer = on
      return any
    }

    fun editor(on: Boolean): Boolean {
      byEditor = on
      return any
    }

    fun show(on: Boolean): Boolean {
      byShow = on
      return any
    }
  }

  /** The editor's server: it answers at once and keeps nothing. The photo is the server's preview, decoded as the app decodes it. */
  private inner class Editing : EditorPorts {
    override val online = this@BenchApp.online
    override fun session(photo: RemoteId, tools: EditTools, kept: EditSession.Kept?, scope: CoroutineScope) = EditSession(photo, tools, EditServer, emptyFlow(), scope, kept)
    override suspend fun picture(photo: RemoteId, longest: Int): Bitmap = editorPicture(PREVIEWS.jpeg(photo.low), longest)
    override fun clip(photo: RemoteId): EditorClip? = null
    override fun saved(photo: RemoteId) = Unit
  }

  private object EditServer : EditCalls {
    override suspend fun photo(id: RemoteId) = EditedPhoto(PhotoSize(4032, 3024), false, null)
    override suspend fun edits(id: RemoteId) = emptyList<EditAction>()
    override suspend fun saveEdits(id: RemoteId, actions: List<EditAction>) = Unit
    override suspend fun adjust(id: RemoteId) = Adjust.Neutral
    override suspend fun saveAdjust(id: RemoteId, adjust: Adjust) = Unit
    override suspend fun trim(id: RemoteId): Trim? = null
    override suspend fun saveTrim(id: RemoteId, trim: Trim) = Unit
  }

  /** What a memory's buttons do: done at once, changing nothing. */
  private object Remembered : MemoryActions {
    override fun offered(photo: AssetDetails) = MemoryAction.entries.associateWith { Offer.Enabled }
    override suspend fun favorite(photo: AssetDetails, on: Boolean) = null
    override suspend fun share(photo: AssetDetails) = false
    override suspend fun toTimeline(photo: AssetDetails): TimelineVisit? = null
  }

  /** What a selection's actions change: done at once, changing nothing. */
  private object Changes : AssetMutationsPort {
    override fun start(mutation: Mutation): Deferred<MutationResult> = CompletableDeferred(MutationResult(emptyList()))
    override suspend fun setProfilePicture(png: ByteArray) = null
  }

  private object Transfers : ActionTransfers {
    override suspend fun share(photos: List<AssetDetails>, quality: de.opennoodle.gallery.core.api.ShareQuality, onProgress: (Float?) -> Unit) = Shared(photos.size)
    override fun download(photos: List<AssetDetails>): Deferred<Downloaded> = CompletableDeferred(Downloaded(photos.size))
    override suspend fun upload(files: List<de.opennoodle.gallery.core.model.DeviceKey>) = files.size
  }

  companion object {
    const val USER = "bench"
    val PHOTOS = Page.rootOf(Tab.Photos)
    /** The server's previews, made once for the whole run. */
    val PREVIEWS by lazy { Previews() }
  }
}

/** Partners' and links' pictures, through the app's pipeline. */
private class SharingFromPipeline(private val images: Images) : de.opennoodle.gallery.feature.sharing.SharingPictures {
  override suspend fun photo(asset: RemoteId, side: Int) = images.cover(asset, side)
  override suspend fun avatar(user: RemoteId, version: Long) = null
}
