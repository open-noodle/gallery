package de.opennoodle.gallery.feature.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.CollectionUser
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.Partner
import de.opennoodle.gallery.core.api.Partners
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.ui.design.components.LibraryRow
import de.opennoodle.gallery.ui.design.components.LibraryRows
import de.opennoodle.gallery.ui.design.shell.DockFold
import de.opennoodle.gallery.ui.design.shell.ShellRoom
import de.opennoodle.gallery.ui.design.shell.TabHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Library and its pages in light, dark, right to left, at 200% and on wider windows. `-Pgallery.recordPictures` draws them anew. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class PicturesTest {
  @get:Rule val compose = createComposeRule()

  private val gallery = Capabilities(setOf(Capability.SharedSpaces, Capability.Trash), loaded = true)
  private val facts = MutableStateFlow(LibraryFacts(gallery, isOnline = true, trashDays = 30))
  private val timelines = FakeTimelines()
  private val settings = FakeSettings()
  private val albums = MutableStateFlow<List<DeviceAlbum>?>(
    listOf(
      DeviceAlbum(DeviceAlbumId("v", "cam"), "Camera", true, 1840, null, null, AlbumSelection.Selected, true),
      DeviceAlbum(DeviceAlbumId("v", "shots"), "Screenshots", false, 312, null, null, AlbumSelection.None, true),
      DeviceAlbum(DeviceAlbumId("v", "wa"), "WhatsApp Images of the family and of everybody else", false, 77, null, null, AlbumSelection.None, true),
    ),
  )
  private val partners = MutableStateFlow(Partners(emptyList(), listOf(Partner(CollectionUser(id("zoe"), "Zoe", "zoe@example.org", "primary", false, 0), true))))
  private val model = LibraryModel(CoroutineScope(Job() + Dispatchers.Unconfined), timelines, settings, facts, albums, partners)

  /** As another slice's shelf would be: a title and something. */
  private val people = LibraryShelf { _ ->
    Column {
      ShelfTitle("People", action = "All")
      Row(Modifier.padding(horizontal = 14.dp)) {
        repeat(5) { Surface(Modifier.padding(4.dp).size(76.dp), CircleShape, MaterialTheme.colorScheme.secondaryContainer) { } }
      }
    }
  }
  private val quiet = LibraryRows {
    listOf(
      LibraryRow("library:links", Route.SharedLinks, "Shared links", detail = "4") { },
      LibraryRow("library:folders", Route.SharedLinks, "Folders", needsServer = true) { },
    )
  }

  private fun everything(photos: Int = 1234) {
    for (list in PhotoList.entries) timelines.lists[list.scope] = TimelineState.Ready(snapshot(photos))
  }

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(name: String, size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", content: @Composable () -> Unit) {
    compose.setContent { Window(size, dark, fontScale, language, content) }
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  private fun host(tabs: List<Tab> = listOf(Tab.Photos, Tab.Spaces, Tab.Library)) = TabHost(Tab.Library, DockFold(1f)).apply {
    room = ShellRoom(96.dp, 120.dp)
    isShown = true
    policy = Policy()
    this.tabs = tabs
  }

  @Composable
  private fun Library(tabs: List<Tab> = listOf(Tab.Photos, Tab.Spaces, Tab.Library)) {
    val slots = LibrarySlots(
      people = people,
      rows = listOf(listRows(model, PhotoList.RecentlyTaken, PhotoList.Archive), listRows(model, PhotoList.Trash), quiet, deviceRow(model)),
    )
    LibraryPage(host(tabs), model, DrawnPictures(), slots)
  }

  private fun pinned() = settings.change {
    it.copy(libraryPins = Pins.write(listOf(Route.Photos(PhotoList.Favorites), Route.Partner(id("zoe")), Route.DeviceAlbum("v", "cam"), Route.Photos(PhotoList.Trash))))
  }

  @Test fun library() {
    everything()
    pinned()
    picture("library") { Library() }
  }

  @Test fun `library dark`() {
    everything()
    pinned()
    picture("library-dark", dark = true) { Library() }
  }

  @Test fun `library right to left`() {
    everything()
    pinned()
    picture("library-rtl", language = "ar") { Library() }
  }

  @Test fun `library at 200 percent`() {
    everything()
    pinned()
    picture("library-200", fontScale = 2f) { Library() }
  }

  @Test fun `library on a tablet`() {
    everything()
    pinned()
    picture("library-tablet", Tablet) { Library(listOf(Tab.Photos, Tab.Albums, Tab.Spaces, Tab.Library)) }
  }

  @Test fun `library lying`() {
    everything()
    picture("library-landscape", PhoneLying) { Library() }
  }

  @Test fun `library loading`() = picture("library-loading") { Library() }

  @Test fun `library of a new account, offline`() {
    everything(0)
    facts.value = LibraryFacts(gallery, isOnline = false, trashDays = 30)
    albums.value = emptyList()
    picture("library-empty-offline") { Library() }
  }

  @Test fun `the phone's albums`() =
    picture("device-albums") { DeviceAlbumsPage(model, MutableStateFlow(DeviceAccess(MediaAccess.Full, true)), DrawnPictures(), {}, {}, {}) }

  @Test fun `the phone's albums without access`() =
    picture("device-albums-no-access", dark = true) { DeviceAlbumsPage(model, MutableStateFlow(DeviceAccess.None), DrawnPictures(), {}, {}, {}) }

  @Test fun `an empty trash`() {
    timelines.lists[PhotoList.Trash.scope] = TimelineState.Ready(snapshot(0))
    picture("trash-empty") { ListPage(PhotoList.Trash, ListPageModel(timelines, PhotoList.Trash.scope), pagePictures(), ListPageContext(trashDays = 30), {}) }
  }

  @Test fun `the trash, dark, right to left`() {
    timelines.lists[PhotoList.Trash.scope] = TimelineState.Ready(snapshot(40))
    picture("trash-rtl-dark", dark = true, language = "ar") {
      ListPage(PhotoList.Trash, ListPageModel(timelines, PhotoList.Trash.scope), pagePictures(), ListPageContext(trashDays = 30, trash = null), {})
    }
  }
}
