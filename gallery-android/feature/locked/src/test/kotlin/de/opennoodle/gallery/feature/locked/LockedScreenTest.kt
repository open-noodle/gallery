package de.opennoodle.gallery.feature.locked

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.pressKey
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.ActionVerb
import de.opennoodle.gallery.core.api.DeviceDeletionSwitch
import de.opennoodle.gallery.core.api.Eligibility
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.components.LibraryRowItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h900dp-mdpi")
class LockedScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
  private var left = 0

  private fun node(tag: String) = compose.onNodeWithTag(tag)
  private fun gone(tag: String) = compose.onAllNodesWithTag(tag).assertCountEquals(0)
  private fun keys(pin: String) = pin.forEach { node("key:$it").performClick() }
  private val isSecure get() = compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

  private fun show(locked: FakeLocked = FakeLocked(scope)): FakeLocked {
    compose.setContent { Stage { LockedScreen(locked.model, PlainLockedGrid(PaintedPictures, locked.model::check), { left++ }) } }
    return locked
  }

  // The PIN

  @Test
  fun `the PIN is typed with keys of the page's own, and opens`() {
    val locked = show()
    compose.onNodeWithText("Enter your PIN code").assertIsDisplayed()
    keys("12")
    node("digits").assert(hasStateDescription("2 of 6 digits entered")).assertContentDescriptionEquals("PIN Code")
    node("erase").performClick()
    node("digits").assert(hasStateDescription("1 of 6 digits entered"))
    keys("23456")
    node("grid").assertIsDisplayed()
    gone("pin")
    assertTrue(locked.folder.isOpen.value)
  }

  @Test
  fun `a wrong one is said aloud`() {
    show()
    keys("000000")
    node("problem").assertTextEquals("Wrong PIN code")
    node("digits").assert(hasStateDescription("0 of 6 digits entered"))
    node("erase").assertIsNotEnabled()
  }

  @Test
  fun `a keyboard will do`() {
    val locked = show()
    node("pin").performKeyInput { for (key in listOf(androidx.compose.ui.input.key.Key.One, androidx.compose.ui.input.key.Key.Nine)) pressKey(key) }
    node("pin").performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Backspace) }
    node("digits").assert(hasStateDescription("1 of 6 digits entered"))
    node("pin").performKeyInput { for (key in listOf(androidx.compose.ui.input.key.Key.Two, androidx.compose.ui.input.key.Key.Three, androidx.compose.ui.input.key.Key.Four, androidx.compose.ui.input.key.Key.Five, androidx.compose.ui.input.key.Key.Six)) pressKey(key) }
    assertTrue(locked.folder.isOpen.value)
  }

  @Test
  fun `while the server thinks the keys rest`() {
    val locked = FakeLocked(scope)
    show(locked)
    locked.folder.waits = CompletableDeferred()
    keys("123456")
    node("key:1").assertIsNotEnabled()
    node("forgot").assertIsNotEnabled()
    locked.folder.waits!!.complete(Unit)
    node("grid").assertIsDisplayed()
  }

  @Test
  fun `the first time one is made`() {
    val locked = show(FakeLocked(scope, FakeFolder(pin = null)))
    compose.onNodeWithText("Setup a PIN code").assertIsDisplayed()
    gone("forgot")
    keys("111111")
    compose.onNodeWithText("Confirm new PIN code").assertIsDisplayed()
    keys("111112")
    node("problem").assertTextEquals("The PIN codes do not match")
    keys("111111111111")
    compose.onNodeWithText("Successfully setup a PIN code").assertIsDisplayed()
    assertEquals("111111", locked.folder.pin)
  }

  @Test
  fun `forgotten, the password resets it`() {
    val locked = show()
    node("forgot").performClick()
    node("do-reset").assertIsNotEnabled()
    node("password").performTextInput("wrong")
    node("do-reset").performClick()
    node("problem").assertTextEquals("Unable to reset PIN code")
    node("back").performClick()
    node("pin").assertIsDisplayed()
    node("forgot").performClick()
    node("password").performTextInput("right")
    node("do-reset").performClick()
    compose.onNodeWithText("Setup a PIN code").assertIsDisplayed()
    assertEquals(null, locked.folder.pin)
  }

  @Test
  fun `without a password there is only the administrator`() {
    show(FakeLocked(scope, FakeFolder(password = false)))
    gone("forgot")
    node("ask-admin").assertIsDisplayed()
  }

  @Test
  fun `it is changed from within`() {
    val locked = show()
    keys("123456")
    node("more").performClick()
    node("change").performClick()
    compose.onNodeWithText("Current PIN code").assertIsDisplayed()
    keys("123456")
    compose.onNodeWithText("New PIN code").assertIsDisplayed()
    keys("222222222222")
    assertEquals("222222", locked.folder.pin)
    node("grid").assertIsDisplayed()
  }

  // Biometrics

  @Test
  fun `fingers are offered where there are any`() {
    show()
    gone("biometrics")
  }

  @Test
  fun `they are turned on, and off again`() {
    val locked = show(FakeLocked(scope, biometrics = FakeBiometrics(BiometricsState.Off)))
    node("biometrics").performClick()
    compose.onNodeWithText("Enter your PIN code to enable biometric authentication").assertIsDisplayed()
    keys("123456")
    compose.onNodeWithText("Biometric authentication enabled").assertIsDisplayed()
    node("more").performClick()
    node("biometrics-off").performClick()
    assertEquals(BiometricsState.Off, locked.biometrics.state.value)
    node("more").performClick()
    node("biometrics-on").assertIsDisplayed()
  }

  @Test
  fun `other fingers take the PIN, and it is said why`() {
    show(FakeLocked(scope, biometrics = FakeBiometrics(BiometricsState.On).apply { reads = ReadPin.Changed }))
    node("problem").assertTextEquals("Fingerprints or faces on this device have changed. Enter your PIN code.")
  }

  // Without the server

  @Test
  fun `offline it says that it needs the server, and comes back with it`() {
    val online = MutableStateFlow(false)
    show(FakeLocked(scope, online = online))
    node("offline").assertIsDisplayed()
    compose.onNodeWithText("The locked folder opens only when your server can be reached.").assertIsDisplayed()
    gone("key:1")
    online.value = true
    node("key:1").assertIsDisplayed()
  }

  @Test
  fun `a server that is too old, and one that fails`() {
    val locked = FakeLocked(scope)
    locked.folder.error = AppError.Unsupported
    show(locked)
    node("unsupported").assertIsDisplayed()
    gone("retry")
    locked.folder.error = AppError.Bug(null)
    compose.runOnIdle { locked.model.retry() }
    node("failed").assertIsDisplayed()
    locked.folder.error = null
    node("retry").performClick()
    node("pin").assertIsDisplayed()
  }

  // Secrecy

  @Test
  fun `neither the question nor the photos are in a screenshot or among the recents`() {
    var here by mutableStateOf(true)
    val locked = FakeLocked(scope)
    compose.setContent { Stage { if (here) LockedScreen(locked.model, PlainLockedGrid(PaintedPictures, {}), {}) else Text("elsewhere") } }
    assertTrue("from the question on", isSecure)
    keys("123456")
    node("grid").assertIsDisplayed()
    assertTrue(isSecure)
    here = false
    compose.onNodeWithText("elsewhere").assertIsDisplayed()
    compose.waitUntil(5_000) { !isSecure }
  }

  @Test
  fun `the window stays secret while nobody sees what it shows instead`() {
    compose.setContent { Stage { Text("elsewhere") } }
    val window = compose.runOnIdle { SecureWindows.of(compose.activity).also { it.hold() } }
    assertTrue(isSecure)
    compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
    compose.activityRule.scenario.onActivity { window.release() }
    repeat(5) { org.robolectric.shadows.ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS) }
    assertTrue("what it last showed may still be pictured", isSecure)
    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    compose.waitUntil(5_000) { !isSecure }
  }

  @Test
  fun `something in front covers it`() {
    val locked = FakeLocked(scope)
    val window = object : LifecycleOwner {
      override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
    }
    compose.setContent {
      Stage { CompositionLocalProvider(LocalLifecycleOwner provides window) { LockedScreen(locked.model, PlainLockedGrid(PaintedPictures, {}), {}) } }
    }
    keys("123456")
    gone("covered")
    compose.runOnIdle { window.lifecycle.currentState = Lifecycle.State.STARTED }
    node("covered").assertIsDisplayed()
    compose.runOnIdle { window.lifecycle.currentState = Lifecycle.State.RESUMED }
    gone("covered")
  }

  @Test
  fun `about to close, the page and what lies over it are covered with nothing in front`() {
    val locked = FakeLocked(scope)
    var covered by mutableStateOf(false)
    var over by mutableStateOf(false)
    compose.setContent {
      Stage {
        if (over) LockedGuard(true, {}, isCovered = { covered }) { Text("a locked photo") }
        else LockedScreen(locked.model, PlainLockedGrid(PaintedPictures, {}), {}, isCovered = { covered })
      }
    }
    keys("123456")
    for (each in listOf(false, true)) {
      over = each
      covered = false
      compose.waitForIdle()
      gone("covered")
      covered = true
      node("covered").assertIsDisplayed()
    }
  }

  @Test
  fun `stopped, what was typed is gone`() {
    show()
    keys("1234")
    compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    node("digits").assert(hasStateDescription("0 of 6 digits entered"))
  }

  @Test
  fun `the process died, and it asks again`() {
    val restore = StateRestorationTester(compose)
    restore.setContent {
      Stage {
        // What outlives a turned window and not the process.
        val locked = remember { FakeLocked(scope) }
        LockedScreen(locked.model, PlainLockedGrid(PaintedPictures, {}), {})
      }
    }
    keys("123456")
    node("grid").assertIsDisplayed()
    restore.emulateSavedInstanceStateRestore()
    node("pin").assertIsDisplayed()
    gone("grid")
    node("digits").assert(hasStateDescription("0 of 6 digits entered"))
  }

  /** What shows the folder's photos over its page: the page itself is not there to help. */
  @Test
  fun `what lies over the folder is as secret as its page, and only while it shows the folder`() {
    var on by mutableStateOf(true)
    var touches = 0
    val window = object : LifecycleOwner {
      override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
    }
    compose.setContent {
      Stage {
        CompositionLocalProvider(LocalLifecycleOwner provides window) {
          LockedGuard(on, { touches++ }) { Text("a locked photo", Modifier.clickable { }) }
        }
      }
    }
    assertTrue(isSecure)
    compose.onNodeWithText("a locked photo").performClick()
    assertEquals(1, touches)
    gone("covered")
    compose.runOnIdle { window.lifecycle.currentState = Lifecycle.State.STARTED }
    node("covered").assertIsDisplayed()
    compose.runOnIdle { window.lifecycle.currentState = Lifecycle.State.RESUMED }

    on = false
    compose.onNodeWithText("a locked photo").performClick()
    assertEquals("a photo from elsewhere keeps no folder open", 1, touches)
    compose.runOnIdle { window.lifecycle.currentState = Lifecycle.State.STARTED }
    gone("covered")
    compose.waitUntil(5_000) { !isSecure }
  }

  @Test
  fun `with a viewer a tap opens the photo, a long press selects it, and then taps select`() {
    val opened = ArrayList<RemoteId?>()
    val locked = FakeLocked(scope)
    compose.setContent { Stage { LockedScreen(locked.model, PlainLockedGrid(PaintedPictures, {}) { opened += it.ref.remote }, {}) } }
    keys("123456")
    val tile = compose.onAllNodesWithTag("tile").onFirst()
    tile.performClick()
    assertEquals(listOf<RemoteId?>(RemoteId(1, 1)), opened)
    gone("actions")
    tile.performTouchInput { longClick() }
    compose.onNodeWithText("1 selected").assertIsDisplayed()
    tile.performClick()
    gone("actions")
    assertEquals("a tap while selecting opens nothing", 1, opened.size)
  }

  @Test
  fun `every touch is use`() {
    val locked = show()
    keys("123456")
    val before = locked.folder.touches
    compose.onAllNodesWithTag("tile").onFirst().performClick()
    assertTrue(locked.folder.touches > before)
  }

  // Photos

  @Test
  fun `nothing is said about how many there are before it is open`() {
    show()
    gone("tile")
    gone("grid")
  }

  @Test
  fun `an empty one says what it is for`() {
    show(FakeLocked(scope, photos = 0))
    keys("123456")
    node("empty").assertIsDisplayed()
  }

  @Test
  fun `selected, it offers sharing, downloading, deleting and unlocking, and nothing else`() {
    val locked = show()
    keys("123456")
    compose.onAllNodesWithTag("tile").onFirst().performTouchInput { longClick() }
    compose.onNodeWithText("1 selected").assertIsDisplayed()
    compose.onAllNodesWithTag("tile").onFirst().assertIsSelected()
    for (action in listOf("Share", "Download", "Delete", "Lock")) node("action:$action").assertHasClickAction().assertIsEnabled()
    for (action in listOf("ShareLink", "Favorite", "Archive", "Tag", "AddTo", "Stack")) gone("action:$action")
    compose.onNodeWithText("Remove from locked folder").performClick()
    assertEquals(listOf<Mutation>(Mutation.Unlock(listOf(RemoteId(1, 1)))), locked.mutations.started)
    compose.onNodeWithText("1 removed from the locked folder").assertIsDisplayed()
    compose.onNodeWithText("Undo").performClick()
    compose.waitForIdle()
    assertEquals(Mutation.Lock(listOf(RemoteId(1, 1))), locked.mutations.started.last())
  }

  /**
   * The locked folder's bar has the search's Search item, which leaves the folder for the Library search,
   * so the selection there is let go: its photos are not among the Library's. Without the item lent there is none.
   */
  @Test
  fun `its bar's Search lets the selection go and searches the Library`() {
    var searches = 0
    val locked = FakeLocked(scope)
    compose.setContent {
      Stage {
        CompositionLocalProvider(de.opennoodle.gallery.ui.design.shell.LocalSelectionSearch provides { searches++ }) {
          LockedScreen(locked.model, PlainLockedGrid(PaintedPictures, locked.model::check), { left++ })
        }
      }
    }
    compose.waitForIdle()
    keys("123456")
    compose.onAllNodesWithTag("tile").onFirst().performTouchInput { longClick() }
    // Last on the bar, which scrolls sideways on a phone.
    node("selection-search").assertHasClickAction().performScrollTo().performClick()
    assertEquals(1, searches)
    compose.onAllNodesWithText("1 selected").assertCountEquals(0)
    gone("actions")
  }

  @Test
  fun `without the search's item lent its bar has none`() {
    show()
    keys("123456")
    compose.onAllNodesWithTag("tile").onFirst().performClick()
    node("actions").assertIsDisplayed()
    gone("selection-search")
  }

  @Test
  fun `deleting is asked about, because it is for good`() {
    val locked = show()
    keys("123456")
    compose.onAllNodesWithTag("tile").onFirst().performClick()
    node("action:Delete").performClick()
    node("other").performClick()
    assertEquals(0, locked.mutations.started.size)
    node("action:Delete").performClick()
    node("confirm").performClick()
    assertEquals(listOf<Mutation>(Mutation.DeleteForever(listOf(RemoteId(1, 1)))), locked.mutations.started)
  }

  @Test
  fun `back ends the selection first, and then the page`() {
    show()
    keys("123456")
    compose.onAllNodesWithTag("tile").onFirst().performClick()
    node("back").performClick()
    assertEquals(0, left)
    node("back").performClick()
    assertEquals(1, left)
  }

  @Test
  fun `offline a selection says so`() {
    val locked = show()
    keys("123456")
    compose.onAllNodesWithTag("tile").onFirst().performClick()
    locked.context.value = actionContext(online = false)
    node("action:Lock").assertIsNotEnabled()
    assertTrue(compose.onAllNodesWithText("Offline").fetchSemanticsNodes().isNotEmpty())
  }

  @Test
  fun `a picture that cannot be had asks whether it is still open`() {
    val locked = FakeLocked(scope)
    compose.setContent { Stage { LockedScreen(locked.model, PlainLockedGrid({ _, _ -> null }, locked.model::check), {}) } }
    keys("123456")
    compose.waitForIdle()
    assertTrue(locked.folder.checks > 0)
  }

  @Test
  fun `closed by time, the photos are gone from the screen`() {
    val locked = show()
    keys("123456")
    locked.folder.isOpen.value = false
    node("pin").assertIsDisplayed()
    gone("grid")
    gone("tile")
  }

  // Locking from elsewhere (`lock_action_test.dart`)

  private val mutations = FakeMutations()
  private val ended = ArrayList<Int>()

  private fun photo(id: Long, device: Boolean = false) = AssetFacts(
    AssetRef(RowKey(0, id), RemoteId(1, id), if (device) DeviceKey("external_primary", "v", id) else null), ME, visibility = AssetVisibility.Timeline,
  )

  private fun locking(vararg photos: AssetFacts) {
    compose.setContent {
      Stage {
        val messages = remember { SnackbarHostState() }
        val lock = rememberLockPhotos(mutations, messages)
        Box {
          Text("lock", androidx.compose.ui.Modifier.clickable { lock.start(Eligibility.Enabled(ActionVerb.Lock, photos.toList())) { ended += it.done.size } })
          SnackbarHost(messages)
        }
      }
    }
    compose.onNodeWithText("lock").performClick()
  }

  @Test
  fun `locking photos of the server alone asks nothing, says so, and cannot be taken back here`() {
    locking(photo(1), photo(2))
    gone("confirm")
    assertEquals(listOf<Mutation>(Mutation.Lock(listOf(RemoteId(1, 1), RemoteId(1, 2)))), mutations.started)
    compose.onNodeWithText("2 added to the locked folder").assertIsDisplayed()
    compose.onAllNodesWithText("Undo").assertCountEquals(0)
    assertEquals("the selection is told", listOf(2), ended)
  }

  @Test
  fun `with a copy on the phone it is said that it goes, the switch being on`() {
    assertTrue(DeviceDeletionSwitch.isOn)
    locking(photo(1, device = true), photo(2))
    compose.onNodeWithText("These items will be permanently removed from your device", substring = true).assertIsDisplayed()
    assertEquals(0, mutations.started.size)
    node("other").performClick()
    compose.onNodeWithText("Move to locked folder").assertDoesNotExist()
    assertEquals("declined", 0, mutations.started.size)
    compose.onNodeWithText("lock").performClick()
    node("confirm").performClick()
    assertEquals(1, mutations.started.size)
    assertEquals(1, (mutations.started.single() as Mutation.Lock).deviceCopies.size)
  }

  @Test
  fun `what the server refuses is said`() {
    mutations.fails = setOf(RemoteId(1, 2))
    locking(photo(1), photo(2))
    compose.onNodeWithText("1 added to the locked folder").assertIsDisplayed()
    assertEquals(listOf(1), ended)
  }

  // The Library

  @Test
  fun `the Library has a row where the server has a folder`() {
    val capabilities = MutableStateFlow(Capabilities.Unknown)
    val opened = ArrayList<Route>()
    compose.setContent { Stage { for (row in lockedRows(capabilities).rows()) LibraryRowItem(row, { opened += it }) } }
    gone("library:locked")
    capabilities.value = Capabilities(setOf(Capability.Trash), loaded = true)
    gone("library:locked")
    capabilities.value = Capabilities(setOf(Capability.LockedFolder), loaded = true)
    node("library:locked").performClick()
    assertEquals(listOf<Route>(Route.LockedFolder), opened)
  }

  @Test
  fun `nothing holds the window when it is gone`() {
    val locked = show()
    compose.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
    assertFalse(locked.folder.isOpen.value)
  }
}
