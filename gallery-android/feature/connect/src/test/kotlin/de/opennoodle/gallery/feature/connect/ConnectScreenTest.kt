package de.opennoodle.gallery.feature.connect

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.connect.FindResult
import de.opennoodle.gallery.core.rest.connect.VersionMismatch
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.ColorPreset
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.design.theme.ThemeSettings
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

private const val SERVER = "https://photos.example.org"

internal fun login(
  password: Boolean = true, oauth: String? = null, message: String? = null, mismatch: VersionMismatch? = null, unknown: Boolean = false, kind: ServerKind = ServerKind.Same,
  address: String = SERVER,
) = Step.Login(address, password, oauth, message, mismatch, unknown, kind, "5.2.0")

internal fun state(step: Step = Step.Address, busy: Busy? = null, problem: Problem? = null, question: Question? = null, email: String = "", changed: Boolean = false) =
  ConnectState(SERVER, email, step, busy, problem, question, changed)

internal val frame = ConnectFrame("Noodle Gallery", "0.1.0")

/** Every state of signing in. */
internal val States: Map<String, Pair<ConnectFrame, ConnectState>> = buildMap {
  fun put(name: String, state: ConnectState, of: ConnectFrame = frame) = put(name, of to state)
  put("welcome", state().copy(address = ""))
  put("offline", state(), frame.copy(offline = true))
  put("finding", state(busy = Busy.Find))
  put("pending", state(), frame.copy(pending = Route.Album(RemoteId(1, 2))))
  put("expired", state(login()), frame.copy(expired = true))
  put("expired-address", state(), frame.copy(expired = true))
  put("empty-address", state(problem = Problem.EmptyAddress))
  put("no-answer", state(problem = Problem.Find(FindResult.Reason.Unreachable)))
  put("handshake", state(problem = Problem.Find(FindResult.Reason.Handshake)))
  put("not-a-server", state(problem = Problem.Find(FindResult.Reason.NotAServer)))
  put("plain-http", state(question = Question.PlainHttp("http://192.168.1.4:2283")).copy(address = "http://192.168.1.4:2283"))
  put("local-network", state(question = Question.LocalNetwork).copy(address = "http://192.168.1.4:2283"))
  put("local-network-refused", state(problem = Problem.LocalNetwork).copy(address = "http://192.168.1.4:2283"))
  put("password", state(login()))
  put("oauth", state(login(oauth = "Sign in with Family Login")))
  put("oauth-only", state(login(password = false, oauth = "Sign in with Family Login"), busy = Busy.OAuth))
  put("login-off", state(login(password = false)))
  put("message", state(login(message = "Welcome home. Ask Anna for an account.")))
  put("unknown", state(login(unknown = true)))
  put("older", state(login(kind = ServerKind.Older)))
  put("immich", state(login(kind = ServerKind.Immich)))
  put("app-too-old", state(login(mismatch = VersionMismatch.AppTooOld)))
  put("server-too-old", state(login(mismatch = VersionMismatch.ServerTooOld)))
  put("plain-login", state(login(address = "http://nas.local"), question = Question.PlainHttp("http://nas.local")))
  put("wrong-password", state(login(), problem = Problem.WrongPassword, email = "anna@example.org"))
  put("bad-email", state(login(), email = "anna"))
  put("signing-in", state(login(), busy = Busy.Password, email = "anna@example.org"))
  put("password-changed", state(login(), changed = true))
  put("change-password", state(Step.ChangePassword("Anna")))
}

