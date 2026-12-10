package de.opennoodle.gallery.bench.host

import android.annotation.SuppressLint
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.bench.probe.Kind
import de.opennoodle.gallery.bench.probe.Point
import de.opennoodle.gallery.bench.probe.ScenesBuilder
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.GridPlace
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.PageTimelines
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.TileMarks
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Page
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.rest.search.CameraMakeOption
import de.opennoodle.gallery.core.rest.search.CameraModelOption
import de.opennoodle.gallery.core.rest.search.CityOption
import de.opennoodle.gallery.core.rest.search.CountryOption
import de.opennoodle.gallery.core.rest.search.MediaTypeOption
import de.opennoodle.gallery.core.rest.search.MonthCount
import de.opennoodle.gallery.core.rest.search.OptionsPart
import de.opennoodle.gallery.core.rest.search.PersonFace
import de.opennoodle.gallery.core.rest.search.PersonOption
import de.opennoodle.gallery.core.rest.search.PlacePick
import de.opennoodle.gallery.core.rest.search.RatingOption
import de.opennoodle.gallery.core.rest.search.SearchAvailability
import de.opennoodle.gallery.core.rest.search.SearchBucket
import de.opennoodle.gallery.core.rest.search.SearchCapabilities
import de.opennoodle.gallery.core.rest.search.SearchDimension
import de.opennoodle.gallery.core.rest.search.SearchHit
import de.opennoodle.gallery.core.rest.search.SearchKind
import de.opennoodle.gallery.core.rest.search.SearchOrder
import de.opennoodle.gallery.core.rest.search.SearchPage
import de.opennoodle.gallery.core.rest.search.SearchParams
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchScopeEntry
import de.opennoodle.gallery.core.rest.search.SearchServer
import de.opennoodle.gallery.core.rest.search.SearchWarmUp
import de.opennoodle.gallery.core.rest.search.TagOption
import de.opennoodle.gallery.core.rest.search.TypingAction
import de.opennoodle.gallery.core.rest.search.TypingModel
import de.opennoodle.gallery.core.rest.search.standard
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
import de.opennoodle.gallery.feature.shell.AccountMark
import de.opennoodle.gallery.feature.shell.Connection
import de.opennoodle.gallery.feature.shell.Shell
import de.opennoodle.gallery.feature.shell.ShellActions
import de.opennoodle.gallery.feature.shell.ShellContent
import de.opennoodle.gallery.feature.shell.ShellState
import de.opennoodle.gallery.feature.shell.skeletonPage
import de.opennoodle.gallery.ui.design.components.FacePicture
import de.opennoodle.gallery.ui.design.shell.TabPage
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.timeline.LocalGridPlace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import de.opennoodle.gallery.feature.shell.SearchPage as ShellSearch

/**
 * Search as the app draws it, in place of the grid while its scenes run (slice 21b): the shell with the real Photos tab over the made-up
 * index of 200,000, the search opened on it as the dock's Search opens it, its answers shown in that tab's own grid in place of its
 * photos, and over them the search's own chrome, the one the app's shell draws. The server answers in a few milliseconds with a library
 * of 20,000 photos; every picture comes through the app's own pipeline.
 */
class SearchStage(private val activity: ComponentActivity, private val stage: FrameLayout, private val grid: View, private val core: FakeCore, private val images: Images) {
  private var view: ComposeView? = null
  /** What the app's core does in the background: the pages' timelines, the Photos tab's model, the warm-up. */
  private var work: CoroutineScope? = null
  private var pages: PageTimelines? = null
  private var photos: PhotosModel? = null
  /** Made with the shell and closed when it goes: what it holds is pictures the GPU has copies of. */
  private var pictures: PhotosPictures? = null
  private var session: SearchSession? = null
  private var navigation by mutableStateOf(Navigation())
  /** The next search opens with its Filters page in edit mode, as a long press on a quick filter opens it. */
  private var filtersAtStart = false
  private val server = Server()
  /** Read ahead once, as the app does when the Photos tab first shows: the first search of the Library opens with its options. */
  private val warmUp = SearchWarmUp(server)

