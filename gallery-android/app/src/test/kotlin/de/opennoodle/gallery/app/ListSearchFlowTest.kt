package de.opennoodle.gallery.app

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumListSettings
import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.AlbumSortMode
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.CollectionUser
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.api.SpaceMember
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.ListToken
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.feature.collections.albums.AlbumsModel
import de.opennoodle.gallery.feature.collections.albums.AlbumsTab
import de.opennoodle.gallery.feature.collections.spaces.SpacesModel
import de.opennoodle.gallery.feature.collections.spaces.SpacesTab
import de.opennoodle.gallery.feature.search.PageSearch
import de.opennoodle.gallery.feature.shell.AccountMark
import de.opennoodle.gallery.feature.shell.Connection
import de.opennoodle.gallery.feature.shell.SearchPage
import de.opennoodle.gallery.feature.shell.Shell
import de.opennoodle.gallery.feature.shell.ShellActions
import de.opennoodle.gallery.feature.shell.ShellContent
import de.opennoodle.gallery.feature.shell.ShellState
import de.opennoodle.gallery.feature.shell.skeletonPage
import de.opennoodle.gallery.ui.design.shell.TabPage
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
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/**
 * Slice 21j end to end, across every seam a list's search crosses: the navigation as `MainViewModel` keeps it (each change saved as
 * JSON and read back), the shell with its dock, Back and the field's place, `PageSearch` deciding what the dock's Search does, App's
 * `ListSearch` following the navigation and `ListSearchChrome` offering owners and members, the real Albums and Spaces tabs over their
 * real models, and a collections port that has only what was synced. Albums: Search, the keyboard up, "kyto" keeps the two Kyoto
 * albums in the list's sort, `@` → Ben narrows to his, an album opened covers the search and Back brings it back still filtered, ✕
 * gives the whole list back where it stood. Spaces: two members chosen keep only the spaces with both.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, qualifiers = "w412dp-h915dp-mdpi")
class ListSearchFlowTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  @After
  fun end() = work.cancel()

  private fun id(n: Long) = RemoteId(0x21a, n)
  private fun user(n: Long, name: String) = CollectionUser(id(n), name, "$name@test.local", "blue", false, 0)

  private val me = user(1, "Maria")
  private val ben = user(2, "Ben")
  private val ann = user(3, "Ann")
  private val day = 86_400_000L

  private fun album(n: Long, name: String, owner: CollectionUser = me) = Album(
    id(100 + n), name, "", 0, 0, null, false, AlbumOrder.NewestFirst, 3, null, 1_000 * day - n * day, owner,
    if (owner == me) AlbumRole.Owner else AlbumRole.Editor, owner != me,
  )

  private fun space(n: Long, name: String, vararg members: CollectionUser) = Space(
    id(200 + n), name, null, null, me.id, null, null, false, false, null, 0, 0,
    (listOf(me) + members).map { SpaceMember(it, if (it == me) SpaceRole.Owner else SpaceRole.Editor, 0, true) }, 1, 0, emptyList(), SpaceRole.Owner, true,
  )

  // The newest photo first, as the list sorts: Kyoto trip is the 5th, Kyto temples the 12th, others between and after.
  private val albums = (1L..30L).map { n ->
    when (n) {
      5L -> album(n, "Kyoto trip", ben)
      12L -> album(n, "Kyto temples")
      18L -> album(n, "Lisbon", ben)
      else -> album(n, "Album $n")
    }
  }
  private val spaces = listOf(space(1, "Family", ann, ben), space(2, "Climbing", ann), space(3, "Book club", ben), space(4, "Work"))

  private class Settings(start: AppSettings) : AppSettingsPort {
    override val state = MutableStateFlow(start)
    override fun change(edit: (AppSettings) -> AppSettings) {
      state.value = edit(state.value)
    }
  }

  /** What was synced, and nothing else: any other question fails the test. */
  @Suppress("UNCHECKED_CAST")
  private fun collections(): CollectionsPort {
    fun <T> proxy(type: Class<T>, answer: (String) -> Any?): T =
      Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ -> answer(method.name) } as T
    val serverSpaces = proxy(de.opennoodle.gallery.core.api.ServerList::class.java) {
      when (it) {
        "getState" -> MutableStateFlow(ServerListState<Any>())
        "refresh" -> null
        else -> error("not in this test: $it")
      }
    }
    val lists = proxy(de.opennoodle.gallery.core.api.CollectionLists::class.java) { if (it == "getSpaces") serverSpaces else error("not in this test: $it") }
    return proxy(CollectionsPort::class.java) {
      when (it) {
        "getAlbums" -> flowOf(albums)
        "getSpaces" -> flowOf(spaces)
        "getLists" -> lists
        else -> error("not in this test: $it")
      }
    }
  }

  private object Pictures : CollectionPictures {
    override suspend fun photo(asset: RemoteId, side: Int) = null
    override suspend fun avatar(user: RemoteId, version: Long) = null
  }

  /** Each change saved and read back, as `MainViewModel.navigate` does. */
  private var navigation by mutableStateOf(Navigation())

  private fun show(tab: Tab, spacesInDock: Boolean) {
    navigation = Navigation(tab)
    val settings = Settings(AppSettings().copy(albums = AlbumListSettings(AlbumSortMode.MostRecent)))
    val context = flowOf(CollectionContext(me.id, Capabilities(setOf(Capability.SharedSpaces), loaded = true), Policy()))
    val status = flowOf(SyncStatus(completedAt = 1))
    val port = collections()
    val albumsModel = AlbumsModel(work, port, settings, context, status) { }
    val spacesModel = SpacesModel(work, port, settings, context, status) { }
    val search = ListSearch().also { lastSearch = it }
    val actions = object : ShellActions {
      override fun navigate(change: (Navigation) -> Navigation) {
        navigation = Json.decodeFromString(Json.encodeToString(change(navigation)))
      }
      override fun openAccount() = Unit
      override fun toggleReadOnly() = Unit
    }
    val tabs = Tab.entries.map { one ->
      when (one) {
        Tab.Albums -> TabPage(one) { AlbumsTab(it, albumsModel, Pictures, search = search) }
        Tab.Spaces -> TabPage(one) { SpacesTab(it, spacesModel, Pictures, search = search) }
        else -> skeletonPage(one)
      }
    }
    val content = ShellContent(
      tabs,
      SearchPage(
        start = { now, policy -> PageSearch.start(now, policy, LibraryView.Both, "${me.id}") },
        chrome = { },
        count = { },
        list = { close -> ListSearchChrome(search, port.albums, port.spaces, me.id, close) },
      ),
    ) { shown, _ ->
      Box(Modifier.fillMaxSize().testTag("page:${shown.page.route::class.simpleName}"))
    }
    compose.setContent {
      DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(412.dp, 915.dp))) {
        ProvideStrings(rememberStringsLoader()) {
          CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
            GalleryTheme {
              // As AppContent: what is typed belongs to the list the navigation searches.
              val listed = PageSearch.listOf(navigation)
              LaunchedEffect(listed) { search.follow(listed) }
              Shell(
                ShellState(navigation, Capabilities(setOf(Capability.SharedSpaces), loaded = true), Policy(), spacesInDock, Connection.Fine, false, AccountMark("Maria", "pink", null, null, false)),
                content, actions,
              )
            }
          }
        }
      }
    }
    compose.waitForIdle()
  }

  private fun shown(album: Album) = compose.onAllNodesWithTag("album:${album.id}").fetchSemanticsNodes().isNotEmpty()

  private fun top(album: Album) = compose.onNodeWithTag("album:${album.id}").getBoundsInRoot().top

  private fun back() {
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.waitForIdle()
  }

  @Test
  fun `albums are searched where they are, narrowed to an owner, covered by an album and given back where they stood`() {
    show(Tab.Albums, spacesInDock = false)
    val kyoto = albums[4]
    val temples = albums[11]
    // Down the list, where it stands when the search begins.
    compose.onNodeWithTag("albums").performScrollToIndex(16)
    val before = albums.filter(::shown)
    assertTrue("the list stood further down", albums[0] !in before && before.isNotEmpty())

    compose.onNodeWithTag("tab:Search").performClick()
    assertTrue(navigation.listShown)
    assertEquals("no session, no other tab", Tab.Albums to null, navigation.tab to navigation.search)
    compose.onNodeWithTag("list-search-field").assertIsFocused()
    compose.onAllNodesWithTag("dock").assertCountEquals(0)
    // Searching, the list is scrolled to its top: ✕ still gives it back where it stood when the search began.
    compose.onNodeWithTag("albums").performScrollToIndex(0)

    compose.onNodeWithTag("list-search-field").performTextReplacement("kyto")
    compose.waitForIdle()
    assertEquals("both Kyotos, a typo forgiven, in the list's sort", listOf(kyoto, temples), albums.filter(::shown))
    assertTrue(top(kyoto) < top(temples))

    compose.onNodeWithTag("list-search-field").performTextReplacement("@")
    compose.onNodeWithTag("list-search-people").assertIsDisplayed()
    compose.onNodeWithTag("typing-list-person-${ben.id}").performClick()
    compose.waitForIdle()
    assertEquals("Ben's", listOf(kyoto, albums[17]), albums.filter(::shown))
    compose.onNodeWithTag("list-token-${ben.id}").assertIsDisplayed()

    // An album opened covers the search; Back brings the list again, still filtered.
    compose.onNodeWithTag("album:${kyoto.id}").performClick()
    compose.waitForIdle()
    assertEquals(listOf<Route>(Route.Album(kyoto.id)), navigation.pages.map { it.route })
    compose.onAllNodesWithTag("list-search-bar").assertCountEquals(0)
    back()
    assertEquals(emptyList<Route>(), navigation.pages.map { it.route })
    compose.onNodeWithTag("list-search-bar").assertIsDisplayed()
    assertEquals(listOf(kyoto, albums[17]), albums.filter(::shown))

    // ✕: everything again, where the list stood.
    compose.onNodeWithTag("list-search-close").performClick()
    compose.waitForIdle()
    assertNull(navigation.list)
    compose.onNodeWithTag("dock").assertIsDisplayed()
    assertEquals(before, albums.filter(::shown))
  }

  @Test
  fun `spaces keep only those with every member chosen`() {
    show(Tab.Spaces, spacesInDock = true)
    compose.onNodeWithTag("tab:Search").performClick()
    for (person in listOf(ann, ben)) {
      compose.onNodeWithTag("list-search-field").performTextReplacement("@${person.name.lowercase()}")
      compose.onNodeWithTag("list-search-field").performImeAction()
    }
    compose.waitForIdle()
    assertEquals(listOf(ListToken("${ann.id}", "Ann"), ListToken("${ben.id}", "Ben")), search().tokens)
    assertEquals(listOf("Family"), spaces.filter { compose.onAllNodesWithTag("space:${it.id}").fetchSemanticsNodes().isNotEmpty() }.map { it.name })
    compose.onNodeWithTag("spaces-count").assertIsDisplayed()
    // Back closes the keyboard first (search spec 5.1), then ends the search, on the list.
    back()
    compose.onNodeWithTag("list-search-field").assertIsNotFocused()
    assertTrue(navigation.listShown)
    back()
    assertNull("Back ends it on the list", navigation.list)
    assertEquals(spaces.size, spaces.count { compose.onAllNodesWithTag("space:${it.id}").fetchSemanticsNodes().isNotEmpty() })
  }

  private var lastSearch: ListSearch? = null

  private fun search() = checkNotNull(lastSearch).open.value!!.query
}
