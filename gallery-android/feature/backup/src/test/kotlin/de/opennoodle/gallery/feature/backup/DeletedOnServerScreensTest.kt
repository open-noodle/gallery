package de.opennoodle.gallery.feature.backup

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.DeletedOnServer
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RowKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The card of photos deleted on the server, still on this phone, and its page (owner, 2026-12-06). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class DeletedOnServerScreensTest {
  @get:Rule val compose = createComposeRule()

  private val done = mutableListOf<String>()

  private fun key(i: Long) = DeviceKey("external_primary", "v", i)

  private val photos = listOf(
    DeletedOnServer(key(1), RowKey(0, 1), "gone.jpg", 0, ByteArray(20), false, isInTrash = false),
    DeletedOnServer(key(2), RowKey(0, 2), "trashed.jpg", 0, ByteArray(20), false, isInTrash = true),
  )

  private val actions = object : DeletedOnServerActions {
    override suspend fun load() = photos
    override fun delete(chosen: Set<DeviceKey>?) { done += "delete ${chosen?.map { it.id }?.sorted()}" }
    override fun keep(chosen: Set<DeviceKey>?) { done += "keep ${chosen?.map { it.id }?.sorted()}" }
    override fun back() { done += "back" }
  }

  private val status = object : StatusActions {
    override fun open(part: BackupPart) { done += "open $part" }
    override fun remedy(remedy: Remedy) = Unit
    override fun fix(problem: Problem) = Unit
    override fun back() = Unit
    override val deletedOnServer get() = actions
  }

  private fun situation(count: Int): Situation {
    val base = States.getValue("done").first
    val status = checkNotNull(base.status)
    return base.copy(status = status.copy(totals = checkNotNull(status.totals).copy(deletedOnServer = count, heldForAnswer = 1)))
  }

  private fun card(count: Int) {
    compose.setContent { Window { BackupScreen(StatusState(situation(count)), status) } }
    compose.waitForIdle()
  }

  private fun node(tag: String) = compose.onNodeWithTag(tag)

  @Test
  fun `the card counts them and leads to deleting, keeping, or the list`() {
    card(2)
    node("body").performScrollToNode(hasTestTag("deleted-on-server"))
    compose.onNodeWithText("2 photos deleted on your server are still on this device").assertIsDisplayed()
    node("deleted-on-server-delete").performClick()
    node("deleted-on-server-keep").performClick()
    node("deleted-on-server-see").performClick()
    assertEquals(listOf("delete null", "keep null", "open DeletedOnServer"), done)
  }

  @Test
  fun `without any there is no card`() {
    card(0)
    // The list builds only what is on screen, so its keys are asked, not the nodes it has drawn.
    node("body").performScrollToKey("groups")
    assertThrows(IllegalArgumentException::class.java) { node("body").performScrollToKey("deleted-on-server") }
  }

  @Test
  fun `the page lists them, all chosen, says which are only in the trash, and acts on what is chosen`() {
    compose.setContent { Window { DeletedOnServerScreen(DeletedOnServerState(2, away = false), actions) } }
    compose.waitForIdle()
    compose.onNodeWithText("Deleted for good on your server").assertIsDisplayed()
    compose.onNodeWithText("In the server's trash").assertIsDisplayed()
    node("delete-chosen").performClick()
    node("deleted:trashed.jpg").performClick()
    node("keep-chosen").performClick()
    assertEquals(listOf("delete [1, 2]", "keep [1]"), done)
  }

  @Test
  fun `offline nothing is deleted, but they can be kept`() {
    compose.setContent { Window { DeletedOnServerScreen(DeletedOnServerState(2, away = true), actions) } }
    compose.waitForIdle()
    node("delete-chosen").assertIsNotEnabled()
    node("keep-chosen").assertIsEnabled()
    node("offline").assertIsDisplayed()
  }
}