@Composable
internal fun Window(size: DpSize, dark: Boolean, fontScale: Float, language: String, reduced: Boolean = false, content: @Composable () -> Unit) {
  DeviceConfigurationOverride(
    DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then DeviceConfigurationOverride.DarkMode(dark) then
      DeviceConfigurationOverride.Locales(LocaleList(language)) then
      DeviceConfigurationOverride.LayoutDirection(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
  ) {
    ProvideStrings(rememberStringsLoader()) {
      CompositionLocalProvider(LocalMotionPolicy provides if (reduced) MotionPolicy.Reduced else MotionPolicy.Full, LocalHaptics provides Haptics(LocalView.current)) {
        GalleryTheme(ThemeSettings(preset = ColorPreset.Indigo)) { Box(Modifier.testTag("window")) { content() } }
      }
    }
  }
}

internal class Actions : ConnectActions {
  val done = mutableListOf<String>()
  // The text is the test's to hold; what it does not take the field puts back.
  override fun setAddress(text: String) { if (text.isNotEmpty()) done += "address $text" }
  override fun find() { done += "find" }
  override fun setEmail(text: String) { if (text.isNotEmpty()) done += "email $text" }
  override fun password(password: String) { done += "password $password" }
  override fun oauth() { done += "oauth" }
  override fun demo() { done += "demo" }
  override fun retryOptions() { done += "retry" }
  override fun changePassword(current: String, new: String) { done += "change $current $new" }
  override fun answer(yes: Boolean) { done += "answer $yes" }
  override fun dismiss() { done += "dismiss" }
  override fun back() { done += "back" }
  override fun openSettings() { done += "settings" }
  override fun askLocalNetwork() { done += "local network" }
}

/** How it looks. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class ConnectPicturesTest(private val setup: String) {
  @get:Rule val compose = createComposeRule()

  private var shown by mutableStateOf("welcome")

  @OptIn(ExperimentalRoborazziApi::class)
  @Test
  fun pictures() {
    val size = when (setup) {
      "lying" -> DpSize(915.dp, 412.dp)
      "tablet" -> DpSize(1280.dp, 800.dp)
      else -> DpSize(412.dp, 915.dp)
    }
    val actions = Actions()
    compose.setContent {
      Window(size, setup == "dark", if (setup == "font200") 2f else 1f, when (setup) { "righttoleft" -> "ar"; "font200" -> "de"; else -> "en" }) {
        key(shown) { States.getValue(shown).let { (frame, state) -> ConnectScreen(frame, state, actions) } }
      }
    }
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .004f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    for (name in States.keys) {
      shown = name
      compose.waitForIdle()
      compose.onNodeWithTag("window").captureRoboImage(
        "src/test/pictures/$setup/$name.png", RoborazziOptions(compareOptions = compare, recordOptions = RoborazziOptions.RecordOptions(resizeScale = if (setup == "phone") 1.0 else .5)),
      )
    }
  }

  companion object {
    @JvmStatic
    @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
    fun setups() = listOf("phone", "dark", "righttoleft", "font200", "lying", "tablet")
  }
}

/** What it does. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class ConnectScreenTest {
  @get:Rule val compose = createComposeRule()

  private val actions = Actions()
  private var shown by mutableStateOf(States.getValue("welcome"))

  private fun show(name: String) = show(States.getValue(name))

  private fun show(pair: Pair<ConnectFrame, ConnectState>) {
    shown = pair
    compose.setContent { Window(DpSize(412.dp, 915.dp), false, 1f, "en") { ConnectScreen(shown.first, shown.second, actions) } }
    compose.waitForIdle()
  }

  private fun node(tag: String) = compose.onNodeWithTag(tag)
  private fun tap(tag: String) = node(tag).performScrollTo().performClick()
  private fun gone(tag: String) = assertEquals(tag, 0, compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size)

  @Test
  fun `the address, its keyboard, settings and the demo`() {
    show("welcome")
    node("address").performTextInput("x")
    node("address").performImeAction()
    tap("next")
    tap("demo")
    node("settings").performClick()
    tap("more-options")
    assertEquals(listOf("address x", "find", "find", "demo", "settings", "settings"), actions.done)
    gone("back")
  }

  @Test
  fun `without a network it says so, and the demo waits`() {
    show("offline")
    node("offline").assertIsDisplayed()
    node("demo").assertIsNotEnabled()
    node("next").assertIsEnabled()
  }

  @Test
  fun `an open connection is asked about in a confirmation, as in the settings, with a way to the private one`() {
    show("plain-http")
    compose.onNode(isDialog()).assertExists()
    compose.onNodeWithText("Connection not encrypted").assertExists()
    node("other").performClick()
    node("confirm").performClick()
    assertEquals(listOf("dismiss", "address https://192.168.1.4:2283", "find", "answer true"), actions.done)
  }

  @Test
  fun `before Android asks for the local network it is said why, and closing that asks nothing`() {
    show("local-network")
    compose.onNodeWithText("Your server is on your local network", substring = true).assertExists()
    node("other").performClick()
    assertEquals(listOf("dismiss"), actions.done)
    node("confirm").performClick()
    assertEquals(listOf("dismiss", "local network"), actions.done)
  }

  @Test
  fun `no answer from a network the app is kept from names the permission`() {
    show("local-network-refused")
    compose.onNodeWithText("The app may not use the local network", substring = true).assertExists()
  }

  @Test
  fun `at the password the question can be declined`() {
    show("plain-login")
    compose.onNode(isDialog()).assertExists()
    node("other").performClick()
    node("confirm").performClick()
    assertEquals(listOf("dismiss", "answer true"), actions.done)
  }

  @Test
  fun `same server or another is asked with who and where, and each answer is the one it says`() {
    val question = frame to state(login(), question = Question.SameServer("https://photos.example.net", "Sam"))
    show(question)
    compose.onNode(isDialog()).assertExists()
    compose.onNodeWithText("Is this the same server?").assertExists()
    compose.onNodeWithText("Sam signed in at another address before", substring = true).assertExists()
    compose.onNodeWithText("If https://photos.example.net is the same server", substring = true).assertExists()
    compose.onNodeWithText("Same server").assertExists()
    node("confirm").performClick()
    compose.onNodeWithText("Another server").assertExists()
    node("other").performClick()
    // Only "Same server" keeps the account of the other address: the other answer keeps the two apart.
    assertEquals(listOf("answer true", "answer false"), actions.done)
  }

  @Test
  fun `a server that asks for a certificate leads to where it is chosen`() {
    show("handshake")
    tap("certificate")
    assertEquals(listOf("settings"), actions.done)
  }

  @Test
  fun `password and provider, whichever the server has`() {
    show("oauth")
    tap("oauth")
    node("email").performTextInput("anna@example.org")
    node("password").performTextInput("secret")
    tap("login")
    node("password").performImeAction()
    tap("server")
    node("back").performClick()
    assertEquals(listOf("oauth", "email anna@example.org", "password secret", "password secret", "back", "back"), actions.done)
    shown = States.getValue("oauth-only")
    compose.waitForIdle()
    gone("password")
    shown = States.getValue("login-off")
    compose.waitForIdle()
    gone("password")
    gone("oauth")
    node("disabled").assertIsDisplayed()
  }

  @Test
  fun `an address that cannot be one stops the sign-in, and the server's own words are shown`() {
    show("bad-email")
    node("login").assertIsNotEnabled()
    shown = frame to state(login(), problem = Problem.Refused("Too many tries"))
    compose.waitForIdle()
    compose.onNodeWithText("Too many tries").assertExists()
    node("problem").assertExists()
  }

  @Test
  fun `what kind of server it is`() {
    show("older")
    compose.onNodeWithText("It runs version 5.2.0.", substring = true).assertExists()
    for ((name, tag) in listOf("immich" to "immich", "app-too-old" to "app-too-old", "server-too-old" to "server-too-old")) {
      shown = States.getValue(name)
      compose.waitForIdle()
      node(tag).assertExists()
    }
    shown = States.getValue("unknown")
    compose.waitForIdle()
    tap("retry")
    assertEquals(listOf("retry"), actions.done)
  }

  @Test
  fun `a new password is wanted twice, and the same`() {
    show("change-password")
    node("current").performTextInput("given")
    node("new").performTextInput("mine")
    node("again").performTextInput("other")
    node("change").assertIsNotEnabled()
    node("again").performTextInput("x")
    tap("change")
    assertEquals(emptyList<String>(), actions.done)
  }

  @Test
  fun `where a link wanted to go, and that the session had ended`() {
    show("pending")
    node("pending:Album(id=${RemoteId(1, 2)})").assertExists()
    shown = States.getValue("expired")
    compose.waitForIdle()
    compose.onNodeWithText("Please sign in again").assertExists()
  }
}
