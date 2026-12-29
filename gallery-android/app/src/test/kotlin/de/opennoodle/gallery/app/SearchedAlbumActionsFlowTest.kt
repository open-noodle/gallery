package de.opennoodle.gallery.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.ActionContext
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumDetails
import de.opennoodle.gallery.core.api.AlbumMember
import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.CollectionUser
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.PageTimelines
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.api.Surface
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.rest.search.AddsTo
import de.opennoodle.gallery.core.rest.search.CityOption
import de.opennoodle.gallery.core.rest.search.OptionsPart
import de.opennoodle.gallery.core.rest.search.SearchActOutcome
import de.opennoodle.gallery.core.rest.search.SearchActs
import de.opennoodle.gallery.core.rest.search.SearchAvailability
import de.opennoodle.gallery.core.rest.search.SearchBucket
import de.opennoodle.gallery.core.rest.search.SearchCapabilities
import de.opennoodle.gallery.core.rest.search.SearchDimension
import de.opennoodle.gallery.core.rest.search.SearchOrder
import de.opennoodle.gallery.core.rest.search.SearchParams
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchScopeEntry
import de.opennoodle.gallery.core.rest.search.SearchServer
import de.opennoodle.gallery.core.rest.search.SearchTiming
import de.opennoodle.gallery.core.rest.search.TypingAction
import de.opennoodle.gallery.core.rest.search.TypingModel
import de.opennoodle.gallery.core.rest.search.TypingTarget
import de.opennoodle.gallery.core.rest.search.selection
import de.opennoodle.gallery.core.rest.search.standard
import de.opennoodle.gallery.feature.actions.ActionHandler
import de.opennoodle.gallery.feature.actions.ActionPorts
import de.opennoodle.gallery.feature.actions.ActionTransfers
import de.opennoodle.gallery.feature.actions.SelectionActions
import de.opennoodle.gallery.feature.actions.SelectionActionsLayer
import de.opennoodle.gallery.feature.actions.SelectionBar
import de.opennoodle.gallery.feature.actions.offeredNow
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.feature.collections.GridPage
import de.opennoodle.gallery.feature.collections.PhotoGrid
import de.opennoodle.gallery.feature.collections.albums.AlbumModel
import de.opennoodle.gallery.feature.collections.albums.AlbumPage
import de.opennoodle.gallery.feature.collections.albums.CollectionHooks
import de.opennoodle.gallery.feature.search.PageSearch
import de.opennoodle.gallery.feature.search.SearchControls
import de.opennoodle.gallery.feature.search.SearchModel
import de.opennoodle.gallery.feature.search.SearchSession
import de.opennoodle.gallery.ui.design.shell.LocalBarAboveField
import de.opennoodle.gallery.ui.design.shell.LocalSelectionSearch
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.rest.search.Filters
import de.opennoodle.gallery.core.rest.search.SearchHit
import de.opennoodle.gallery.core.rest.search.SearchState
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CompletableDeferred
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import org.robolectric.shadows.ShadowLooper

