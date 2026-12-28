package de.opennoodle.gallery.feature.library

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.search.ListQuery
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.ui.design.shell.LocalPageDock
import de.opennoodle.gallery.ui.design.shell.PageDock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** `local_album.page.dart`: the phone's albums, backed up or not, without a server. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class DeviceAlbumsPageTest {
  @get:Rule val compose = createComposeRule()

  private fun album(bucket: String, name: String?, count: Int, camera: Boolean = false, selection: AlbumSelection = AlbumSelection.None) =
    DeviceAlbum(DeviceAlbumId("external_primary", bucket), name, camera, count, null, null, selection, true)

  private val albums = MutableStateFlow<List<DeviceAlbum>?>(null)
  private val access = MutableStateFlow(DeviceAccess(MediaAccess.Full, true))
  private val model = LibraryModel(CoroutineScope(Job() + Dispatchers.Unconfined), FakeTimelines(), FakeSettings(), MutableStateFlow(LibraryFacts()), albums)
  private val opened = ArrayList<Route>()
  private var asked = 0
  private val search = ListSearch()

  private fun show() {
    compose.setContent { Window { DeviceAlbumsPage(model, access, DrawnPictures(), { opened += it }, { asked++ }, {}, search) } }
    compose.waitForIdle()
  }

  @Test
  fun `it stands over the dock, whose Search searches it`() {
    val dock = PageDock()
    compose.setContent { CompositionLocalProvider(LocalPageDock provides dock) { Window { DeviceAlbumsPage(model, access, DrawnPictures(), { opened += it }, { asked++ }, {}, search) } } }
    compose.waitForIdle()
    assertTrue(dock.wanted)
  }

  @Test
  fun `the camera first, then by name, those without photos left out, the chosen and the others alike`() {
    albums.value = listOf(
      album("w", "WhatsApp", 4, selection = AlbumSelection.Excluded), album("d", "downloads", 2), album("e", "Empty", 0, selection = AlbumSelection.Selected),
      album("c", "Camera", 9, camera = true), album("n", null, 1),
    )
    show()
    val shown = compose.onNodeWithTag("device-album-grid").onChildren().fetchSemanticsNodes().map { it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { null } }
    assertEquals(listOf("device-album:c", "device-album:d", "device-album:w", "device-album:n"), shown)
    compose.onNodeWithTag("device-album:w").performClick()
    assertEquals(listOf<Route>(Route.DeviceAlbum("external_primary", "w")), opened)
  }

  @Test
  fun `a search narrows them by the name each shows`() {
    albums.value = listOf(album("w", "WhatsApp", 4), album("c", "Camera", 9, camera = true), album("n", null, 1))
    show()
    fun shown() = compose.onNodeWithTag("device-album-grid").onChildren().fetchSemanticsNodes().map { it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { null } }
    search.follow(SearchedList.DeviceAlbums)
    search.set(ListQuery("whatsap"))
    compose.waitForIdle()
    assertEquals(listOf("device-album:w"), shown())
    search.set(ListQuery("this device"))
    compose.waitForIdle()
    assertEquals(listOf("device-album:n"), shown())
    search.set(ListQuery("xyz"))
    compose.onNodeWithText("No albums found").assertIsDisplayed()
  }

  @Test
  fun `without access to the phone's photos it asks for it`() {
    access.value = DeviceAccess.None
    albums.value = emptyList()
    show()
    compose.onNodeWithTag("grant").performClick()
    assertEquals(1, asked)
  }

  @Test
  fun `a phone without photos says so`() {
    albums.value = listOf(album("e", "Empty", 0))
    show()
    compose.onNodeWithText("No albums found").assertIsDisplayed()
  }
}