  private object Settings : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) = state.update(edit)
  }

  /** As many photos as the filters leave: fewer for each one. */
  private class Server : SearchServer {
    private fun size(p: SearchParams): Int = listOfNotNull(p.country, p.city, p.make, p.minRating, p.tagIds, p.personIds, p.takenAfter).fold(20_000) { n, _ -> n / 6 } +
      if (p.query != null) 400 else 0

    override suspend fun capabilities() = SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true, smartSearch = true, ocr = true)

    override suspend fun options(params: SearchParams, dimensions: Set<SearchDimension>): OptionsPart {
      delay(12)
      val n = size(params)
      val all = SearchAvailability(true, true, true, true, true, true, true, true, true, true, true)
      return when (dimensions.singleOrNull()) {
        null -> OptionsPart(availability = all)
        SearchDimension.Total -> OptionsPart(total = n)
        SearchDimension.Time -> OptionsPart(months = (0 until 120).map { MonthCount(2026 - it / 12, 12 - it % 12, n / 120 + it % 7) })
        SearchDimension.People -> OptionsPart(people = NAMES.mapIndexed { i, name -> PersonOption("person:${UUID(9, i.toLong())}", name, n / (i + 2), profileId = "${UUID(9, i.toLong())}", profileType = "user-person") })
        SearchDimension.Tags -> OptionsPart(tags = TAGS.mapIndexed { i, tag -> TagOption("${UUID(8, i.toLong())}", tag, n / (i + 3)) })
        SearchDimension.Places -> OptionsPart(countries = COUNTRIES.mapIndexed { i, c -> CountryOption(c, n / (i + 2), CITIES.map { city -> CityOption("$city $i", n / (i + 9)) }) })
        SearchDimension.Cameras -> OptionsPart(cameras = MAKES.mapIndexed { i, m -> CameraMakeOption(m, n / (i + 2), listOf(CameraModelOption("$m One", n / (i + 4)), CameraModelOption("$m Two", n / (i + 5)))) })
        SearchDimension.Ratings -> OptionsPart(ratings = (1..5).map { RatingOption(it, n / (it + 3)) })
        SearchDimension.MediaTypes -> OptionsPart(mediaTypes = listOf(MediaTypeOption(SearchKind.Image, n * 9 / 10), MediaTypeOption(SearchKind.Video, n / 10)))
      }
    }

    override suspend fun fallbackOptions(params: SearchParams) = OptionsPart()
    override suspend fun fallbackCities(params: SearchParams, country: String) = emptyList<CityOption>()

    override suspend fun timeBuckets(params: SearchParams, order: SearchOrder, byUpload: Boolean): List<SearchBucket> {
      delay(25)
      val n = size(params)
      return (0 until 120).map { SearchBucket("%04d-%02d-01".format(2026 - it / 12, 12 - it % 12), n / 120) }
    }

    override suspend fun timeBucket(params: SearchParams, month: String, order: SearchOrder, byUpload: Boolean): List<SearchHit> {
      delay(30)
      val n = size(params) / 120
      val base = month.take(4).toLong() * 100 + month.substring(5, 7).toLong()
      return List(n) { i -> hit(base * 10_000 + i, month) }
    }

    override suspend fun smart(params: SearchParams, page: Int, order: SearchOrder, size: Int): SearchPage {
      delay(60)
      return SearchPage(List(size) { i -> hit(page * 1_000L + i, "2025-06-01") }, if (page < 4) page + 1 else null)
    }

    override suspend fun metadata(params: SearchParams, page: Int, order: SearchOrder, size: Int) = smart(params, page, order, size)
    override suspend fun statistics(params: SearchParams): Int? = null

    private fun hit(n: Long, month: String) = SearchHit(
      "${UUID(0x5EA4L shl 8 or 1, n)}", null, n % 23 == 0L, java.time.LocalDate.parse(month).plusDays(n % 27).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli(),
      n % 11 == 0L, null, null, null, "timeline", 1f,
    )
  }

  /** The Photos tab's own photos: the made-up index, as the database hands the app its timeline. */
  private val port = object : TimelinePort {
    override fun open(scope: TimelineScope): TimelineSource? = if (scope is TimelineScope.Main) Main(scope) else null
    override suspend fun rowOf(asset: RemoteId): RowKey? = null
  }

  private inner class Main(override val scope: TimelineScope) : TimelineSource {
    override val capabilities = setOf(TimelineCapability.Days, TimelineCapability.DevicePhotos)
    override val state = MutableStateFlow<TimelineState>(TimelineState.Ready(core.first))
    override val changes: Flow<RowChange> = emptyFlow()
    override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> = core.details(rows.toList())
    override fun marks(rows: List<RowKey>): Flow<List<TileMarks>> = flowOf(core.marks(rows))
    override fun refresh() = Unit
  }

  /** The shell with the Photos tab, as the app shows it before a search is opened. Its grid stays hidden meanwhile. */
  private fun open() {
    grid.visibility = View.GONE
    val work = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { this.work = it }
    val pages = PageTimelines(port, work).also { this.pages = it }
    val photos = PhotosModel(work, pages.of(PHOTOS), Settings, flowOf(null), flowOf(ServerLink("https://photos.example.org", ServerState.Reachable))).also { this.photos = it }
    pictures = PhotosPictures.of(images, photos::details)
    view = ComposeView(activity).also {
      stage.addView(it)
      it.setContent { Content() }
    }
  }

  private fun close() {
    view?.let {
      stage.removeView(it)
      it.disposeComposition()
    }
    view = null
    pictures?.close()
    pictures = null
    work?.cancel()
    work = null
    pages = null
    photos = null
    grid.visibility = View.VISIBLE
  }

  /** The navigation with a search open on the Photos tab, as the dock's Search makes it (the app's `startSearch`). */
  private fun start(now: Navigation, policy: Policy): Navigation {
    val pages = pages ?: return now
    return PageSearch.start(now, policy, photos?.state?.value?.view ?: LibraryView.Both, USER) { SearchSession.anchorOf(pages, it) }
  }

  /** Opens a search, as the dock's Search does. */
  fun show() {
    navigation = start(navigation, Policy())
  }

  /** Ends it, as its ✕ does. */
  fun hide() {
    navigation = navigation.endSearch()
  }

  /** A text field and nothing else, at the place of search's. */
  private fun showPlainField() {
    grid.visibility = View.GONE
    view = ComposeView(activity).also {
      stage.addView(it)
      it.setContent {
        GalleryTheme {
          var text by remember { mutableStateOf("") }
          Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            BasicTextField(text, { text = it }, Modifier.fillMaxWidth().padding(top = 40.dp).testTag("plain-field"))
          }
        }
      }
    }
  }

  private fun hidePlainField() {
    view?.let {
      stage.removeView(it)
      it.disposeComposition()
    }
    view = null
    grid.visibility = View.VISIBLE
  }

  /** A filter of the next kind, as a sheet would set it. */
  fun ask(round: Int) {
    session?.model?.value?.update {
      when (round % 4) {
        0 -> it.place(PlacePick(COUNTRIES[round % COUNTRIES.size]))
        1 -> it.minRating(3)
        2 -> it.place(null)
        else -> it.cleared()
      }
    }
  }

  // As the harness's fingers: to the activity itself, since what comes through the window is taken for a person's.
  @SuppressLint("RestrictedApi")
  private fun key(code: Int) {
    activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
    activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
  }

  /** A photo of the made-up library, through the app's own pipeline, for a face or a cover; the server's crops are photos too. */
  private fun picture(key: String, id: RemoteId, side: Int) = FacePicture(key, { null }) {
    try {
      images.loader.load(ImageRequest(ImageSubject.Photo(AssetRef(RowKey(id.high, id.low), id), version = 0), ImagePurpose.Cell, side)).picture.asImageBitmap()
    } catch (_: ImageError) {
      null
    }
  }

  @Composable
  private fun Content() {
    val pages = pages ?: return
    val photos = photos ?: return
    val pictures = pictures ?: return
    // As the app's `rememberSearchSession`: the session follows the navigation, keeps what is asked in it, and types with the actions
    // and the albums and spaces of the account.
    val coroutines = rememberCoroutineScope()
    val search = remember {
      SearchSession(
        coroutines, pages,
        open = { scope, state, warmed, inside -> SearchModel(scope, server, inside, state, Settings, USER, MutableStateFlow(true), warmed = warmed) },
        warmed = warmUp::warmed,
        save = { state -> navigation = navigation.searched { at -> at.copy(state = state) } },
        typing = TypingModel(coroutines).apply {
          actions = TypingAction.standard
          lists = flowOf(LISTS)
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
    val actions = remember {
      object : ShellActions {
        override fun navigate(change: (Navigation) -> Navigation) {
          navigation = change(navigation)
        }
        override fun openAccount() = Unit
        override fun toggleReadOnly() = Unit
      }
    }
    val faces = remember { { face: PersonFace, side: Int -> RemoteId.parse(face.id)?.let { picture("face:${face.id}:$side", it, side) } } }
    val covers = remember { { cover: String, side: Int -> RemoteId.parse(cover)?.let { picture("cover:$cover:$side", it, side) } } }
    val content = remember(search) {
      val tabs = Tab.entries.map { tab ->
        if (tab != Tab.Photos) skeletonPage(tab) else TabPage(tab) { host ->
          // As the app's Photos tab: the Library's options read ahead when it first shows, and its grid known to the pages.
          LaunchedEffect(Unit) { work?.launch { warmUp.warm(SearchScope.Photos(photos.state.value.view)) } }
          val place = remember { { grid: GridPlace -> pages.attach(PHOTOS, grid) } }
          CompositionLocalProvider(LocalGridPlace provides place) { PhotosTab(host, photos, pictures) }
        }
      }
      val searchPage = ShellSearch(
        start = ::start,
        chrome = { close ->
          CompositionLocalProvider(LocalSearchFaces provides faces, LocalSearchCovers provides covers) {
            PageSearchChrome(search, close, filtersOpened = filtersAtStart, filtersEditing = filtersAtStart)
          }
        },
        count = { grouping -> PageSearchCount(search, pages, grouping) },
      )
      ShellContent(tabs, searchPage) { _, _ -> }
    }
    ProvideStrings(rememberStringsLoader()) {
      GalleryTheme {
        Shell(
          ShellState(navigation, Capabilities(setOf(Capability.SharedSpaces), loaded = true), Policy(), true, Connection.Fine, false, AccountMark("A", "pink", null, null, false)),
          content, actions,
        )
      }
    }
  }

  fun scenes(to: ScenesBuilder) = with(to) {
    // The field as drawn: the search's own, or the plain one of the control.
    val field = { tagged(stage, "search-field") ?: tagged(stage, "plain-field") ?: Point(stage.width * .4f, stage.height - stage.resources.displayMetrics.density * 72) }
    // What takes the keyboard away while typing: the button in the place of ✕. The photos lie under typing's panel then.
    val hideKeyboard = { tagged(stage, "search-hide-keyboard") ?: Point(stage.width * .5f, stage.height * .4f) }
    // The Photos tab in the shell, as it stands before Search is tapped.
    step {
      open()
      pause(2500)
    }
    // Opening: the entrance and the first answer, each time anew.
    scene("search open", Kind.TRANSITION) {
      repeat(3) {
        show()
        pause(1500)
        hide()
        pause(400)
      }
    }
    step {
      show()
      pause(2000)
    }
    // The keyboard coming and going, which is the system's and Compose's as much as ours.
    scene("search keyboard", Kind.TRANSITION) {
      repeat(3) {
        tap(field())
        pause(900)
        tap(hideKeyboard())
        pause(900)
      }
    }
    step {
      tap(field())
      pause(1500)
    }
    // What typing offers, a key every 150 ms, and taking it back, with the keyboard already up.
    scene("search type", Kind.TRANSITION) {
      repeat(2) {
        for (code in listOf(KeyEvent.KEYCODE_K, KeyEvent.KEYCODE_Y, KeyEvent.KEYCODE_O, KeyEvent.KEYCODE_T)) {
          key(code)
          pause(150)
        }
        repeat(4) {
          key(KeyEvent.KEYCODE_DEL)
          pause(120)
        }
      }
    }
    step {
      tap(hideKeyboard())
      pause(900)
      hide()
      close()
      showPlainField()
      pause(1500)
      tap(field())
      pause(1500)
    }
    // The control: the same keys into a field alone on the screen, with the same keyboard up.
    scene("plain field type", Kind.TRANSITION) {
      repeat(2) {
        for (code in listOf(KeyEvent.KEYCODE_K, KeyEvent.KEYCODE_Y, KeyEvent.KEYCODE_O, KeyEvent.KEYCODE_T)) {
          key(code)
          pause(150)
        }
        repeat(4) {
          key(KeyEvent.KEYCODE_DEL)
          pause(120)
        }
      }
    }
    step {
      hidePlainField()
      open()
      show()
      pause(1500)
    }
    // New questions: the photos of each answer replace the last, at the top.
    scene("search results", Kind.TRANSITION) {
      repeat(8) { round ->
        ask(round)
        pause(900)
      }
    }
    step {
      ask(1)
      pause(1500)
    }
    scene("search fling", Kind.GRID) { flings(5) }
    step {
      hide()
      // Ended before the next opens: a search opened in the same frame would be taken for the same one.
      pause(600)
      // The layout the scene starts from, each time.
      Settings.change { it.copy(search = it.search.copy(searchLayout = null)) }
      filtersAtStart = true
      show()
      pause(1500)
    }
    // Edit mode (21f): a widget held, carried down across the others and back, the gap moving and the grid reflowing under it.
    scene("filters edit drag", Kind.TRANSITION) {
      // People in the first-run layout, under the quick filters of edit mode, and a place in Places below it.
      // Where the layout draws them on this device (a tablet puts them side by side), found once, as the scene starts.
      val people = tagged(stage, "widget-people") ?: Point(dp(100f), dp(420f))
      val below = tagged(stage, "widget-places") ?: Point(dp(100f), dp(600f))
      repeat(3) {
        longPressDrag(people, below, 900)
        pause(700)
        longPressDrag(below, people, 900)
        pause(700)
      }
    }
    step {
      hide()
      filtersAtStart = false
      close()
    }
  }

  private companion object {
    const val USER = "bench"
    val PHOTOS = Page.rootOf(Tab.Photos)
    val NAMES = listOf("Anna", "Ben", "Clara", "David", "Eva", "Felix", "Greta", "Hugo", "Ida", "Jonas", "Kim", "Lena")
    val TAGS = listOf("beach", "food", "family", "Travel", "Travel/Coast", "Travel/Mountains", "work", "snow", "garden", "city")
    val COUNTRIES = listOf("Japan", "Portugal", "France", "Germany", "Spain", "Italy", "Norway", "Chile")
    val CITIES = listOf("North", "South", "East", "West")
    val MAKES = listOf("Apple", "Sony", "Fujifilm", "Canon", "Google", "Nikon", "Leica")

    /** The account's albums and spaces, as typing's `/` rows and its matches show them, with covers. */
    val LISTS = (0 until 24).map { i ->
      val name = listOf("Kyoto", "Summer", "Garden", "Family", "Coast", "Snow")[i % 6] + " ${2020 + i / 6}"
      val cover = "${RemoteId(1, 1_000L + i * 37)}"
      if (i % 4 == 3) SearchScopeEntry(SearchScope.Space("${UUID(6, i.toLong())}", name), name, 300 + i, cover, 0x4250AFL, canAdd = true)
      else SearchScopeEntry(SearchScope.Album("${UUID(7, i.toLong())}", name), name, 40 + i, cover, canAdd = i % 2 == 0)
    }
  }
}
