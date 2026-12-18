package de.opennoodle.gallery.feature.notifications

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.NotificationSettings
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.notifications.KindPreference
import de.opennoodle.gallery.core.rest.notifications.NoticeKind
import de.opennoodle.gallery.core.rest.notifications.NoticePreferences
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID

/** The Notifications screen (`specs/2026-12-14-mobile-notifications-design.md`, "The screen"). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w600dp-h3000dp-mdpi")
class NotificationsScreenTest {
  @get:Rule val compose = createComposeRule()

  private val done = mutableListOf<String>()
  private val actions = object : NotificationsActions {
    override fun allow() { done += "allow" }
    override fun openChannel(id: String) { done += "channel $id" }
    override fun openKind(kind: NoticeKind) { done += "kind channel ${kind.wire}" }
    override fun setKind(kind: NoticeKind, value: String) { done += "${kind.wire} $value" }
    override fun setSpace(space: RemoteId, on: Boolean) { done += "space ${space.low} $on" }
    override fun setHours(from: Int, until: Int) { done += "hours $from $until" }
    override fun setMemoryAt(minute: Int) { done += "memory at $minute" }
    override fun setBackupFailed(on: Boolean) { done += "failed $on" }
    override fun setBackupCompleted(on: Boolean) { done += "completed $on" }
    override fun setStaleNotice(on: Boolean) { done += "stale $on" }
    override fun retry() { done += "retry" }
    override fun back() { done += "back" }
  }

  private val now = LocalDateTime.parse("2026-12-14T12:00").toInstant(ZoneOffset.UTC).toEpochMilli()
  private fun space(i: Long) = RemoteId.parse(UUID(1, i).toString())!!
  private val preferences = NoticePreferences(
    listOf(
      KindPreference("spaceNewAssets", "on", listOf("on", "off"), "on"), KindPreference("spaceInvite", "on", listOf("on", "off"), "on"),
      KindPreference("memory", "weekly", listOf("daily", "weekly", "off"), "weekly"), KindPreference("cleanup", "off", listOf("on", "off"), "off"),
    ),
  )
  private val spaces = listOf(
    SpaceRow(space(1), "Family", true, null), SpaceRow(space(2), "Holidays 2026", true, now + 7 * 86_400_000L), SpaceRow(space(3), "Book club", false, null),
  )
  private val ready = NotificationsState(
    Permission.Allowed, ServerPart.Ready(preferences, spaces), NotificationSettings(), staleNotice = true,
    backupChannels = listOf(ChannelRow("backup.progress", S.backup_channel_progress)), now = now,
  )

  @Composable
  private fun Window(content: @Composable () -> Unit) = ProvideStrings(rememberStringsLoader()) {
    CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) { GalleryTheme { content() } }
  }

  private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
  private fun gone(tag: String) = compose.onAllNodesWithTag(tag).assertCountEquals(0)

  @Test
  fun `every section, and each control says what it changes`() {
    compose.setContent { Window { NotificationsScreen(ready, actions) } }
    node("permission").assertExists()
    node("hours").assertExists()
    node("kind:spaceNewAssets").assertIsOn()
    node("space:${space(1)}").assertIsOn()
    node("space:${space(2)}").assertIsOff()
    node("space:${space(3)}").assertIsOff()
    compose.onNodeWithText("Muted until", substring = true).assertExists()
    node("kind:spaceInvite").assertIsOn()
    node("memory:weekly").assertIsSelected()
    node("kind:cleanup").assertIsOff()
    node("backup-failed").assertIsOn()
    node("backup-completed").assertIsOff()
    for (tag in listOf("kind:spaceNewAssets", "space:${space(3)}", "kind:spaceInvite", "memory:daily", "kind:cleanup", "backup-failed", "backup-completed", "stale-notice", "channel:backup.progress")) {
      node(tag).performScrollTo().performClick()
    }
    assertEquals(
      listOf(
        "spaceNewAssets off", "space 3 true", "spaceInvite off", "memory daily", "cleanup on", "failed false", "completed true", "stale false", "channel backup.progress",
      ),
      done,
    )
  }

  @Test
  fun `the hours are chosen from a list of whole hours`() {
    compose.setContent { Window { NotificationsScreen(ready, actions) } }
    node("hours-from").performScrollTo().performClick()
    node("hour:7").performClick()
    node("memory-at").performScrollTo().performClick()
    node("hour:10").performClick()
    assertEquals(listOf("hours 420 1260", "memory at 600"), done)
  }

  @Test
  fun `with the master switch off each space is off and says why`() {
    val off = ready.copy(server = ServerPart.Ready(preferences.with(NoticeKind.SpaceNewAssets, "off"), spaces))
    compose.setContent { Window { NotificationsScreen(off, actions) } }
    node("space:${space(1)}").assertIsNotEnabled()
    compose.onAllNodesWithText("Turned off in Notifications").assertCountAtLeast(1)
  }

  @Test
  fun `without the permission every switch waits under the allow row`() {
    compose.setContent { Window { NotificationsScreen(ready.copy(permission = Permission.CanAsk), actions) } }
    for (tag in listOf("kind:spaceNewAssets", "space:${space(1)}", "kind:spaceInvite", "memory:weekly", "kind:cleanup", "backup-failed", "backup-completed")) {
      node(tag).performScrollTo().assertIsNotEnabled()
    }
    node("allow").performScrollTo().performClick()
    assertEquals(listOf("allow"), done)
  }

  @Test
  fun `a kind turned off in Android's settings shows off, with the way to that page`() {
    compose.setContent { Window { NotificationsScreen(ready.copy(channelsOff = setOf(NoticeKind.SpaceInvite)), actions) } }
    node("kind:spaceInvite").assertIsOff().assertIsNotEnabled()
    node("kind-channel:spaceInvite").performScrollTo().performClick()
    assertEquals(listOf("kind channel spaceInvite"), done)
  }

  @Test
  fun `an older server or stock Immich has only backup's section, and a server that failed can be asked again`() {
    var state by mutableStateOf(ready.copy(server = ServerPart.Unsupported))
    compose.setContent { Window { NotificationsScreen(state, actions) } }
    node("backup-failed").assertExists()
    for (tag in listOf("hours", "kind:spaceNewAssets", "kind:spaceInvite", "memory:weekly", "kind:cleanup")) gone(tag)
    state = ready.copy(server = ServerPart.Failed)
    compose.waitForIdle()
    node("retry").performScrollTo().performClick()
    node("backup-failed").assertIsEnabled()
    assertEquals(listOf("retry"), done)
  }

  @Test
  fun `a space's bell turns a ringing space off, and a muted or silent one on`() {
    val changes = mutableListOf<Boolean>()
    var state by mutableStateOf(BellState(on = true, mutedUntil = null, masterOn = true, now = now))
    compose.setContent { Window { SpaceBell(state, { "Dec 21" }) { changes += it } } }
    node("space-bell").performClick()
    state = state.copy(mutedUntil = now + 86_400_000L)
    compose.waitForIdle()
    node("space-bell").performClick()
    state = state.copy(on = false, mutedUntil = null)
    compose.waitForIdle()
    node("space-bell").performClick()
    assertEquals(listOf(false, true, true), changes)
    state = state.copy(masterOn = false)
    compose.waitForIdle()
    node("space-bell").assertIsNotEnabled()
  }
}

private fun androidx.compose.ui.test.SemanticsNodeInteractionCollection.assertCountAtLeast(count: Int) {
  val found = fetchSemanticsNodes().size
  check(found >= count) { "$found of at least $count" }
}
