package de.opennoodle.gallery.feature.settings

import android.Manifest
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AddressCheck
import de.opennoodle.gallery.core.api.AddressSettings
import de.opennoodle.gallery.core.api.KnownAddress
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.UnverifiedNetwork
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** `networking_settings_test.dart` (both), `location_disclosure_test.dart`. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w800dp-h1280dp-mdpi")
class NetworkingTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val done = mutableListOf<String>()
  private var granted = mutableMapOf<String, Boolean>()
  private var state by mutableStateOf(NetworkingState(ServerLink("https://photos.example.org", ServerState.Reachable), AddressSettings(), emptyMap(), WifiAccess(false, false)))

  private val actions = object : NetworkingActions {
    override fun setEnabled(on: Boolean) {
      done += "enabled $on"
      state = state.copy(addresses = state.addresses.copy(enabled = on))
    }

    override fun disclose() {
      done += "disclosed"
      state = state.copy(addresses = state.addresses.copy(disclosed = true))
    }

    override fun refreshAccess() {
      state = state.copy(access = WifiAccess(granted[Manifest.permission.ACCESS_FINE_LOCATION] == true, granted[Manifest.permission.ACCESS_BACKGROUND_LOCATION] == true))
    }

    override fun openAppSettings() = done.plusAssign("app settings")
    override fun openLocationSettings() = done.plusAssign("location settings")
    override fun setWifi(name: String) = done.plusAssign("wifi $name")
    override fun isAddress(text: String) = text.startsWith("https://") && text.length > 8
    override fun savable(text: String) = text.substringAfter('@')
    override fun setLocal(text: String?) = done.plusAssign("local $text")
    override fun addExternal(text: String) = done.plusAssign("add $text")
    override fun changeExternal(id: Int, text: String) = done.plusAssign("change $id $text")
    override fun removeExternal(id: Int) = done.plusAssign("remove $id")
    override fun moveExternal(id: Int, to: Int) = done.plusAssign("move $id to $to")
    override fun check(id: Int, yes: AddressCheck.Question?) = done.plusAssign("check $id $yes")
    override fun openHeaders(id: Int) = done.plusAssign("headers $id")
    override fun useCurrent() = done.plusAssign("use current")
  }

  /** Answers as a user would, or as Android does when it no longer asks. */
  private val permissions = object : ActivityResultRegistryOwner {
    override val activityResultRegistry = object : ActivityResultRegistry() {
      override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
        @Suppress("UNCHECKED_CAST")
        val asked = (input as? Array<String>)?.toList() ?: listOf(input as String)
        done += "asked ${asked.first().substringAfterLast('.')}"
        val answers = asked.associateWith { granted[it] == true }
        dispatchResult(requestCode, if (input is String) answers.values.single() else answers)
      }
    }
  }

  @Composable
  private fun Screen() = ProvideStrings(rememberStringsLoader()) {
    CompositionLocalProvider(LocalHaptics provides Haptics(null), LocalActivityResultRegistryOwner provides permissions) {
      GalleryTheme { NetworkingScreen(state, actions, {}) }
    }
  }

  private fun show(addresses: AddressSettings = AddressSettings(), access: WifiAccess = WifiAccess(false, false), checks: Map<Int, AddressCheck> = emptyMap()) {
    granted[Manifest.permission.ACCESS_FINE_LOCATION] = access.inFront
    granted[Manifest.permission.ACCESS_BACKGROUND_LOCATION] = access.always
    state = state.copy(addresses = addresses, access = access, checks = checks)
    compose.setContent { Screen() }
  }

  private fun node(tag: String) = compose.onNodeWithTag(tag).performScrollTo()
  private fun inside(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo()
  private fun gone(text: String) = compose.onAllNodesWithText(text).assertCountEquals(0)
  private fun tap(tag: String) = compose.onNodeWithTag(tag).performClick()

  private val first = "Location permission"
  private val second = "Background location permission"

  // The disclosure

  @Test
  fun `off, nothing is asked and nothing can be changed`() {
    show()
    node("switching").assertIsOff()
    gone(first)
    for (tag in listOf("wifi-name", "local-address", "use-current", "add-address")) node(tag).assertIsNotEnabled()
    compose.onAllNodesWithTag("not-switching").assertCountEquals(0)
  }

  @Test
  fun `turning it on says what is read and why, and declining asks Android for nothing`() {
    show()
    node("switching").performClick()
    compose.onNodeWithText(first).assertIsDisplayed()
    tap("other")
    gone(first)
    gone(second)
    assertEquals(listOf("enabled true"), done)
    node("not-switching").assertIsDisplayed()
  }

  @Test
  fun `dismissing it is declining it`() {
    show(AddressSettings(enabled = true))
    node("allow-wifi").performClick()
    compose.onNodeWithText(first).assertIsDisplayed()
    compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
    tap("other")
    gone(first)
    assertEquals(emptyList<String>(), done)
  }

  @Test
  fun `where Android says no to the first, the second is not asked`() {
    show(AddressSettings(enabled = true))
    node("allow-wifi").performClick()
    tap("confirm")
    assertEquals(listOf("asked ACCESS_FINE_LOCATION"), done)
    gone(second)
  }

  @Test
  fun `both agreed to, and granted`() {
    show(AddressSettings(enabled = true))
    granted = mutableMapOf(Manifest.permission.ACCESS_FINE_LOCATION to true, Manifest.permission.ACCESS_BACKGROUND_LOCATION to true)
    node("allow-wifi").performClick()
    tap("confirm")
    compose.onNodeWithText(second).assertIsDisplayed()
    tap("confirm")
    gone(second)
    compose.runOnIdle { assertEquals(listOf("asked ACCESS_FINE_LOCATION", "disclosed"), done.filter { "BACKGROUND" !in it }) }
    compose.onAllNodesWithTag("not-switching").assertCountEquals(0)
  }

  @Test
  fun `the second can be declined, without the settings being opened`() {
    show(AddressSettings(enabled = true, disclosed = true), WifiAccess(inFront = true, always = false))
    node("allow-always").performClick()
    compose.onNodeWithText(second).assertIsDisplayed()
    tap("other")
    gone(second)
    assertEquals(emptyList<String>(), done)
  }

  @Test
  fun `where Android says no to the second, its settings are opened, and what is granted there counts`() {
    show(AddressSettings(enabled = true), WifiAccess(inFront = true, always = false))
    node("allow-wifi").performClick()
    tap("confirm")
    tap("confirm")
    compose.runOnIdle { assertEquals(listOf("asked ACCESS_BACKGROUND_LOCATION", "app settings"), done) }
    state = state.copy(access = WifiAccess(inFront = true, always = true))
    compose.runOnIdle { assertEquals("disclosed", done.last()) }
  }

  @Test
  fun `consent is needed even where the permissions already exist`() {
    show(access = WifiAccess(inFront = true, always = true))
    node("switching").performClick()
    compose.onNodeWithText(first).assertIsDisplayed()
    tap("confirm")
    compose.onNodeWithText(second).assertIsDisplayed()
    tap("confirm")
    compose.runOnIdle { assertEquals(listOf("enabled true", "disclosed"), done) }
  }

  @Test
  fun `the current connection is not read without consent`() {
    show(AddressSettings(enabled = true), WifiAccess(inFront = true, always = true))
    node("use-current").performClick()
    compose.onNodeWithText(first).assertIsDisplayed()
    tap("other")
    assertEquals(emptyList<String>(), done)
    state = state.copy(addresses = state.addresses.copy(disclosed = true))
    node("use-current").performClick()
    assertEquals(listOf("use current"), done)
    state = state.copy(nameFailed = true)
    node("problem").assertIsDisplayed()
  }

  @Test
  fun `what is missing is said, with what helps`() {
    show(AddressSettings(enabled = true, disclosed = true), WifiAccess(inFront = true, always = true, locationOn = false))
    node("location-settings").performClick()
    assertEquals(listOf("location settings"), done)
    state = state.copy(access = WifiAccess(inFront = false, always = false))
    node("allow-wifi").assertIsEnabled()
    state = state.copy(access = WifiAccess(inFront = true, always = true))
    compose.onAllNodesWithTag("not-switching").assertCountEquals(0)
  }

  // The addresses

  private val two = AddressSettings(
    enabled = true, disclosed = true, wifi = "Home", local = KnownAddress(1, "http://nas.lan"), external = listOf(KnownAddress(2, "https://a.example"), KnownAddress(3, "https://b.example")),
  )
  private val all = WifiAccess(inFront = true, always = true)

  @Test
  fun `the address in use and how it is`() {
    show(two, all)
    node("current-address").assertTextContains("https://photos.example.org")
    for ((link, text) in listOf(
      null to "--",
      ServerLink("https://x", ServerState.Unreachable) to "Server Offline",
      ServerLink("https://x", offline = true) to "Offline",
      ServerLink("https://x", notThisServer = true) to "Another server answers at this address",
      ServerLink("http://x", unverifiedNetwork = UnverifiedNetwork("n")) to "New network: check it once to use it here",
    )) {
      state = state.copy(link = link)
      node("current-address").assertTextContains(text)
    }
  }

  @Test
  fun `a saved address is unchecked until it was checked, and every result is said`() {
    show(two, all)
    inside("check-result:2").assertTextEquals("Not checked yet")
    for ((check, text) in listOf(
      AddressCheck.Checking to "Checking…", AddressCheck.Works to "Your server answers here", AddressCheck.Unreachable to "No answer from here",
      AddressCheck.NotAServer to "No photo server answers at this address.", AddressCheck.AnotherServer to "Another server answers at this address",
      AddressCheck.NewNetwork to "New network: check it once to use it here",
    )) {
      state = state.copy(checks = mapOf(2 to check))
      inside("check-result:2").assertTextEquals(text)
      inside("check-result:3").assertTextEquals("Not checked yet")
    }
    state = state.copy(checks = emptyMap())
    node("check:3").performClick()
    assertEquals(listOf("check 3 null"), done)
  }

  @Test
  fun `a question is asked of whoever checked, and only then`() {
    val question = AddressCheck.PlainHttp("http://nas.lan")
    show(two, all, mapOf(1 to question))
    gone("Connection not encrypted")
    node("check:1").performClick()
    compose.onNodeWithText("Connection not encrypted").assertIsDisplayed()
    tap("other")
    gone("Connection not encrypted")
    assertEquals(listOf("check 1 null"), done)
    node("check:1").performClick()
    tap("confirm")
    assertEquals("check 1 $question", done.last())
    state = state.copy(checks = mapOf(1 to AddressCheck.Redirect("https://a", "https://b")))
    compose.onNodeWithText("https://a sends you to https://b. Continue there?").assertIsDisplayed()
  }

  @Test
  fun `an address is added, changed and removed, and none that is none is saved`() {
    show(two, all)
    node("add-address").performClick()
    compose.onNodeWithTag("save").assertIsNotEnabled()
    for (nonsense in listOf("not-a-url", "ftp://x", "https://")) {
      compose.onNodeWithTag("dialog-text").performTextReplacement(nonsense)
      compose.onNodeWithTag("save").assertIsNotEnabled()
      compose.onNodeWithText("Please enter a valid URL", useUnmergedTree = true).assertIsDisplayed()
    }
    compose.onNodeWithTag("dialog-text").performTextReplacement("https://c.example")
    tap("save")
    node("address:2").performClick()
    compose.onNodeWithTag("dialog-text").assertTextContains("https://a.example").performTextReplacement("https://d.example")
    tap("save")
    node("address:3").performClick()
    tap("remove-address")
    node("address:3").performClick()
    tap("address-headers")
    node("local-address").performClick()
    tap("remove-address")
    node("wifi-name").performClick()
    compose.onNodeWithTag("dialog-text").assertTextContains("Home").performTextReplacement("Cabin")
    tap("save")
    node("address:2").performClick()
    tap("cancel")
    compose.onAllNodesWithTag("dialog-text").assertCountEquals(0)
    assertEquals(listOf("add https://c.example", "change 2 https://d.example", "remove 3", "headers 3", "local null", "wifi Cabin"), done)
  }

  @Test
  fun `the order is changed by dragging, and by an action for those who cannot drag`() {
    show(two, all)
    inside("drag:2").performTouchInput {
      down(center)
      moveBy(androidx.compose.ui.geometry.Offset(0f, viewConfiguration.touchSlop + 1))
      moveBy(androidx.compose.ui.geometry.Offset(0f, 140f))
      up()
    }
    assertEquals(listOf("move 2 to 1"), done)
    fun names(tag: String) = node(tag).fetchSemanticsNode().config[SemanticsActions.CustomActions]
    assertEquals(listOf("Move down"), names("address:2").map { it.label })
    assertEquals(listOf("Move up"), names("address:3").map { it.label })
    compose.runOnIdle { names("address:3").single().action() }
    assertEquals("move 3 to 0", done.last())
  }

  @Test
  fun `the password in an address that is being typed is not kept by the system, the rest is`() {
    var registry by mutableStateOf(SaveableStateRegistry(null) { true })
    var shown by mutableStateOf(true)
    state = state.copy(addresses = two, access = all)
    compose.setContent { CompositionLocalProvider(LocalSaveableStateRegistry provides registry) { if (shown) Screen() } }
    node("add-address").performClick()
    compose.onNodeWithTag("dialog-text").performTextReplacement("https://me:hunter2@c.example")
    val saved = compose.runOnIdle { registry.performSave() }
    assertFalse("hunter2" in saved.values.flatten().joinToString { "${(it as? MutableState<*>)?.value ?: it}" })
    compose.runOnIdle { shown = false }
    compose.runOnIdle {
      registry = SaveableStateRegistry(saved) { true }
      shown = true
    }
    compose.onNodeWithTag("dialog-text").assertTextContains("c.example")
  }

  @Test
  fun `a local address without an answer names the permission where Android keeps the app from the network, and no other does`() {
    state = state.copy(localNetworkAllowed = false)
    show(
      AddressSettings(enabled = true, disclosed = true, local = KnownAddress(1, "http://nas.lan"), external = listOf(KnownAddress(2, "https://photos.example.org"))),
      WifiAccess(true, true), mapOf(1 to AddressCheck.Unreachable, 2 to AddressCheck.Unreachable),
    )
    compose.onAllNodesWithText("The app may not use the local network", substring = true).assertCountEquals(1)
    state = state.copy(localNetworkAllowed = true)
    compose.waitForIdle()
    compose.onAllNodesWithText("The app may not use the local network", substring = true).assertCountEquals(0)
  }
}
