package de.opennoodle.gallery.feature.collections.albums

import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.testTag
import de.opennoodle.gallery.feature.collections.tag
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionResult
import de.opennoodle.gallery.core.model.AppError
import androidx.compose.ui.test.getBoundsInRoot
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.LinkSource
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.feature.collections.FakeCollections
import de.opennoodle.gallery.feature.collections.FakeMutations
import de.opennoodle.gallery.feature.collections.FakeTimelines
import de.opennoodle.gallery.feature.collections.NoPictures
import de.opennoodle.gallery.feature.collections.PlainGrid
import de.opennoodle.gallery.feature.collections.Window
import de.opennoodle.gallery.feature.collections.album
import de.opennoodle.gallery.feature.collections.context
import de.opennoodle.gallery.feature.collections.details
import de.opennoodle.gallery.feature.collections.id
import de.opennoodle.gallery.ui.design.shell.LocalBarAboveField
import de.opennoodle.gallery.ui.design.shell.LocalSelectionSearch
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * `drift_remote_album_page_test.dart`, `album_option_widget_test.dart`, `drift_album_options_page_test.dart`,
 * `remote_album_bottom_sheet` and the action matrix's rows for an album.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w800dp-h1280dp-mdpi")
class AlbumPageTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val collections = FakeCollections()
  private val mutations = FakeMutations()
  private val timelines = FakeTimelines()
  private val opened = ArrayList<Route>()
  private val photos = ArrayList<Pair<RemoteId, RemoteId?>>()
  private var left = 0
  private val tapped = ArrayList<String>()
  private val searched = ArrayList<Triple<RemoteId?, RemoteId?, String?>>()
  private val alps = id("Alps")

  private fun show(
    role: AlbumRole? = AlbumRole.Owner, online: Boolean = true, activity: Boolean = true, viewer: Boolean = true, capabilities: Capabilities = de.opennoodle.gallery.feature.collections.everything,
    selectionSearch: (() -> Unit)? = null, aboveField: () -> Boolean = { false }, pinned: Boolean = false, tags: Boolean = false,
  ) {
    val owner = if (role == AlbumRole.Owner) "me" else "ann"
    collections.showAlbum(details(album("Alps", owner = owner, role = role, shared = true, activity = activity, pinned = pinned), owner to AlbumRole.Owner, "ben" to AlbumRole.Editor, "me" to role))
    compose.setContent {
      Window {
        val scope = rememberCoroutineScope()
        val model = androidx.compose.runtime.remember { AlbumModel(scope, collections, mutations, timelines, MutableStateFlow(context(online, capabilities = capabilities, tags = tags)), alps) }
        val hooks = CollectionHooks({ opened += it }, if (viewer) ({ id, album -> photos += id to album }) else null, search = { a, sp, name -> searched += Triple(a, sp, name) },
          openTag = { tapped += it.value },
          tagPicker = { all, on, save, _ -> androidx.compose.material3.Text("pick from ${all.map { it.value }}, not ${on.size}", androidx.compose.ui.Modifier.testTag("picker").clickable { save(setOf(id("Home")), setOf("New")) }) })
        androidx.compose.runtime.CompositionLocalProvider(LocalSelectionSearch provides selectionSearch, LocalBarAboveField provides aboveField()) {
          AlbumPage(model, collections, PlainGrid, NoPictures, hooks) { left++ }
        }
      }
    }
    compose.waitForIdle()
  }

  private fun menu(): Set<String> {
    compose.onNodeWithTag("album-menu").performClick()
    return listOf("menu-edit", "menu-add-photos", "menu-add-users", "menu-order", "menu-link", "menu-pin", "menu-options", "menu-link-space", "menu-leave", "menu-delete")
      .filterTo(LinkedHashSet()) { compose.onAllNodesWithTag(it).fetchSemanticsNodes().isNotEmpty() }
  }

  @Test
  fun `its name, photos and members are shown above the photos, which open with the album`() {
    show()
    compose.onNodeWithTag("album-header").assertIsDisplayed()
    compose.onAllNodesWithTag("tile:0").assertCountEquals(1)
    compose.onNodeWithTag("tile:1").performClick()
    assertEquals(listOf(RemoteId(1, 2) to alps), photos)
    assertEquals(TimelineScope.Album(alps), timelines.opened.single())
  }

  @Test
  fun `search looks among the album's photos, and is not offered offline`() {
    show()
    compose.onNodeWithTag("album-search").performClick()
    assertEquals(listOf(Triple(alps, null, "Alps")), searched)
  }

  @Test
  fun `offline there is no search of the album`() {
    show(online = false)
    compose.onAllNodesWithTag("album-search").assertCountEquals(0)
  }

  @Test
  fun `where the viewer does not open yet, a tap on a photo does nothing`() {
    show(viewer = false)
    compose.onNodeWithTag("tile:1").performClick()
    assertEquals(emptyList<Any>(), photos)
  }

  @Test
  fun `the owner has every entry`() {
    show()
    assertEquals(setOf("menu-edit", "menu-add-photos", "menu-add-users", "menu-order", "menu-link", "menu-pin", "menu-options", "menu-link-space", "menu-delete"), menu())
  }

  @Test
  fun `an editor adds photos, edits where the server lets editors, and leaves`() {
    show(AlbumRole.Editor)
    assertEquals(setOf("menu-edit", "menu-add-photos", "menu-options", "menu-leave"), menu())
  }

  @Test
  fun `an editor on a server that does not let editors edit does not`() {
    show(AlbumRole.Editor, capabilities = Capabilities(de.opennoodle.gallery.core.model.Capability.entries.toSet() - de.opennoodle.gallery.core.model.Capability.AlbumEditors, true))
    assertEquals(setOf("menu-add-photos", "menu-options", "menu-leave"), menu())
  }

  @Test
  fun `a viewer looks, and leaves`() {
    show(AlbumRole.Viewer)
    assertEquals(setOf("menu-options", "menu-leave"), menu())
  }

  // Pinning (specs/2026-12-15-native-album-pinning-design.md): the owner, from feature level 4.

  private val belowLevel4 = Capabilities(de.opennoodle.gallery.core.model.Capability.entries.toSet() - de.opennoodle.gallery.core.model.Capability.AlbumPinning, true)

  /** Editors and viewers at level 4 are the exact sets above; below it the owner has none either (CollectionPolicyTest has every role). */
  @Test
  fun `the owner of an album on a server below feature level 4 has no pinning`() {
    show(capabilities = belowLevel4)
    assertEquals(setOf("menu-edit", "menu-add-photos", "menu-add-users", "menu-order", "menu-link", "menu-options", "menu-link-space", "menu-delete"), menu())
  }

  @Test
  fun `Pin album sits just above Options, and pins`() {
    show()
    menu()
    val pin = compose.onNodeWithTag("menu-pin").getBoundsInRoot()
    val options = compose.onNodeWithTag("menu-options").getBoundsInRoot()
    assertEquals(pin.bottom, options.top)
    compose.onNodeWithText("Pin album").performClick()
    compose.waitForIdle()
    assertEquals(listOf<CollectionChange>(CollectionChange.EditAlbum(alps, isPinned = true)), collections.changes)
  }

  @Test
  fun `a pinned album offers Unpin album, which unpins`() {
    show(pinned = true)
    menu()
    compose.onNodeWithText("Unpin album").performClick()
    compose.waitForIdle()
    assertEquals(listOf<CollectionChange>(CollectionChange.EditAlbum(alps, isPinned = false)), collections.changes)
  }

  @Test
  fun `a pin that fails says the album could not be updated`() {
    collections.answer = { CollectionResult(AppError.Unreachable) }
    show()
    menu()
    compose.onNodeWithTag("menu-pin").performClick()
    compose.onNodeWithText("Unable to update album info").assertIsDisplayed()
  }

  @Test
  fun `offline, pinning is shown and does nothing`() {
    show(online = false)
    menu()
    compose.onNodeWithTag("menu-pin").assertIsNotEnabled()
    compose.onNodeWithTag("menu-pin").performClick()
    assertEquals(emptyList<CollectionChange>(), collections.changes)
  }

  @Test
  fun `offline, what needs the server is shown and does nothing`() {
    show(online = false)
    menu()
    compose.onNodeWithTag("menu-delete").assertIsNotEnabled()
    compose.onNodeWithTag("menu-delete").performClick()
    compose.onAllNodesWithTag("confirm").assertCountEquals(0)
    assertEquals(emptyList<CollectionChange>(), collections.changes)
  }

  @Test
  fun `activity is there where the album is shared and its owner lets people respond`() {
    show()
    compose.onNodeWithTag("album-activity").performClick()
    assertEquals(listOf<Route>(Route.AlbumActivity(alps)), opened)
  }

  @Test
  fun `no activity where its owner turned it off`() {
    show(activity = false)
    compose.onAllNodesWithTag("album-activity").assertCountEquals(0)
  }

  @Test
  fun `deleting asks, then deletes and leaves the page`() {
    show()
    menu()
    compose.onNodeWithTag("menu-delete").performClick()
    compose.onNodeWithText("If this album is shared", substring = true).assertIsDisplayed()
    compose.onNodeWithTag("confirm").performClick()
    compose.waitForIdle()
    assertEquals(listOf<CollectionChange>(CollectionChange.DeleteAlbum(alps)), collections.changes)
    assertEquals(1, left)
  }

  @Test
  fun `editing changes name and description`() {
    show()
    menu()
    compose.onNodeWithTag("menu-edit").performClick()
    compose.onNodeWithTag("name").performTextReplacement("Alps 2026")
    compose.onNodeWithTag("description").performTextReplacement("snow")
    compose.onNodeWithTag("confirm").performClick()
    compose.waitForIdle()
    assertEquals(listOf<CollectionChange>(CollectionChange.EditAlbum(alps, name = "Alps 2026", description = "snow")), collections.changes)
  }

  @Test
  fun `a blank name cannot be saved`() {
    show()
    menu()
    compose.onNodeWithTag("menu-edit").performClick()
    compose.onNodeWithTag("name").performTextReplacement("  ")
    compose.onNodeWithTag("confirm").assertIsNotEnabled()
  }

  @Test
  fun `the order turns round, and share opens a new link of the album`() {
    show()
    menu()
    compose.onNodeWithTag("menu-order").performClick()
    compose.waitForIdle()
    assertEquals(listOf<CollectionChange>(CollectionChange.EditAlbum(alps, order = AlbumOrder.OldestFirst)), collections.changes)
    menu()
    compose.onNodeWithTag("menu-link").performClick()
    assertEquals(listOf<Route>(Route.NewLink(LinkSource.Album(alps))), opened)
  }

  @Test
  fun `the owner removes selected photos, and one photo becomes the cover`() {
    show()
    compose.onNodeWithTag("tile:0").performTouchInput { longClick() }
    compose.onNodeWithText("1 selected").assertIsDisplayed()
    compose.onNodeWithTag("bar-cover").performClick()
    compose.waitForIdle()
    assertEquals(listOf<Mutation>(Mutation.SetAlbumCover(alps, RemoteId(1, 1))), mutations.asked)
    compose.onNodeWithTag("tile:0").performTouchInput { longClick() }
    compose.onNodeWithTag("tile:2").performClick()
    compose.onAllNodesWithTag("bar-cover").assertCountEquals(0)
    compose.onNodeWithTag("bar-remove").performClick()
    compose.waitForIdle()
    assertEquals(Mutation.RemoveFromAlbum(alps, listOf(RemoteId(1, 1), RemoteId(1, 3))), mutations.asked.last())
  }

  /**
   * The album's own selection bar has the Search item App lends, which keeps the selection; while the album
   * is searched the bar gives way to the one the search stands above its field. Without the item lent (read-only, a picker) none.
   */
  @Test
  fun `the album's selection bar searches with the selection, and gives way while the album is searched`() {
    var searches = 0
    var above by androidx.compose.runtime.mutableStateOf(false)
    show(selectionSearch = { searches++ }, aboveField = { above })
    compose.onNodeWithTag("tile:0").performTouchInput { longClick() }
    compose.onNodeWithTag("tile:1").performClick()
    compose.onNodeWithTag("selection-search").performClick()
    assertEquals(1, searches)
    compose.onNodeWithText("2 selected").assertIsDisplayed()
    compose.runOnIdle { above = true }
    compose.onAllNodesWithTag("selection-bar").assertCountEquals(0)
    compose.onNodeWithText("2 selected").assertIsDisplayed()
    compose.runOnIdle { above = false }
    compose.onNodeWithTag("selection-bar").assertIsDisplayed()
  }

  @Test
  fun `without the search's item lent the album's bar has none`() {
    show()
    compose.onNodeWithTag("tile:0").performTouchInput { longClick() }
    compose.onNodeWithTag("selection-bar").assertIsDisplayed()
    compose.onAllNodesWithTag("selection-search").assertCountEquals(0)
  }

  @Test
  fun `one who is not the owner has no remove and no cover`() {
    show(AlbumRole.Editor)
    compose.onNodeWithTag("tile:0").performTouchInput { longClick() }
    compose.onNodeWithTag("bar-add-to").assertIsDisplayed()
    compose.onAllNodesWithTag("bar-remove").assertCountEquals(0)
    compose.onAllNodesWithTag("bar-cover").assertCountEquals(0)
  }

  @Test
  fun `an album that is gone says so`() {
    collections.showAlbum(null, alps)
    compose.setContent {
      Window {
        val scope = rememberCoroutineScope()
        val model = androidx.compose.runtime.remember { AlbumModel(scope, collections, mutations, timelines, MutableStateFlow(context()), alps) }
        AlbumPage(model, collections, PlainGrid, NoPictures, CollectionHooks({})) { left++ }
      }
    }
    compose.onNodeWithTag("album-gone").assertIsDisplayed()
  }

  @Test
  fun `an album that is not here before a sync came is on its way, after it gone`() {
    val synced = MutableStateFlow(false)
    collections.showAlbum(null, alps)
    compose.setContent {
      Window {
        val scope = rememberCoroutineScope()
        val model = androidx.compose.runtime.remember { AlbumModel(scope, collections, mutations, timelines, MutableStateFlow(context()), alps, synced = synced) }
        AlbumPage(model, collections, PlainGrid, NoPictures, CollectionHooks({})) { left++ }
      }
    }
    compose.onAllNodesWithTag("album-gone").assertCountEquals(0)
    collections.showAlbum(details(album("Alps"), "me" to AlbumRole.Owner))
    compose.onNodeWithTag("album-header").assertIsDisplayed()
    collections.showAlbum(null, alps)
    synced.value = true
    compose.onNodeWithTag("album-gone").assertIsDisplayed()
  }

  @Test
  fun `an empty album offers to add photos to who may`() {
    timelines.states[TimelineScope.Album(alps)] = MutableStateFlow(TimelineState.Ready(FakeTimelines.snapshot(0)))
    show()
    compose.onNodeWithTag("empty-add").performClick()
    assertEquals(listOf<Route>(Route.AddPhotos(album = alps)), opened)
    assertTrue(compose.onAllNodesWithTag("grouping").fetchSemanticsNodes().isEmpty())
  }

  @Test
  fun `a viewer sees, opens, adds and removes their own tags`() {
    collections.albumTags.set(listOf(tag("Trips/Ski", "Alps"), tag("Home")))
    show(role = AlbumRole.Viewer, tags = true)
    compose.onNodeWithTag("tag-Trips/Ski").performClick()
    assertEquals(listOf("Trips/Ski"), tapped)
    compose.onNodeWithTag("untag-Trips/Ski").performClick()
    compose.onNodeWithTag("album-add-tag").performClick()
    compose.onNodeWithText("pick from [Home, Trips/Ski], not 1").performClick()
    compose.waitForIdle()
    assertEquals(listOf(CollectionChange.TagAlbum(alps, remove = setOf(id("Trips/Ski"))), CollectionChange.TagAlbum(alps, setOf(id("Home")), setOf("New"))), collections.changes)
  }

  @Test
  fun `an album without tags has them in its menu only, and nowhere with tags turned off`() {
    collections.albumTags.set(listOf(tag("Home")))
    show(tags = true)
    compose.onAllNodesWithTag("album-tags").assertCountEquals(0)
    compose.onNodeWithTag("album-menu").performClick()
    compose.onNodeWithTag("menu-tag").performClick()
    compose.onNodeWithTag("picker").assertIsDisplayed()
  }

  @Test
  fun `with tags turned off an album has none`() {
    collections.albumTags.set(listOf(tag("Home", "Alps")))
    show()
    compose.onAllNodesWithTag("album-tags").assertCountEquals(0)
    compose.onNodeWithTag("album-menu").performClick()
    compose.onAllNodesWithTag("menu-tag").assertCountEquals(0)
  }
}
