package de.opennoodle.gallery.feature.shell.account

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.UnverifiedNetwork
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.account.Usage
import de.opennoodle.gallery.core.rest.connect.VersionNotice
import de.opennoodle.gallery.feature.shell.BackupBadge
import de.opennoodle.gallery.feature.shell.BackupSlot
import de.opennoodle.gallery.feature.shell.BackupTrouble
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.assertTextEquals
import org.junit.Assert.assertTrue
import de.opennoodle.gallery.feature.shell.Window
import de.opennoodle.gallery.ui.design.components.Icons
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** `app_bar_dialog.dart`, `app_bar_profile_info.dart`, `server_update_notification_test.dart`. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1400dp-h2000dp-mdpi")
class AccountSheetTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private var state by mutableStateOf(
    AccountState(
      "Anna", "anna@example.org", "pink", null, Policy(), ServerLink("https://photos.example.org", ServerState.Reachable),
      Usage("48.0 GiB", "100.0 GiB", .48f), "0.1.0 build.1", "5.11.1", null, null,
    ),
  )
  private val done = mutableListOf<String>()
  private val photo = Uri.parse("content://media/picker/1")

  private val actions = object : AccountActions {
    override fun setPicture(photo: Uri) {
      done += "picture $photo"
    }
    override fun toggleReadOnly() {
      done += "read-only"
    }
    override fun approveNetwork() {
      done += "approve"
    }
    override fun open(route: Route) {
      done += "open $route"
    }
    override fun view(link: AccountLink) {
      done += "view $link"
    }
    override fun signOut() {
      done += "sign out"
    }
  }

  /** Answers as the system's photo picker would. */
  private val picker = object : ActivityResultRegistryOwner {
    override val activityResultRegistry = object : ActivityResultRegistry() {
      override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
        done += "pick"
        dispatchResult(requestCode, photo)
      }
    }
  }

  private fun show() = compose.setContent {
    Window { CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) { AccountContent(state, actions, { done += "close" }) } }
  }

  private fun tap(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()

  private fun assertGone(tag: String) = compose.onAllNodesWithTag(tag).assertCountEquals(0)

  @Test
  fun `it says who is signed in and where`() {
    show()
    for (text in listOf("Anna", "anna@example.org", "https://photos.example.org", "0.1.0 build.1", "5.11.1", "48.0 GiB of 100.0 GiB used", "Server Online")) {
      compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
    }
    assertGone("notice:ServerOutOfDate")
    compose.onAllNodesWithText("Latest Version").assertCountEquals(0)
  }

  @Test
  fun `what is not known yet leaves no gap and no nonsense`() {
    state = state.copy(email = "", link = null, usage = null, serverVersion = null)
    show()
    assertGone("storage")
    compose.onNodeWithText("–").assertIsDisplayed()
  }

  @Test
  fun `a tap on the picture changes it from the device's photos`() {
    show()
    compose.onNodeWithTag("picture").assertContentDescriptionEquals("Set profile picture").performClick()
    assertEquals(listOf("pick", "picture $photo"), done)
    state = state.copy(pictureBusy = true)
    compose.onNodeWithTag("picture").performClick()
    assertEquals("one at a time", 2, done.size)
    state = state.copy(pictureBusy = false, pictureFailed = true)
    compose.onNodeWithText("Unable to set profile picture").assertIsDisplayed()
  }

  @Test
  fun `in read-only mode the picture stays, and holding it leaves the mode`() {
    state = state.copy(policy = Policy(readOnly = true))
    show()
    compose.onNodeWithTag("picture").assertContentDescriptionEquals("Anna").performClick()
    assertEquals(emptyList<String>(), done)
    compose.onNodeWithTag("read-only-notice").assertIsDisplayed()
    compose.onNodeWithTag("picture").performTouchInput { longClick() }
    assertEquals(listOf("read-only"), done)
  }

  @Test
  fun `the notices, and where they lead`() {
    show()
    for ((notice, text) in listOf(
      VersionNotice.ServerOutOfDate to "Server update is available", VersionNotice.AppOutOfDate to "App update is available",
      VersionNotice.Unknown to "Unable to check app or server version",
    )) {
      state = state.copy(notice = notice, latestVersion = "5.12.0")
      compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
      if (notice == VersionNotice.Unknown) assertGone("view-release") else tap("view-release")
    }
    compose.onNodeWithText("5.12.0").performScrollTo().assertIsDisplayed()
    assertEquals(listOf("view Releases", "view Releases"), done)
  }

  @Test
  fun `the entries close the sheet and open their page`() {
    show()
    tap("settings")
    tap("logs")
    tap("licenses")
    tap("documentation")
    tap("github")
    assertEquals(
      listOf("open Settings", "open Logs", "open Licenses", "view Documentation", "view GitHub").flatMap { listOf("close", it) }, done,
    )
  }

  // Given Collections out of the bar (spec 6), when the sheet is shown, then it has a Collections row that opens it; with
  // Collections in the bar, it has none.
  @Test
  fun `without Collections in the bar, the sheet leads to it`() {
    state = state.copy(collections = true)
    show()
    tap("collections")
    assertEquals(listOf("close", "open ${Route.Collections}"), done)
  }

  @Test
  fun `with Collections in the bar, the sheet has no row for it`() {
    show()
    compose.onNodeWithTag("settings").performScrollTo()
    assertGone("collections")
  }

  @Test
  fun `signing out asks first`() {
    show()
    tap("sign-out")
    compose.onNodeWithText("Are you sure you want to sign out?").assertIsDisplayed()
    compose.onNodeWithTag("other").performClick()
    assertEquals(emptyList<String>(), done)
    tap("sign-out")
    compose.onNodeWithTag("confirm").performClick()
    assertEquals(listOf("sign out"), done)
    compose.onNodeWithTag("sign-out").assertIsEnabled()
    state = state.copy(signingOut = true)
    compose.onNodeWithTag("sign-out").assertIsNotEnabled()
    state = state.copy(signingOut = false, signOutFailed = true)
    compose.onNodeWithTag("problem").performScrollTo().assertIsDisplayed()
  }

  @Test
  fun `a network that is new is settled here, and offline there is nothing to settle`() {
    state = state.copy(link = ServerLink("http://nas", ServerState.Unknown, unverifiedNetwork = UnverifiedNetwork("wifi")))
    show()
    tap("approve")
    assertEquals(listOf("approve"), done)
    state = state.copy(link = ServerLink("http://nas", ServerState.Unreachable, unverifiedNetwork = UnverifiedNetwork("wifi")))
    assertGone("approve")
    state = state.copy(link = ServerLink("http://nas", ServerState.Reachable, notThisServer = true))
    compose.onNodeWithText("Another server answers at this address").assertIsDisplayed()
    for ((link, text) in listOf(
      ServerLink("nas", ServerState.Unreachable, offline = true) to "Offline", ServerLink("nas", ServerState.Unreachable) to "Server Offline",
    )) {
      state = state.copy(link = link)
      compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
    }
  }

  @Test
  fun `rows of later slices are hidden until they are there`() {
    show()
    assertGone("backup")
    assertGone("free-up-space")
    state = state.copy(
      backup = BackupSlot(BackupBadge.Done, "Everything is backed up") { done += "backup" },
      rows = listOf(AccountRow(Icons.Server, "Free Up Space", "free-up-space", "2.1 GiB") { done += "free" }),
    )
    compose.onNodeWithText("Everything is backed up").performScrollTo().assertIsDisplayed()
    tap("backup")
    tap("free-up-space")
    assertEquals(listOf("close", "backup", "close", "free"), done)
  }

  /**
   * Given the picture's "!", when the sheet opens, then it says first what is wrong and offers what fixes it, which leads to
   * backup; once backup is fine again it says nothing of the kind.
   */
  @Test
  fun `while the picture has its sign the sheet says first what is wrong, and how to fix it`() {
    state = state.copy(backup = BackupSlot(BackupBadge.Failing, "2 photos could not be backed up", BackupTrouble("2 photos could not be backed up", "See why")) { done += "backup" })
    show()
    val notice = compose.onNodeWithTag("backup-trouble-notice", useUnmergedTree = true).getUnclippedBoundsInRoot()
    val person = compose.onNodeWithTag("picture").getUnclippedBoundsInRoot()
    assertTrue("before the person: $notice $person", notice.top < person.top)
    compose.onNodeWithTag("backup-trouble").assertTextEquals("See why").performClick()
    assertEquals(listOf("close", "backup"), done)
    state = state.copy(backup = BackupSlot(BackupBadge.Done, "Everything is backed up") { })
    compose.waitForIdle()
    assertGone("backup-trouble")
    assertGone("backup-trouble-notice")
  }

  @Test
  fun `the sheet opens over the shell and scrolls at the largest font`() {
    compose.setContent { Window(fontScale = 2f) { AccountSheet(state, actions) { done += "close" } } }
    compose.waitForIdle()
    compose.onNodeWithTag("licenses").performScrollTo().assertIsDisplayed()
  }
}
