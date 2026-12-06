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

/**
 * The selection bar's Search on a page that draws its own bar (search spec 4.5, 11.1 B2), end to end across the real seams: the real
 * album page over its model and the page's own timeline ([PageTimelines]), its real [de.opennoodle.gallery.core.api.Selection], the
 * Search item calling [searchWithSelection] as App lends it, [PageSearch] deciding the search is the album's, the [SearchSession]
 * following the navigation with a server that answers only for that album, the selection lent to typing as App lends every page's
 * ([SelectionActions], its bar above the field, typing's actions from it), and typing's pickers over the albums the phone has.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-mdpi")
class SelectionSearchFlowTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  @After
  fun end() = work.cancel()

  private fun id(n: Long) = RemoteId(0x21b, n)

  private val me = CollectionUser(id(1), "Maria", "maria@test.local", "blue", false, 0)
  private val alps = album(10, "Alps")
  private val summer = album(11, "Summer")
  private val winter = album(12, "Winter")

  private fun album(n: Long, name: String) =
    Album(id(n), name, "", 0, 0, null, false, AlbumOrder.NewestFirst, 5, null, null, me, AlbumRole.Owner, false)

  private class Settings : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) {
      state.value = edit(state.value)
    }
  }

  /** The album's five photos, the viewer's own. */
  private inner class Photos : TimelinePort {
    override fun open(scope: TimelineScope): TimelineSource = object : TimelineSource {
      override val scope = scope
      override val capabilities = setOf(TimelineCapability.Days)
      override val state: StateFlow<TimelineState> =
        MutableStateFlow(TimelineState.Ready(IndexSnapshot(1, 5, null, LongArray(5) { it + 1L }, IntArray(5) { 20_000 }, IntArray(5), IntArray(5), intArrayOf(0))))
      override val changes = emptyFlow<RowChange>()
      override suspend fun details(rows: Collection<RowKey>) = rows.map { row ->
        AssetDetails(
          AssetRef(row, RemoteId(1, row.low)), me.id, AssetKind.Image, "x.jpg", 0, 0, null, null, null, false, false, null, false, false, AssetVisibility.Timeline,
          null, null, null, null, null, null, 0,
        )
      }
      override fun refresh() = Unit
    }

    override suspend fun rowOf(asset: RemoteId): RowKey? = null
  }

  /** Answers only for the album searched: a search of anything else fails the test. */
  private inner class AlbumServer : SearchServer {
    val asked = CopyOnWriteArrayList<SearchParams>()

    private fun of(params: SearchParams) {
      asked += params
      check(params.albumId == "${alps.id}") { "not the album's search: $params" }
    }

    override suspend fun capabilities() = SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true, smartSearch = true)

    override suspend fun options(params: SearchParams, dimensions: Set<SearchDimension>): OptionsPart {
      of(params)
      return OptionsPart(availability = SearchAvailability(true, true, true, true, true, true, true, true, true, true, true), total = 5)
    }

    override suspend fun fallbackOptions(params: SearchParams) = OptionsPart()
    override suspend fun fallbackCities(params: SearchParams, country: String) = emptyList<CityOption>()
    override suspend fun timeBuckets(params: SearchParams, order: SearchOrder, byUpload: Boolean): List<SearchBucket> = of(params).let { emptyList() }
    override suspend fun timeBucket(params: SearchParams, month: String, order: SearchOrder, byUpload: Boolean) = of(params).let { emptyList<de.opennoodle.gallery.core.rest.search.SearchHit>() }
    override suspend fun smart(params: SearchParams, page: Int, order: SearchOrder, size: Int) = de.opennoodle.gallery.core.rest.search.SearchPage(emptyList(), null)
    override suspend fun metadata(params: SearchParams, page: Int, order: SearchOrder, size: Int) = de.opennoodle.gallery.core.rest.search.SearchPage(emptyList(), null)
    override suspend fun statistics(params: SearchParams): Int? = null
  }

  /** What was synced of the album, and nothing else: any other question fails the test. */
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
        "getAlbums" -> flowOf(listOf(alps, summer, winter))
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
      LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize(), contentPadding = PaddingValues(top = page.top, bottom = page.bottom)) {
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

  /** Each change kept as `MainViewModel.navigate` keeps it. */
  private var navigation by mutableStateOf(Navigation(Tab.Albums))
  private val added = CopyOnWriteArrayList<Pair<String, List<AssetRef>>>()
  private lateinit var actions: SelectionActions
  private lateinit var server: AlbumServer
  private lateinit var typing: TypingModel

  private fun show() {
    navigation = Navigation(Tab.Albums).push(Route.Album(alps.id))
    val page = navigation.topPage
    val settings = Settings()
    val pages = PageTimelines(Photos(), work)
    val collections = collections()
    val context = MutableStateFlow(CollectionContext(me.id, Capabilities(Capability.entries.toSet(), true), Policy(), true))
    val actionContext = flowOf(ActionContext(me.id, Capabilities(Capability.entries.toSet(), true), Policy()))
    val model = AlbumModel(work, collections, nothing(), pages.of(page), context, alps.id)
    server = AlbumServer()
    // As App's `typingOf`: the albums the phone has, each one the photos may go to.
    val typing = TypingModel(work).also { this.typing = it }.apply {
      actions = TypingAction.standard
      lists = flowOf(listOf(alps, summer, winter).map { SearchScopeEntry(SearchScope.Album("${it.id}", it.name), it.name, it.photos, canAdd = true) })
    }
    val session = SearchSession(
      work, pages,
      open = { scope, state, warmed, inside ->
        SearchModel(scope, server, inside, state, settings, "${me.id}", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0), warmed = warmed)
      },
      typing = typing,
      selected = { at -> if (at == page && ::actions.isInitialized) actions.selection.state.value.size else 0 },
      clearSelection = { at -> if (at == page) actions.selection.clear() },
    )
    val search = searchWithSelection({ change -> navigation = change(navigation) }, { now -> PageSearch.start(now, Policy(), LibraryView.Both, "${me.id}") }, typing)
    compose.setContent {
      DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(412.dp, 915.dp))) {
        ProvideStrings(rememberStringsLoader()) {
          CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
            GalleryTheme {
              val strings = LocalStrings.current
              LaunchedEffect(navigation.search) { session.follow(navigation.search) }
              val selection by model.photos.selection.collectAsStateWithLifecycle()
              // As App lends every page's selection: typing's actions are the bar's, run as the bar runs them.
              selection?.let { chosen ->
                remember(chosen) {
                  SelectionActions(work, chosen, Surface.Album(isOwner = true), actionContext, ActionPorts(nothing<AssetMutationsPort>(), nothing<ActionTransfers>(), { emptyList() }),
                    // App's bar opens the add-to picker; from the field the pickers are typing's own.
                    mapOf(AssetAction.AddTo to ActionHandler { _, _ -> error("not from the field") }),
                  )
                    .also { bar ->
                      actions = bar
                      typing.selectionActions = { TypingAction.selection(bar.offeredNow().map { entryOf(it, strings) }) }
                      typing.adds = { if (bar.offeredNow().any { it.action == AssetAction.AddTo }) AddsTo.AlbumsOnly else AddsTo.None }
                      typing.acts = SearchActs(
                        photos = { target -> if (target is TypingTarget.Selection) bar.selection.state.value.facts.map { it.ref } else emptyList() },
                        addToAlbum = { photos, album -> added += album to photos; SearchActOutcome("Added", true) },
                        ask = session::ask, say = session::say, done = { bar.selection.clear() },
                      )
                    }
                }
              }
              val searched = navigation.search?.page == page
              // As App lends it to the whole shell: the album's own bar and the one above the field have it.
              Box(Modifier.fillMaxSize()) { CompositionLocalProvider(LocalSelectionSearch provides search) {
                CompositionLocalProvider(LocalBarAboveField provides searched) {
                  AlbumPage(model, collections, Grid, Pictures, CollectionHooks({})) {}
                }
                val shown by session.model.collectAsStateWithLifecycle()
                val chosen by (selection?.state ?: MutableStateFlow(de.opennoodle.gallery.core.api.SelectionState.Empty)).collectAsStateWithLifecycle()
                val asking by session.asking.collectAsStateWithLifecycle()
                if (searched) shown?.let {
                  SearchControls(
                    it, { navigation = navigation.search(null, Policy()) }, Modifier.testTag("chrome"), selected = chosen.size, typing = typing, said = session.said,
                    asking = asking, selectionBar = { SelectionBar(actions, inline = true) },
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

  /** What every object answers, which Compose asks of what it remembers. */
  private fun plain(self: Any, name: String, args: Array<out Any?>?): Any? = when (name) {
    "equals" -> self === args?.firstOrNull()
    "hashCode" -> System.identityHashCode(self)
    "toString" -> "fake"
    else -> null
  }

  private fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

  private fun count(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size

  /**
   * Given an album with three of its photos selected, when its own bar's Search is tapped, then the album is searched (its scope, its
   * page), typing opens at once with "3 selected" and their actions, the album's bar gives way to the one above the field, and Add to
   * album… lists the other albums, not this one; Summer takes the three.
   */
  @Test
  fun `three selected in an album go to another album from the field`() {
    show()
    compose.onNodeWithTag("tile:0").performTouchInput { longClick() }
    compose.onNodeWithTag("tile:1").performClick()
    compose.onNodeWithTag("tile:2").performClick()
    compose.waitUntil(5_000) { ::actions.isInitialized && actions.selection.state.value.let { it.size == 3 && it.isComplete } }
    compose.onNodeWithTag("bar-add-to").assertExists()

    compose.onNodeWithTag("selection-search").performClick()
    val at = navigation.search!!
    assertEquals("the album's own page", navigation.topPage, at.page)
    assertEquals(SearchScope.Album("${alps.id}"), PageSearch.scopeOf(at))
    compose.waitUntil(5_000) { exists("search-typing") }
    compose.onNode(hasText("3 selected") and hasAnyAncestor(hasTestTag("search-typing"))).assertExists()
    // The selection's own actions, as its bar offers them.
    assertTrue(exists("typing-action-selection:${AssetAction.Share.name}"))
    assertEquals("kept", 3, actions.selection.state.value.size)
    // Typing closed, the album's own bar has given way to the one above the field, whose Search opens typing again on the same search.
    compose.runOnIdle { typing.finish() }
    compose.waitUntil(5_000) { !exists("search-typing") }
    assertEquals(0, count("bar-add-to"))
    assertEquals(1, count("selection-bar"))
    assertEquals(1, count("selection-search"))
    compose.onNodeWithTag("selection-search").performClick()
    compose.waitUntil(5_000) { exists("search-typing") }
    assertEquals("the same search", at, navigation.search)

    compose.waitUntil(5_000) { exists("typing-action-addToAlbum") }
    compose.onNodeWithTag("typing-action-addToAlbum").performClick()
    compose.waitUntil(5_000) { exists("search-panel-back") }
    compose.onNode(hasText("Add 3 photos to", substring = true)).assertExists()
    compose.waitUntil(5_000) { exists("typing-scope-album:${summer.id}") }
    assertTrue(exists("typing-scope-album:${winter.id}"))
    assertEquals("not the album searched", 0, count("typing-scope-album:${alps.id}"))

    compose.onNodeWithTag("typing-scope-album:${summer.id}").performClick()
    compose.waitUntil(5_000) { added.isNotEmpty() }
    val (album, photos) = added.single()
    assertEquals("${summer.id}", album)
    assertEquals(listOf(1L, 2L, 3L), photos.map { it.remote!!.low })
    assertTrue("only the album was searched", server.asked.isNotEmpty())
  }
}