/**
 * An album's own actions while it is searched, end to end across the real seams: the real album page over
 * its model, the search shown on the page by the [SearchSession] with a server that answers for the album alone, two of its results
 * selected, and the bar the search stands above its field with the album page's own actions ([albumPageActions], as App lends them),
 * also among typing's. Remove from album goes to the mutations as the album's own bar sends it, and the results are read again.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-mdpi")
class SearchedAlbumActionsFlowTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  @After
  fun end() = work.cancel()

  private fun id(n: Long) = RemoteId(0x21b, n)

  private val me = CollectionUser(id(1), "Maria", "maria@test.local", "blue", false, 0)
  private val alps = Album(id(10), "Alps", "", 0, 0, null, false, AlbumOrder.OldestFirst, 5, null, null, me, AlbumRole.Owner, false)

  /** The album's five photos on the server. */
  private val photos = (1L..5L).map { RemoteId(0x5a, it) }

  private class Settings : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) {
      state.value = edit(state.value)
    }
  }

  /** The album's own photos, as the phone has them, the viewer's all. */
  private inner class Own : TimelinePort {
    override fun open(scope: TimelineScope): TimelineSource = object : TimelineSource {
      override val scope = scope
      override val capabilities = setOf(TimelineCapability.Days)
      override val state: StateFlow<TimelineState> =
        MutableStateFlow(TimelineState.Ready(IndexSnapshot(1, 5, null, LongArray(5) { it + 1L }, IntArray(5) { 20_000 }, IntArray(5), IntArray(5), intArrayOf(0))))
      override val changes = emptyFlow<RowChange>()
      override suspend fun details(rows: Collection<RowKey>) = rows.map { row ->
        AssetDetails(
          AssetRef(row, photos[(row.low - 1).toInt()]), me.id, AssetKind.Image, "x.jpg", 0, 0, null, null, null, false, false, null, false, false,
          AssetVisibility.Timeline, null, null, null, null, null, null, 0,
        )
      }
      override fun refresh() = Unit
    }

    override suspend fun rowOf(asset: RemoteId): RowKey? = null
  }

  /** The server: what is in the album, which a removal changes. Answers only for the album searched. */
  private inner class AlbumServer : SearchServer {
    val inAlbum = CopyOnWriteArrayList(photos)
    val monthsRead = java.util.concurrent.atomic.AtomicInteger()

    private fun of(params: SearchParams) = check(params.albumId == "${alps.id}") { "not the album's search: $params" }

    override suspend fun capabilities() = SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true, smartSearch = true)

    override suspend fun options(params: SearchParams, dimensions: Set<SearchDimension>): OptionsPart {
      of(params)
      return OptionsPart(availability = SearchAvailability(true, true, true, true, true, true, true, true, true, true, true), total = inAlbum.size)
    }

    override suspend fun fallbackOptions(params: SearchParams) = OptionsPart()
    override suspend fun fallbackCities(params: SearchParams, country: String) = emptyList<CityOption>()
    override suspend fun timeBuckets(params: SearchParams, order: SearchOrder, byUpload: Boolean): List<SearchBucket> {
      of(params)
      return listOf(SearchBucket("2024-06-01", inAlbum.size))
    }

    override suspend fun timeBucket(params: SearchParams, month: String, order: SearchOrder, byUpload: Boolean): List<SearchHit> {
      of(params)
      monthsRead.incrementAndGet()
      val noon = LocalDate.of(2024, 6, 1).atStartOfDay().toEpochSecond(ZoneOffset.UTC) * 1000
      return inAlbum.map { SearchHit("$it", "${me.id}", false, noon, false, null, null, null, "timeline", 1f, takenAt = noon) }
    }

    override suspend fun smart(params: SearchParams, page: Int, order: SearchOrder, size: Int) = de.opennoodle.gallery.core.rest.search.SearchPage(emptyList(), null)
    override suspend fun metadata(params: SearchParams, page: Int, order: SearchOrder, size: Int) = de.opennoodle.gallery.core.rest.search.SearchPage(emptyList(), null)
    override suspend fun statistics(params: SearchParams): Int? = null
  }

  /** Removing from the album and its cover are the server's; anything else fails the test. */
  private inner class Mutations : AssetMutationsPort {
    val asked = CopyOnWriteArrayList<Mutation>()

    override fun start(mutation: Mutation): kotlinx.coroutines.Deferred<MutationResult> {
      asked += mutation
      if (mutation == Mutation.SetAlbumCover(alps.id, photos[3])) return CompletableDeferred(MutationResult(listOf(photos[3])))
      check(mutation is Mutation.RemoveFromAlbum && mutation.album == alps.id) { "not in this test: $mutation" }
      server.inAlbum.removeAll(mutation.assets.toSet())
      return CompletableDeferred(MutationResult(mutation.assets))
    }

    override suspend fun setProfilePicture(png: ByteArray): AppError? = error("not in this test")
  }

  @Suppress("UNCHECKED_CAST")
  private fun collections(): CollectionsPort {
    fun <T> proxy(type: Class<T>, answer: (String) -> Any?): T =
      Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { self, method, args -> plain(self, method.name, args) ?: answer(method.name) } as T
    val links = proxy(de.opennoodle.gallery.core.api.ServerList::class.java) {
      when (it) {
        "getState" -> MutableStateFlow(ServerListState<Any>())
        "refresh" -> null
        else -> error("not in this test: $it")
      }
    }
    val lists = proxy(de.opennoodle.gallery.core.api.CollectionLists::class.java) { if (it == "albumLinks") links else error("not in this test: $it") }
    return proxy(CollectionsPort::class.java) {
      when (it) {
        "album" -> flowOf(AlbumDetails(alps, listOf(AlbumMember(me, AlbumRole.Owner))))
        "getAlbums" -> flowOf(listOf(alps))
        "getSpaces" -> flowOf(emptyList<Any>())
        "getLists" -> lists
        "pendingUploads" -> emptyFlow<Any>()
        else -> error("not in this test: $it")
      }
    }
  }

  /** Photos as boxes: a long press selects, and while some are, a tap selects too. */
  private object Grid : PhotoGrid {
    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    override fun Photos(page: GridPage, header: @Composable () -> Unit) {
      val selection = page.selection
      val chosen by (selection?.state ?: MutableStateFlow(de.opennoodle.gallery.core.api.SelectionState.Empty)).collectAsState()
      LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize().testTag("grid:${page.snapshot.size}"), contentPadding = PaddingValues(top = page.top, bottom = page.bottom)) {
        item("header", span = { GridItemSpan(maxLineSpan) }) { header() }
        items(page.snapshot.size, { it }) { i ->
          Box(
            Modifier.aspectRatio(1f).background(Color.Gray).testTag("tile:$i").combinedClickable(
              onClick = { if (selection != null && chosen.size > 0) selection.toggle(page.snapshot, i) },
              onLongClick = { selection?.toggle(page.snapshot, i) },
            ),
          )
        }
      }
    }
  }

  private object Pictures : CollectionPictures {
    override suspend fun photo(asset: RemoteId, side: Int) = null
    override suspend fun avatar(user: RemoteId, version: Long) = null
  }

  private var navigation by mutableStateOf(Navigation(Tab.Albums))
  private val played = CopyOnWriteArrayList<TimelineScope>()
  private val said = CopyOnWriteArrayList<String>()
  private lateinit var actions: SelectionActions
  private lateinit var server: AlbumServer
  private lateinit var mutations: Mutations
  private lateinit var typing: TypingModel
  private lateinit var pages: PageTimelines
  private lateinit var session: SearchSession

  private fun show() {
    navigation = Navigation(Tab.Albums).push(Route.Album(alps.id))
    val page = navigation.topPage
    val settings = Settings()
    pages = PageTimelines(Own(), work)
    val collections = collections()
    server = AlbumServer()
    mutations = Mutations()
    val context = MutableStateFlow(CollectionContext(me.id, Capabilities(Capability.entries.toSet(), true), Policy(), true))
    val actionContext = flowOf(ActionContext(me.id, Capabilities(Capability.entries.toSet(), true), Policy()))
    val model = AlbumModel(work, collections, mutations, pages.of(page), context, alps.id)
    val typing = TypingModel(work).also { this.typing = it }.apply { actions = TypingAction.standard }
    val session = SearchSession(
      work, pages,
      open = { scope, state, warmed, inside ->
        SearchModel(scope, server, inside, state, settings, "${me.id}", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0), warmed = warmed)
      },
      typing = typing,
      clearSelection = { at -> if (at == page) actions.selection.clear() },
    ).also { this.session = it }
    val search = searchWithSelection({ change -> navigation = change(navigation) }, { now -> PageSearch.start(now, Policy(), LibraryView.Both, "${me.id}") }, typing)
    compose.setContent {
      DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(412.dp, 915.dp))) {
        ProvideStrings(rememberStringsLoader()) {
          CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
            GalleryTheme {
              val strings = LocalStrings.current
              LaunchedEffect(navigation.search) { session.follow(navigation.search) }
              val selection by model.photos.selection.collectAsStateWithLifecycle()
              // As App lends an album's page (`SearchedSelection`): the standard actions and the album page's own.
              selection?.let { chosen ->
                remember(chosen) {
                  val own = albumPageActions(model, { played += it }, work, { strings }, { said += it }) { pages.shownOn(page)?.refresh() }
                  SelectionActions(
                    work, chosen, Surface.Album(isOwner = true), actionContext, ActionPorts(mutations, nothing<ActionTransfers>(), { emptyList() }),
                    listOf(AssetAction.AddTo, AssetAction.Lock, AssetAction.ShareLink).associateWith { ActionHandler { _, _ -> error("not in this test") } } + own,
                  ).also { bar ->
                    actions = bar
                    typing.selectionActions = { TypingAction.selection(bar.offeredNow().map { entryOf(it, strings) }) }
                    typing.adds = { AddsTo.None }
                    typing.runSelection = { id ->
                      AssetAction.entries.firstOrNull { it.name == id }?.let(bar::run)
                      typing.finish()
                    }
                  }
                }
              }
              val searched = navigation.search?.page == page
              Box(Modifier.fillMaxSize()) { CompositionLocalProvider(LocalSelectionSearch provides search) {
                CompositionLocalProvider(LocalBarAboveField provides searched) {
                  AlbumPage(model, collections, Grid, Pictures, CollectionHooks({})) {}
                }
                // Over the page, and above the search's field while it is searched.
                if (selection != null && ::actions.isInitialized) SelectionActionsLayer(actions, 0.dp, showBar = !searched)
                val shown by session.model.collectAsStateWithLifecycle()
                val chosen by (selection?.state ?: MutableStateFlow(de.opennoodle.gallery.core.api.SelectionState.Empty)).collectAsStateWithLifecycle()
                val asking by session.asking.collectAsStateWithLifecycle()
                if (searched) shown?.let {
                  SearchControls(
                    it, { navigation = navigation.search(null, Policy()) }, Modifier.testTag("chrome"), selected = chosen.size, typing = typing, said = session.said,
                    asking = asking, selectionBar = { if (::actions.isInitialized) SelectionBar(actions, inline = true) },
                  )
                }
              } }
            }
          }
        }
      }
    }
    compose.waitForIdle()
  }

  private inline fun <reified T> nothing(): T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { self, method, args -> plain(self, method.name, args) ?: error("not in this test: ${method.name}") } as T

  private fun plain(self: Any, name: String, args: Array<out Any?>?): Any? = when (name) {
    "equals" -> self === args?.firstOrNull()
    "hashCode" -> System.identityHashCode(self)
    "toString" -> "fake"
    else -> null
  }

  /** The results are drawn at most every 120 ms (`ResultsIndex`): the main looper's clock goes on while it is waited for. */
  private fun until(condition: () -> Boolean) = compose.waitUntil(5_000) {
    ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
    condition()
  }

  /** The photos the search shows on the album's page, those read. */
  private fun shown(): List<RemoteId> {
    val snapshot = (pages.shownOn(navigation.topPage)?.state?.value as? TimelineState.Ready)?.snapshot ?: return emptyList()
    return (0 until snapshot.size).map { snapshot.key(it) }.filter { it.high == 0x5aL }.map { RemoteId(it.high, it.low) }
  }

  private fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

  private fun count(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size

  private fun ids() = compose.runOnIdle { actions.offeredNow().map { it.action } }

  private fun chosen(vararg tiles: Int) {
    tiles.forEachIndexed { i, tile -> compose.onNodeWithTag("tile:$tile").run { if (i == 0) performTouchInput { longClick() } else performClick() } }
    until { ::actions.isInitialized && actions.selection.state.value.let { it.size == tiles.size && it.isComplete } }
    until { actions.offered.value != null }
  }

  /** Given an album that is not searched, when two of its photos are selected, then its bar is the one every page shares. */
  @Test
  fun `the album's bar offers what the matrix has for an own album`() {
    show()
    chosen(0, 1)
    assertEquals(1, count("selection-bar"))
    assertEquals(1, count("action:${AssetAction.Share}"))
    val offered = ids()
    for (action in listOf(
      AssetAction.Share, AssetAction.ShareLink, AssetAction.Download, AssetAction.Favorite, AssetAction.Archive, AssetAction.Delete, AssetAction.Lock, AssetAction.AddTo,
      AssetAction.RemoveFromAlbum, AssetAction.Slideshow,
    )) assertTrue("$action of $offered", action in offered)
    assertTrue("two have no cover", AssetAction.SetAlbumCover !in offered)
    // Searching with the selection keeps it, and leaves one bar: the one above the field.
    compose.onNodeWithTag("selection-search").performClick()
    until { exists("search-typing") }
    assertEquals(2, actions.selection.state.value.size)
    assertTrue(count("selection-bar") <= 1)
  }

  /** Given an album that is not searched, when Remove from album is chosen under More, then the two go, and it is said. */
  @Test
  fun `two removed from the album on its page`() {
    show()
    chosen(0, 2)
    compose.onNodeWithTag("action:more").performClick()
    until { exists("sheet:${AssetAction.RemoveFromAlbum}") }
    compose.onNodeWithTag("sheet:${AssetAction.RemoveFromAlbum}").performClick()
    until { mutations.asked.isNotEmpty() }
    assertEquals(listOf(photos[0], photos[2]), (mutations.asked.single() as Mutation.RemoveFromAlbum).assets)
    until { said.isNotEmpty() }
    assertEquals(listOf("2 removed from the album"), said)
    assertEquals(0, actions.selection.state.value.size)
  }

  /** Given one photo selected in an album of the viewer's, when Set as album cover is chosen, then it is the cover. */
  @Test
  fun `one photo becomes the cover on the album's page`() {
    show()
    chosen(3)
    compose.onNodeWithTag("action:more").performClick()
    until { exists("sheet:${AssetAction.SetAlbumCover}") }
    compose.onNodeWithTag("sheet:${AssetAction.SetAlbumCover}").performClick()
    until { mutations.asked.isNotEmpty() }
    assertEquals(Mutation.SetAlbumCover(alps.id, photos[3]), mutations.asked.single())
  }

  /** The album searched, its five results shown, two of them selected. */
  private fun searchedWithTwo() {
    show()
    // The album searched, as the dock's Search opens it, for its Favorites: a search with nothing set shows the page's own photos,
    // and this server does not tell favorites apart.
    compose.runOnIdle {
      val at = PageSearch.start(navigation, Policy(), LibraryView.Both, "${me.id}").search!!
      navigation = navigation.search(at.copy(state = PageSearch.encode(SearchState(Filters(favoritesOnly = true)))), Policy())
      Snapshot.sendApplyNotifications()
    }
    // The month read: the results themselves, not their stand-ins.
    until { shown() == photos && exists("grid:5") }
    compose.onNodeWithTag("tile:0").performTouchInput { longClick() }
    compose.onNodeWithTag("tile:1").performClick()
    until { ::actions.isInitialized && actions.selection.state.value.let { it.size == 2 && it.isComplete } }
    until { actions.offered.value != null }
  }

  /**
   * Given the album searched and two of its results selected, when Remove from album is chosen on the bar above the field, then the
   * album page's own removal runs (the mutation its bar sends, its message), the selection is through, and the results are read again
   * without the two.
   */
  @Test
  fun `two removed from the album while it is searched`() {
    searchedWithTwo()
    // The album's own bar has given way to the one above the field.
    assertEquals(0, count("bar-remove"))
    assertEquals(1, count("selection-bar"))
    val read = server.monthsRead.get()

    compose.onNodeWithTag("action:more").performClick()
    until { exists("sheet:${AssetAction.RemoveFromAlbum}") }
    compose.onNodeWithTag("sheet:${AssetAction.RemoveFromAlbum}").performClick()

    until { mutations.asked.isNotEmpty() }
    val removal = mutations.asked.single() as Mutation.RemoveFromAlbum
    assertEquals(photos.take(2), removal.assets)
    until { shown() == photos.drop(2) && exists("grid:3") }
    assertTrue("read again", server.monthsRead.get() > read)
    assertEquals(0, actions.selection.state.value.size)
    until { said.isNotEmpty() }
    assertEquals(listOf("2 removed from the album"), said)
  }

  /**
   * Given the album searched and two of its results selected, then typing offers the album page's own actions among the selection's,
   * Share first: Remove from album and Slideshow, not the cover (two are chosen); Slideshow plays the two in the album's order.
   */
  @Test
  fun `typing offers the album's own actions`() {
    searchedWithTwo()
    compose.onNodeWithTag("selection-search").performClick()
    until { exists("search-typing") }
    val ids = compose.runOnIdle { typing.selectionActions().map { it.id } }
    val own = ids.filter { it.startsWith("selection:") }
    assertEquals("selection:Share", own.first())
    assertTrue(ids.toString(), "selection:${AssetAction.RemoveFromAlbum}" in own && "selection:${AssetAction.Slideshow}" in own)
    assertTrue(ids.toString(), "selection:${AssetAction.SetAlbumCover}" !in own)
    // Typed, as one finds an action further down the list.
    compose.runOnIdle { typing.type("slideshow") }
    until { exists("typing-action-selection:${AssetAction.Slideshow}") }
    compose.onNodeWithTag("typing-action-selection:${AssetAction.Slideshow}").performClick()
    until { played.isNotEmpty() }
    assertEquals(TimelineScope.RemoteAssets(photos.take(2), oldestFirst = true), played.single())
  }
}
