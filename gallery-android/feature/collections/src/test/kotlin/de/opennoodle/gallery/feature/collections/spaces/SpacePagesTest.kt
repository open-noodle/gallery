package de.opennoodle.gallery.feature.collections.spaces

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionResult
import de.opennoodle.gallery.core.api.MemberPreference
import de.opennoodle.gallery.core.api.SpaceAlbums
import de.opennoodle.gallery.core.api.SpaceRemoval
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.LinkSource
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.core.rest.search.ListQuery
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.feature.collections.FakeCollections
import de.opennoodle.gallery.feature.collections.FakeList
import de.opennoodle.gallery.feature.collections.FakeMutations
import de.opennoodle.gallery.feature.collections.FakeSettings
import de.opennoodle.gallery.feature.collections.FakeTimelines
import de.opennoodle.gallery.feature.collections.NoPictures
import de.opennoodle.gallery.feature.collections.PlainGrid
import de.opennoodle.gallery.feature.collections.Window
import de.opennoodle.gallery.feature.collections.albums.CollectionHooks
import de.opennoodle.gallery.feature.collections.context
import de.opennoodle.gallery.feature.collections.folder
import de.opennoodle.gallery.feature.collections.id
import de.opennoodle.gallery.feature.collections.serverMember
import de.opennoodle.gallery.feature.collections.space
import de.opennoodle.gallery.feature.collections.spaceAlbum
import de.opennoodle.gallery.ui.design.shell.LocalPageDock
import de.opennoodle.gallery.ui.design.shell.PageDock
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * A space's page, its members, its albums and folders and an album of it: `space_detail_top_sliver_test.dart`, `space_b6_mutations_test.dart`,
 * `space_members_page_test.dart`, `space_albums_page_test.dart`, `space_album_detail_page_test.dart`, and
 * `space_album_empty_state_test.dart`.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w800dp-h1280dp-mdpi")
class SpacePagesTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val collections = FakeCollections()
  private val timelines = FakeTimelines()
  private val opened = ArrayList<Route>()
  private var left = 0
  private var leftSpace = 0
  private val family = id("Family")
  private val status = MutableStateFlow(SyncStatus(completedAt = 1))

  private fun hooks() = CollectionHooks({ opened += it })

  private fun page(role: SpaceRole = SpaceRole.Owner, online: Boolean = true, content: @Composable (SpaceModel) -> Unit) {
    compose.setContent {
      Window {
        val scope = rememberCoroutineScope()
        val model = remember { SpaceModel(scope, collections, timelines, MutableStateFlow(context(online)), status, family) }
        content(model)
      }
    }
    compose.waitForIdle()
  }

  private fun spacePage(role: SpaceRole = SpaceRole.Owner, online: Boolean = true) {
    collections.showSpace(space("Family", role, description = "Our photos"))
    page(role, online) { SpacePage(it, collections, PlainGrid, NoPictures, hooks()) { left++ } }
  }

  @Test
  fun `the albums stand over the dock, whose Search searches them`() {
    val dock = PageDock()
    collections.showSpace(space("Family", SpaceRole.Owner, description = "Our photos"))
    page { CompositionLocalProvider(LocalPageDock provides dock) { SpaceAlbumsPage(it, null, collections, FakeSettings(), NoPictures, hooks()) { left++ } } }
    assertTrue(dock.wanted)
  }

  @Test
  fun `a space shows its photos below what it is, and marks what is new as seen`() {
    spacePage()
    compose.onNodeWithTag("space-header").assertIsDisplayed()
    compose.onNodeWithText("Our photos").assertIsDisplayed()
    compose.onAllNodesWithTag("tile:0").assertCountEquals(1)
    assertEquals(TimelineScope.Space(family), timelines.opened.single())
    assertEquals(listOf<CollectionChange>(CollectionChange.SpaceViewed(family)), collections.changes)
  }

  @Test
  fun `the space's people are one tap away on the bar, and not in the menu too`() {
    spacePage(SpaceRole.Viewer)
    compose.onNodeWithTag("space-view-people").performClick()
    assertEquals(listOf<Route>(Route.SpacePeople(family)), opened)
    compose.onNodeWithTag("space-menu").performClick()
    compose.onNodeWithTag("menu-members").assertIsDisplayed()
    compose.onAllNodesWithText("People").assertCountEquals(0)
  }

  @Test
  fun `where the app cannot open a space's people, the bar does not offer them`() {
    collections.showSpace(space("Family", SpaceRole.Owner))
    page { SpacePage(it, collections, PlainGrid, NoPictures, CollectionHooks({ opened += it }, canOpen = { route -> route !is Route.SpacePeople })) { left++ } }
    compose.onNodeWithTag("space-add").assertIsDisplayed()
    compose.onAllNodesWithTag("space-view-people").assertCountEquals(0)
  }

  @Test
  fun `before the first sync is through, an empty space says it is syncing, not that it is empty`() {
    timelines.states[TimelineScope.Space(family)] = MutableStateFlow(TimelineState.Ready(FakeTimelines.snapshot(0)))
    status.value = SyncStatus(isRunning = true)
    spacePage()
    compose.onNodeWithTag("sync-banner").assertIsDisplayed()
    compose.onAllNodesWithTag("space-empty").assertCountEquals(0)
    status.value = SyncStatus(completedAt = 1)
    compose.onNodeWithTag("space-empty").assertIsDisplayed()
  }

  @Test
  fun `a space that is gone says so`() {
    collections.showSpace(null, family)
    page { SpacePage(it, collections, PlainGrid, NoPictures, hooks()) { left++ } }
    compose.onNodeWithTag("space-gone").assertIsDisplayed()
  }

  @Test
  fun `removing photos that an album of the space brings says which album keeps them`() {
    collections.removal = SpaceRemoval(listOf(RemoteId(1, 2)), 1, listOf("Summer"))
    spacePage(SpaceRole.Editor)
    compose.onNodeWithTag("tile:0").performTouchInput { longClick() }
    compose.onNodeWithTag("tile:1").performClick()
    compose.onNodeWithTag("bar-remove").performClick()
    compose.waitForIdle()
    assertEquals(listOf(family to listOf(RemoteId(1, 1), RemoteId(1, 2))), collections.removed)
    compose.onNodeWithText("This photo is in the album \"Summer\"", substring = true).assertIsDisplayed()
  }

  /** The space's bar searches with the selection, and gives way while the space is searched. */
  @Test
  fun `a space's selection bar searches with the selection, and gives way while the space is searched`() {
    var searches = 0
    var above by androidx.compose.runtime.mutableStateOf(false)
    collections.showSpace(space("Family", SpaceRole.Editor))
    page(SpaceRole.Editor) {
      androidx.compose.runtime.CompositionLocalProvider(
        de.opennoodle.gallery.ui.design.shell.LocalSelectionSearch provides { searches++ },
        de.opennoodle.gallery.ui.design.shell.LocalBarAboveField provides above,
      ) { SpacePage(it, collections, PlainGrid, NoPictures, hooks()) { left++ } }
    }
    compose.onNodeWithTag("tile:0").performTouchInput { longClick() }
    compose.onNodeWithTag("selection-search").performClick()
    assertEquals(1, searches)
    compose.runOnIdle { above = true }
    compose.onAllNodesWithTag("selection-bar").assertCountEquals(0)
    compose.onNodeWithText("1 selected").assertIsDisplayed()
  }

  /** And so does a space's album's. */
  @Test
  fun `a space album's selection bar searches with the selection`() {
    var searches = 0
    collections.showSpace(space("Family", SpaceRole.Editor))
    collections.spaceAlbumList[family] = MutableStateFlow(SpaceAlbums(listOf(spaceAlbum("Summer", "Family")), emptyList()))
    page(SpaceRole.Editor) {
      val scope = androidx.compose.runtime.rememberCoroutineScope()
      val photos = remember { spaceAlbumPhotos(scope, timelines, family, id("Summer")) }
      androidx.compose.runtime.CompositionLocalProvider(de.opennoodle.gallery.ui.design.shell.LocalSelectionSearch provides { searches++ }) {
        SpaceAlbumPage(it, id("Summer"), photos, collections, FakeMutations(), PlainGrid, NoPictures, hooks()) { left++ }
      }
    }
    compose.onNodeWithTag("tile:0").performTouchInput { longClick() }
    compose.onNodeWithTag("selection-search").performClick()
    assertEquals(1, searches)
  }

  @Test
  fun `a viewer of a space cannot remove photos from it`() {
    spacePage(SpaceRole.Viewer)
    compose.onNodeWithTag("tile:0").performTouchInput { longClick() }
    compose.onNodeWithTag("bar-add-to").assertIsDisplayed()
    compose.onAllNodesWithTag("bar-remove").assertCountEquals(0)
  }

  @Test
  fun `the menu leads to one's own preferences`() {
    spacePage(SpaceRole.Viewer)
    compose.onNodeWithTag("space-menu").performClick()
    compose.onNodeWithTag("menu-preferences").performClick()
    assertEquals(listOf<Route>(Route.SpacePreferences(family)), opened)
  }

  // Your preferences.

  private fun said(timeline: Boolean, person: Boolean?, favorites: Boolean?) {
    val shown = space("Family", SpaceRole.Viewer, shows = timeline)
    collections.showSpace(shown)
    val members = collections.memberLists.getOrPut(family) { FakeList() }
    // Somebody else's choices are never taken for one's own.
    members.set(shown.members.map { if (it.user.id == id("me")) serverMember(it, person, favorites) else serverMember(it, person?.not(), favorites?.not()) })
  }

  private fun preferences(timeline: Boolean = true, person: Boolean? = false, favorites: Boolean? = false) {
    said(timeline, person, favorites)
    page(SpaceRole.Viewer) { PreferencesPage(it) { left++ } }
  }

  @Test
  fun `each choice shows at once, is sent alone, and is then what the server says`() {
    preferences()
    compose.onNodeWithTag("preference:Timeline").assertIsOn()
    val waiting = kotlinx.coroutines.CompletableDeferred<CollectionResult>()
    collections.later = { waiting }
    compose.onNodeWithTag("preference:Favorites").assertIsOff().performClick()
    compose.onNodeWithTag("preference:Favorites").assertIsOn().assertIsNotEnabled()
    // One at a time: the others wait for the answer.
    compose.onNodeWithTag("preference:PersonNames").assertIsNotEnabled().assertIsOff()
    waiting.complete(CollectionResult())
    compose.waitForIdle()
    collections.later = null
    compose.onNodeWithTag("preference:Favorites").assertIsOn().assertIsEnabled()
    compose.onNodeWithTag("preference:PersonNames").performClick()
    compose.onNodeWithTag("preference:Timeline").performClick()
    compose.waitForIdle()
    assertEquals(
      listOf(
        CollectionChange.SetMemberPreference(family, MemberPreference.ShareFavorites, true),
        CollectionChange.SetMemberPreference(family, MemberPreference.SharePersonNames, true), CollectionChange.ShowSpaceInTimeline(family, false),
      ),
      collections.changes.filter { it !is CollectionChange.SpaceViewed },
    )
    said(timeline = false, person = true, favorites = true)
    compose.waitForIdle()
    // Changed elsewhere since: that is what shows.
    said(timeline = false, person = true, favorites = false)
    compose.onNodeWithTag("preference:Favorites").assertIsOff()
    compose.onNodeWithTag("preference:PersonNames").assertIsOn()
    compose.onNodeWithTag("preference:Timeline").assertIsOff()
  }

  @Test
  fun `a refused choice goes back and says why`() {
    preferences()
    collections.answer = { CollectionResult(AppError.Forbidden) }
    for ((tag, said) in listOf(
      "PersonNames" to "Unable to update person metadata sharing", "Favorites" to "Unable to update favorites sharing", "Timeline" to "Failed to update timeline setting",
    )) {
      val was = compose.onNodeWithTag("preference:$tag").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ToggleableState]
      compose.onNodeWithTag("preference:$tag").performClick()
      compose.waitForIdle()
      assertEquals(tag, was, compose.onNodeWithTag("preference:$tag").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ToggleableState])
      compose.onNodeWithTag("preference:$tag").assertIsEnabled()
      compose.onNodeWithText(said, substring = true).assertIsDisplayed()
    }
  }

  /** An older server does not say a choice it does not have: it is not offered, rather than shown as off. */
  @Test
  fun `only the choices this server has`() {
    preferences(person = true, favorites = null)
    compose.onNodeWithTag("preference:PersonNames").assertIsOn()
    compose.onAllNodesWithTag("preference:Favorites").assertCountEquals(0)
    said(timeline = true, person = null, favorites = null)
    compose.waitForIdle()
    compose.onAllNodesWithTag("preference:PersonNames").assertCountEquals(0)
    compose.onNodeWithTag("preference:Timeline").assertIsDisplayed()
  }

  @Test
  fun `the preferences of a space that is gone`() {
    collections.showSpace(null, family)
    page { PreferencesPage(it) { left++ } }
    compose.onNodeWithTag("preferences-missing").assertIsDisplayed()
  }

  @Test
  fun `adding photos opens the picker for this space`() {
    spacePage(SpaceRole.Editor)
    compose.onNodeWithTag("space-add").performClick()
    assertEquals(listOf<Route>(Route.AddPhotos(space = family)), opened)
  }

  @Test
  fun `the albums shelf leads to the albums, and a viewer of a space without any sees no shelf`() {
    collections.spaceAlbumList[family] = MutableStateFlow(SpaceAlbums(listOf(spaceAlbum("Summer", "Family")), emptyList()))
    spacePage(SpaceRole.Viewer)
    compose.onNodeWithTag("shelf-album:${id("Summer")}").performClick()
    assertEquals(listOf<Route>(Route.SpaceAlbum(family, id("Summer"))), opened)
  }

  @Test
  fun `without albums a viewer sees no shelf`() {
    spacePage(SpaceRole.Viewer)
    compose.onAllNodesWithTag("albums-shelf").assertCountEquals(0)
  }

  @Test
  fun `leaving from the members' page asks, leaves, and takes the space's page with it`() {
    collections.showSpace(space("Family", SpaceRole.Viewer))
    page(SpaceRole.Viewer) { MembersPage(it, NoPictures, { left++ }) { leftSpace++ } }
    compose.onNodeWithTag("member:${id("me")}").performClick()
    compose.onNodeWithTag("confirm").performClick()
    compose.waitForIdle()
    assertEquals(CollectionChange.LeaveSpace(family), collections.changes.last())
    assertEquals(1, leftSpace)
    assertEquals(0, left)
  }

  @Test
  fun `an owner makes a viewer an editor`() {
    collections.showSpace(space("Family", SpaceRole.Owner, members = listOf(de.opennoodle.gallery.feature.collections.member("me", SpaceRole.Owner), de.opennoodle.gallery.feature.collections.member("cleo", SpaceRole.Viewer))))
    page { MembersPage(it, NoPictures, { left++ }) { leftSpace++ } }
    compose.onNodeWithTag("role:${id("cleo")}", useUnmergedTree = true).assertIsDisplayed()
    compose.onNodeWithTag("member:${id("cleo")}").performClick()
    compose.onNodeWithTag("choice:make:Editor").performClick()
    compose.waitForIdle()
    assertEquals(CollectionChange.SetSpaceRole(family, id("cleo"), SpaceRole.Editor), collections.changes.last())
    compose.onNodeWithText("Changed Cleo's role to Editor").assertIsDisplayed()
  }

  @Test
  fun `members are added from the server's users, and those in it already are not offered`() {
    collections.showSpace(space("Family", SpaceRole.Owner, members = listOf(de.opennoodle.gallery.feature.collections.member("me", SpaceRole.Owner), de.opennoodle.gallery.feature.collections.member("ben", SpaceRole.Viewer))))
    page { MembersPage(it, NoPictures, { left++ }) { leftSpace++ } }
    compose.onNodeWithTag("add-member").performClick()
    compose.onAllNodesWithTag("user:${id("ben")}").assertCountEquals(0)
    compose.onNodeWithTag("user:${id("cleo")}").performClick()
    compose.onNodeWithTag("add-users").performClick()
    compose.waitForIdle()
    assertEquals(CollectionChange.AddSpaceMembers(family, listOf(id("cleo"))), collections.changes.last())
  }

  // Albums and folders.

  private fun albums(folder: RemoteId? = null, role: SpaceRole = SpaceRole.Owner, search: ListSearch? = null) {
    collections.showSpace(space("Family", role))
    collections.spaceAlbumList[family] = MutableStateFlow(
      SpaceAlbums(
        listOf(spaceAlbum("Summer", "Family", folder = "Trips"), spaceAlbum("Ski", "Family", folder = "Winter"), spaceAlbum("Home", "Family")),
        listOf(folder("Trips"), folder("Winter", parent = "Trips")),
      ),
    )
    page(role) { SpaceAlbumsPage(it, folder, collections, FakeSettings(), NoPictures, hooks(), search) { left++ } }
  }

  @Test
  fun `a folder opens a page like this one, a level down`() {
    albums()
    compose.onNodeWithTag("folder:${id("Trips")}").performClick()
    assertEquals(listOf<Route>(Route.SpaceAlbums(family, id("Trips"))), opened)
    compose.onAllNodesWithTag("space-album:${id("Summer")}").assertCountEquals(0)
    compose.onNodeWithTag("space-album:${id("Home")}").assertIsDisplayed()
  }

  @Test
  fun `in a folder, its albums and folders, and its name as the title`() {
    albums(id("Trips"))
    compose.onNodeWithText("Trips").assertIsDisplayed()
    compose.onNodeWithTag("space-album:${id("Summer")}").assertIsDisplayed()
    compose.onNodeWithTag("folder:${id("Winter")}").assertIsDisplayed()
  }

  @Test
  fun `search looks into every folder and says where an album lies`() {
    val search = ListSearch()
    albums(search = search)
    search.follow(SearchedList.SpaceAlbums("$family"))
    search.set(ListQuery("ski"))
    compose.onNodeWithText("Trips › Winter").assertIsDisplayed()
    search.set(ListQuery("zzz"))
    compose.onNodeWithTag("space-albums-none").assertIsDisplayed()
    search.follow(SearchedList.SpaceAlbums("$family", "${id("Trips")}"))
    search.set(ListQuery("ski"))
    compose.onNodeWithTag("folder:${id("Trips")}").assertIsDisplayed()
  }

  @Test
  fun `a folder name that is taken is said in the server's terms`() {
    collections.answer = { CollectionResult(AppError.Validation("A folder named \"Trips\" already exists here")) }
    albums()
    compose.onNodeWithTag("new-folder").performClick()
    compose.onNodeWithTag("name").performTextInput("Trips")
    compose.onNodeWithTag("confirm").performClick()
    compose.onNodeWithText("A folder with that name already exists here").assertIsDisplayed()
  }

  @Test
  fun `a viewer makes no folders and no albums, and links none`() {
    albums(role = SpaceRole.Viewer)
    for (tag in listOf("new-folder", "new-album", "link-albums")) compose.onAllNodesWithTag(tag).assertCountEquals(0)
  }

  @Test
  fun `an album of a space without photos tells a writer to add some, and a viewer that they will come`() {
    collections.showSpace(space("Family", SpaceRole.Viewer))
    collections.spaceAlbumList[family] = MutableStateFlow(SpaceAlbums(listOf(spaceAlbum("Summer", "Family")), emptyList()))
    timelines.states[TimelineScope.SpaceAlbum(family, id("Summer"))] = MutableStateFlow(TimelineState.Ready(FakeTimelines.snapshot(0)))
    page(SpaceRole.Viewer) {
      val scope = rememberCoroutineScope()
      val photos = remember { spaceAlbumPhotos(scope, timelines, family, id("Summer")) }
      SpaceAlbumPage(it, id("Summer"), photos, collections, FakeMutations(), PlainGrid, NoPictures, hooks()) { left++ }
    }
    compose.onNodeWithText("Photos added to this album will show up here.").assertIsDisplayed()
    compose.onAllNodesWithTag("empty-add").assertCountEquals(0)
  }

  @Test
  fun `an editor changes name, description and color of a space`() {
    spacePage(SpaceRole.Editor)
    compose.onNodeWithTag("space-menu").performClick()
    compose.onNodeWithTag("menu-edit").performClick()
    compose.onNodeWithTag("name").performTextReplacement("Family 2026")
    compose.onNodeWithTag("color:green").performClick()
    compose.onNodeWithTag("confirm").performClick()
    compose.waitForIdle()
    assertEquals(CollectionChange.EditSpace(family, "Family 2026", "Our photos", "green"), collections.changes.last())
    compose.onNodeWithText("Space updated").assertIsDisplayed()
  }

  @Test
  fun `a removal the server refuses says so, and the photos stay selected`() {
    collections.removalError = AppError.Forbidden
    spacePage(SpaceRole.Editor)
    compose.onNodeWithTag("tile:0").performTouchInput { longClick() }
    compose.onNodeWithTag("bar-remove").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Error removing assets from space", substring = true).assertExists()
    compose.onNodeWithText("1 selected").assertIsDisplayed()
  }

  @Test
  fun `albums are linked from the viewer's own, those linked already left out`() {
    collections.albumList.value = listOf(de.opennoodle.gallery.feature.collections.album("Summer"), de.opennoodle.gallery.feature.collections.album("Beach"))
    albums()
    compose.onNodeWithTag("link-albums").performClick()
    compose.onAllNodesWithTag("link:${id("Summer")}").assertCountEquals(0)
    compose.onNodeWithTag("link:${id("Beach")}").performClick()
    compose.onNodeWithTag("confirm").performClick()
    compose.waitForIdle()
    assertEquals(CollectionChange.LinkAlbums(family, listOf(id("Beach")), null), collections.changes.last())
  }

  @Test
  fun `a member hides an album of a space from their own timeline, an editor also unlinks it`() {
    albums(role = SpaceRole.Viewer)
    compose.onNodeWithTag("space-album:${id("Home")}").performTouchInput { longClick() }
    compose.onAllNodesWithTag("album-unlink").assertCountEquals(0)
    compose.onNodeWithTag("album-my-timeline").performClick()
    compose.waitForIdle()
    assertEquals(CollectionChange.HideAlbumFromMyTimeline(family, id("Home"), true), collections.changes.last())
  }

  // #1387: the web offers space writers a link to a space album, scoped to the space (#1018).
  @Test
  fun `an editor makes a link of an album of a space, scoped to the space, and a viewer cannot`() {
    albums(role = SpaceRole.Editor)
    compose.onNodeWithTag("space-album:${id("Home")}").performTouchInput { longClick() }
    compose.onNodeWithTag("album-share-link").performClick()
    compose.waitForIdle()
    assertEquals(Route.NewLink(LinkSource.Album(id("Home"), family)), opened.last())
  }

  @Test
  fun `a viewer of a space has no link to make of its album`() {
    albums(role = SpaceRole.Viewer)
    compose.onNodeWithTag("space-album:${id("Home")}").performTouchInput { longClick() }
    compose.onAllNodesWithTag("album-share-link").assertCountEquals(0)
  }

  @Test
  fun `in an album of a space an editor makes a link of it, scoped to the space`() {
    collections.showSpace(space("Family", SpaceRole.Editor))
    collections.spaceAlbumList[family] = MutableStateFlow(SpaceAlbums(listOf(spaceAlbum("Summer", "Family")), emptyList()))
    page(SpaceRole.Editor) {
      val scope = rememberCoroutineScope()
      val photos = remember { spaceAlbumPhotos(scope, timelines, family, id("Summer")) }
      SpaceAlbumPage(it, id("Summer"), photos, collections, FakeMutations(), PlainGrid, NoPictures, hooks()) { left++ }
    }
    compose.onNodeWithTag("space-album-menu").performClick()
    compose.onNodeWithTag("album-share-link").performClick()
    compose.waitForIdle()
    assertEquals(Route.NewLink(LinkSource.Album(id("Summer"), family)), opened.last())
  }

  @Test
  fun `an editor unlinks an album after asking`() {
    albums(role = SpaceRole.Editor)
    compose.onNodeWithTag("space-album:${id("Home")}").performTouchInput { longClick() }
    compose.onNodeWithTag("album-unlink").performClick()
    compose.onNodeWithTag("confirm").performClick()
    compose.waitForIdle()
    assertEquals(CollectionChange.UnlinkAlbum(family, id("Home")), collections.changes.last())
  }

  @Test
  fun `in an album of a space an editor removes photos from it, a viewer cannot`() {
    val mutations = FakeMutations()
    collections.showSpace(space("Family", SpaceRole.Editor))
    collections.spaceAlbumList[family] = MutableStateFlow(SpaceAlbums(listOf(spaceAlbum("Summer", "Family")), emptyList()))
    page(SpaceRole.Editor) {
      val scope = rememberCoroutineScope()
      val photos = remember { spaceAlbumPhotos(scope, timelines, family, id("Summer")) }
      SpaceAlbumPage(it, id("Summer"), photos, collections, mutations, PlainGrid, NoPictures, hooks()) { left++ }
    }
    compose.onNodeWithTag("tile:0").performTouchInput { longClick() }
    compose.onNodeWithTag("bar-remove").performClick()
    compose.waitForIdle()
    assertEquals(de.opennoodle.gallery.core.api.Mutation.RemoveFromAlbum(id("Summer"), listOf(RemoteId(1, 1))), mutations.asked.single())
  }

  /** An album of a space whose viewer is [own] in the album itself; the answer changes that. */
  private fun albumAsViewer(): (AlbumRole?) -> Unit {
    val albums = MutableStateFlow(SpaceAlbums.None)
    collections.showSpace(space("Family", SpaceRole.Viewer))
    collections.spaceAlbumList[family] = albums
    fun show(own: AlbumRole?) {
      albums.value = SpaceAlbums(listOf(spaceAlbum("Summer", "Family", role = own)), emptyList())
      compose.waitForIdle()
    }
    show(null)
    page(SpaceRole.Viewer) {
      val scope = rememberCoroutineScope()
      val photos = remember { spaceAlbumPhotos(scope, timelines, family, id("Summer")) }
      SpaceAlbumPage(it, id("Summer"), photos, collections, FakeMutations(), PlainGrid, NoPictures, hooks()) { left++ }
    }
    return ::show
  }

  private val ownRoles = listOf(AlbumRole.Owner, AlbumRole.Editor, AlbumRole.Viewer, null)

  // As the server lets them (`unlinkAlbum`, `AlbumAssetCreate`); every role in the space is `CollectionAccessFixtureTest`'s.
  @Test
  fun `the owner of an album who only views the space takes it back out, and adds to it as its editor does`() {
    val show = albumAsViewer()
    compose.onNodeWithTag("space-album-menu").performClick()
    for ((own, offered) in ownRoles.zip(listOf(1 to 1, 1 to 0, 0 to 0, 0 to 0))) {
      show(own)
      assertEquals("$own", offered, compose.onAllNodesWithTag("album-add").fetchSemanticsNodes().size to compose.onAllNodesWithTag("album-unlink").fetchSemanticsNodes().size)
    }
  }

  @Test
  fun `and they remove photos from it`() {
    val show = albumAsViewer()
    compose.onNodeWithTag("tile:0").performTouchInput { longClick() }
    for ((own, offered) in ownRoles.zip(listOf(1, 1, 0, 0))) {
      show(own)
      assertEquals("$own", offered, compose.onAllNodesWithTag("bar-remove").fetchSemanticsNodes().size)
    }
  }

  @Test
  fun `writers of a space make a link of what they selected, scoped to the space, and viewers do not`() {
    val linked = ArrayList<Pair<Int, RemoteId?>>()
    collections.showSpace(space("Family", SpaceRole.Editor))
    page(SpaceRole.Editor) { SpacePage(it, collections, PlainGrid, NoPictures, CollectionHooks({ opened += it }, linkPhotos = { facts, space -> linked += facts.size to space })) { left++ } }
    compose.onNodeWithTag("tile:0").performTouchInput { longClick() }
    compose.onNodeWithTag("bar-link").performClick()
    assertEquals(listOf(1 to family), linked)
  }

  @Test
  fun `a viewer of a space has no link to make`() {
    collections.showSpace(space("Family", SpaceRole.Viewer))
    page(SpaceRole.Viewer) { SpacePage(it, collections, PlainGrid, NoPictures, CollectionHooks({ opened += it }, linkPhotos = { _, _ -> })) { left++ } }
    compose.onNodeWithTag("tile:0").performTouchInput { longClick() }
    compose.onAllNodesWithTag("bar-link").assertCountEquals(0)
  }
}
