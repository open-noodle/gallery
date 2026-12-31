package de.opennoodle.gallery.feature.collections.pick

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.api.SpacePick
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.feature.collections.FakeCollections
import de.opennoodle.gallery.feature.collections.NoPictures
import de.opennoodle.gallery.feature.collections.album
import de.opennoodle.gallery.feature.collections.context
import de.opennoodle.gallery.feature.collections.id
import de.opennoodle.gallery.feature.collections.space
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The sheet as it opens (#1607). One pixel is one dp. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-mdpi")
class AddToSheetTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val collections = FakeCollections()

  private fun list() = compose.onNodeWithTag("add-to").getBoundsInRoot().let { it.top.value to it.bottom.value }

  // Given albums and spaces that are still being read, when the sheet opens, then it has its full height at once, and neither a short
  // list nor a long one moves it.
  @Test
  fun `it opens as high as the screen, whatever there is to choose from`() {
    collections.albumList.value = null
    collections.spaceList.value = null
    compose.setContent {
      ProvideStrings(rememberStringsLoader()) {
        GalleryTheme {
          AddToSheet(listOf(AssetFacts(AssetRef(RowKey(1, 1), RemoteId(2, 1)), id("me"))), collections, context(), SpacePick.AllOrNothing, NoPictures, {}, {})
        }
      }
    }
    compose.waitForIdle()
    val open = list()
    assertEquals("from under the handle and the title", 92f, open.first, 8f)
    assertEquals("to the bottom", 899f, open.second, 1f)
    collections.spaceList.value = listOf(space("Family", SpaceRole.Editor))
    collections.albumList.value = listOf(album("Alps"))
    compose.waitForIdle()
    assertEquals("a short list", open, list())
    collections.albumList.value = List(30) { album("Album $it") }
    compose.waitForIdle()
    assertEquals("a long one", open, list())
  }
}
