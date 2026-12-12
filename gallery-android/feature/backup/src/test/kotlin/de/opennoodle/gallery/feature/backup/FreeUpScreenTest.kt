package de.opennoodle.gallery.feature.backup

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.FreeUpKeep
import de.opennoodle.gallery.core.api.FreeUpOutcome
import de.opennoodle.gallery.core.api.FreeUpPhoto
import de.opennoodle.gallery.core.api.FreeUpScan
import de.opennoodle.gallery.core.api.FreeUpSettings
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RowKey
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Free up space's page and its preview (`free_up_space_settings.dart`, `cleanup_preview_page_test.dart`). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class FreeUpScreenTest {
  @get:Rule val compose = createComposeRule()

  private val done = mutableListOf<String>()

  private val actions = object : FreeUpActions {
    override fun keep(days: Int) { done += "keep $days" }
    override fun pick(date: Long) { done += "pick" }
    override fun keepFavorites(on: Boolean) { done += "favorites $on" }
    override fun keepType(type: FreeUpKeep) { done += "type $type" }
    override fun toggleAlbum(album: DeviceAlbum) { done += "album ${album.name}" }
    override fun scan() { done += "scan" }
    override fun remove() { done += "remove" }
    override fun again() { done += "again" }
    override fun preview() { done += "preview" }
    override fun back() { done += "back" }
  }

  private fun photo(id: Long) = FreeUpPhoto(DeviceKey("external_primary", "v1", id), RowKey(0, id), "p$id.jpg", 0, 1_000_000, id % 2 == 0L)

  private val albums = listOf("Camera", "WhatsApp Images").map { DeviceAlbum(DeviceAlbumId("external_primary", it), it, it == "Camera", 3, null, null, AlbumSelection.None, true) }

  private fun page(stage: FreeUpStage, settings: FreeUpSettings = FreeUpSettings(cutoffDays = 30), away: Boolean = false) {
    compose.setContent { Window { FreeUpScreen(FreeUpPageState(settings, settings.cutoffDays?.takeIf { it in FreeUpModel.PRESETS }, stage, albums, away), actions) } }
    compose.waitForIdle()
  }

  private fun node(tag: String) = compose.onNodeWithTag(tag)

  private fun show(tag: String) = node("free-up").performScrollToNode(hasTestTag(tag))

  @Test
  fun `without a cutoff nothing can be scanned, and a preset chooses one`() {
    page(FreeUpStage.Choosing, FreeUpSettings())
    show("free-up-scan")
    node("free-up-scan").assertIsNotEnabled()
    compose.onNodeWithText("Select cutoff date").assertIsDisplayed()
    show("preset:365")
    compose.onNodeWithText("1 year").assertIsDisplayed()
    node("preset:365").performClick()
    assertEquals(listOf("keep 365"), done)
  }

  /** A custom cutoff names its day, not a count of days back: today read "0 days" (owner's phone, 2026-12-06). */
  @Test
  fun `a custom cutoff shows the date it falls on`() {
    page(FreeUpStage.Choosing, FreeUpSettings(cutoffDays = 0))
    show("custom-date")
    node("custom-date").assertIsSelected()
    val today = java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.LONG).format(java.time.LocalDate.now())
    compose.onNodeWithText(today, substring = true).assertExists()
    compose.onNodeWithText("0 days").assertDoesNotExist()
  }

  @Test
  fun `the chosen preset, the kept type and favorites show, and each choice is passed on`() {
    page(FreeUpStage.Choosing, FreeUpSettings(keep = FreeUpKeep.Photos, keptAlbums = setOf(DeviceAlbumId("external_primary", "WhatsApp Images")), cutoffDays = 90))
    node("preset:90").assertIsSelected()
    show("keep:Photos")
    node("keep:Photos").assertIsSelected()
    compose.onNodeWithText("Free Up Space will keep all photos on this device.").assertExists()
    compose.onNodeWithText("Keeping 1 album").assertIsDisplayed()
    show("keep:Videos")
    node("keep:Videos").performClick()
    show("keep-favorites")
    node("keep-favorites").performClick()
    show("free-up-scan")
    node("free-up-scan").assertIsEnabled().performClick()
    assertEquals(listOf("type Videos", "favorites false", "scan"), done)
  }

  @Test
  fun `kept albums are chosen in a sheet`() {
    page(FreeUpStage.Choosing)
    show("keep-albums")
    node("keep-albums").performClick()
    compose.waitForIdle()
    node("keep-album:WhatsApp Images").performClick()
    assertEquals(listOf("album WhatsApp Images"), done)
  }

  @Test
  fun `what was found is counted with its size, previewed, and removed only after the question`() {
    page(FreeUpStage.Found(FreeUpScan(listOf(photo(1), photo(2)), notOnServer = 3)))
    show("free-up-remove")
    compose.onNodeWithText("2 photos can go, 2.0 MB").assertIsDisplayed()
    compose.onNodeWithText("3 photos are not on your server yet and stay").assertIsDisplayed()
    node("free-up-preview").performClick()
    node("free-up-remove").performClick()
    compose.onNodeWithText("2 photos go to this phone's trash. What your server has stays there.").assertIsDisplayed()
    assertEquals(listOf("preview"), done)
    compose.onNodeWithText("Delete").performClick()
    assertEquals(listOf("preview", "remove"), done)
  }

  @Test
  fun `before a complete sync it says it is checking, and finding nothing says so`() {
    page(FreeUpStage.Found(null))
    compose.onNodeWithText("Checking what your server already has").assertExists()
    assertEquals(0, compose.onAllNodesWithTag("free-up-remove").fetchSemanticsNodes().size)
  }

  @Test
  fun `offline nothing is removed`() {
    page(FreeUpStage.Found(FreeUpScan(listOf(photo(1)))), away = true)
    show("free-up-remove")
    node("free-up-remove").assertIsNotEnabled()
    node("offline").assertIsDisplayed()
  }

  @Test
  fun `the result says how many went, how much they took, what stayed and how to empty the phone's trash`() {
    page(FreeUpStage.Done(FreeUpOutcome(deleted = 3, bytes = 3_000_000, kept = 1), notOnServer = 0))
    show("free-up-again")
    compose.onNodeWithText("3 photos moved to this phone's trash, 3.0 MB").assertIsDisplayed()
    compose.onNodeWithText("1 stays on this phone").assertIsDisplayed()
    compose.onNodeWithText("To fully reclaim storage space, open the system gallery app and empty the trash").assertExists()
    node("free-up-again").performClick()
    assertEquals(listOf("scan"), done)
  }

  @Test
  fun `cleanup preview shows every photo that would go, read-only`() {
    val photos = (1L..5L).map(::photo)
    compose.setContent { Window { FreeUpPreviewScreen(photos, { done += "back" }) } }
    compose.waitForIdle()
    compose.onNodeWithText("5 photos to go").assertIsDisplayed()
    for (photo in photos) node("preview:${photo.name}").assertExists()
    node("preview:p1.jpg").performClick()
    assertEquals(emptyList<String>(), done)
  }
}
