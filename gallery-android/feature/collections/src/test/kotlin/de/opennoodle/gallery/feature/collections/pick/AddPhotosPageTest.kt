package de.opennoodle.gallery.feature.collections.pick

import androidx.activity.ComponentActivity
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AddResult
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.SpacePick
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.feature.collections.FakeCollections
import de.opennoodle.gallery.feature.collections.FakeTimelines
import de.opennoodle.gallery.feature.collections.PlainGrid
import de.opennoodle.gallery.feature.collections.Window
import de.opennoodle.gallery.feature.collections.context
import de.opennoodle.gallery.feature.collections.id
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** `drift_asset_selection_timeline_page_test.dart` and appendix A: what is in the album already is locked; a space takes the viewer's own. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w800dp-h1280dp-mdpi")
class AddPhotosPageTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val collections = FakeCollections()
  private val done = ArrayList<String>()
  private var left = 0

  private fun show(target: CollectionTarget, owner: String = "me", pick: SpacePick = SpacePick.AllOrNothing) {
    val timelines = FakeTimelines(photos = 4, owner = owner)
    compose.setContent {
      Window {
        val scope = rememberCoroutineScope()
        val model = remember { AddPhotosModel(scope, collections, timelines, target) }
        // App lends the selection bar's Search to every page: a picker offers none (search spec 4.7, table 4).
        androidx.compose.runtime.CompositionLocalProvider(de.opennoodle.gallery.ui.design.shell.LocalSelectionSearch provides { error("no search from a picker") }) {
          AddPhotosPage(model, PlainGrid, context(), pick, { left++ }) { done += it }
        }
      }
    }
    compose.waitForIdle()
    assertEquals(TimelineScope.Main(LibraryView.Both), timelines.opened.single())
  }

  @Test
  fun `photos already in the album stay selected and are not added again`() {
    collections.locked = setOf(RowKey(0, 1))
    show(CollectionTarget.Album(id("Alps")))
    compose.onNodeWithTag("tile:2").performClick()
    compose.onNodeWithTag("tile:0").performClick()
    compose.onAllNodesWithTag("selection-search").assertCountEquals(0)
    compose.onNodeWithTag("add-photos-done").performClick()
    compose.waitForIdle()
    assertEquals(listOf(RemoteId(1, 3)), collections.added.single().second.map { it.remote })
    assertEquals(listOf("Added 1 asset to the album"), done)
  }

  @Test
  fun `some refused by the server still close the picker, and it says how many went`() {
    // An own photo and one a space shares: the server adds the first and says no_permission for the second.
    collections.addAnswer = { _, photos ->
      val ids = photos.mapNotNull { it.remote }
      AddResult(ids.take(1), emptyList(), emptyList(), ids.drop(1).associateWith { AppError.Forbidden }, emptyList())
    }
    show(CollectionTarget.Album(id("Alps")))
    compose.onNodeWithTag("tile:0").performClick()
    compose.onNodeWithTag("tile:1").performClick()
    compose.onNodeWithTag("add-photos-done").performClick()
    compose.waitForIdle()
    assertEquals(listOf("Added 1 out of 2 assets to the album"), done)
  }

  @Test
  fun `all refused keeps the picker open and says they cannot be added`() {
    collections.addAnswer = { _, photos -> AddResult(emptyList(), emptyList(), emptyList(), photos.mapNotNull { it.remote }.associateWith { AppError.Forbidden }, emptyList()) }
    show(CollectionTarget.Album(id("Alps")))
    compose.onNodeWithTag("tile:0").performClick()
    compose.onNodeWithTag("add-photos-done").performClick()
    compose.waitForIdle()
    assertEquals(emptyList<String>(), done)
    compose.onNodeWithText("Asset cannot be added to the album").assertExists()
  }

  @Test
  fun `others' photos go into no space, as in the Flutter app`() {
    show(CollectionTarget.Space(id("Family")), owner = "ben")
    compose.onNodeWithTag("tile:0").performTouchInput { longClick() }
    compose.onNodeWithTag("add-photos-done").assertIsNotEnabled()
    compose.onNodeWithText("Your selection includes photos owned by other members", substring = true).assertExists()
  }

  @Test
  fun `the viewer's own go into a space, and it says how many`() {
    show(CollectionTarget.Space(id("Family")))
    compose.onNodeWithTag("tile:0").performTouchInput { longClick() }
    compose.onNodeWithTag("tile:1").performClick()
    compose.onNodeWithTag("add-photos-done").performClick()
    compose.waitForIdle()
    assertEquals(CollectionTarget.Space(id("Family")), collections.added.single().first)
    assertEquals(listOf("Added 2 assets to space"), done)
  }
}
