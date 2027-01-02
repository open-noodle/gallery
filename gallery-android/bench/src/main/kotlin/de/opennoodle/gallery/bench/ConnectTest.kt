package de.opennoodle.gallery.bench

import android.graphics.Rect
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.net.InetAddress
import java.net.Socket
import java.util.regex.Pattern
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * The build that ships against real servers: `tools/testserver.sh up`, `tools/testserver.sh reverse`, then run with the
 * instrumentation argument `servers=gallery,old,immich`. The app reaches each through a [Forwarder] in this process.
 */
@RunWith(Parameterized::class)
class ConnectTest(private val variant: String, private val version: String, private val server: Int) {
  private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
  private val forwarder = Forwarder(FRONT, server + offset)
  private val address = "http://127.0.0.1:$FRONT"

  private fun shell(command: String) = device.executeShellCommand(command).trim()

  @Before
  fun fresh() {
    val wanted = InstrumentationRegistry.getArguments().getString("servers").orEmpty().split(',')
    assumeTrue("not asked for $variant", variant in wanted)
    assertEquals("the server of tools/testserver.sh", "pong", JSONObject(http("GET", "/server/ping")).getString("res"))
    device.wakeUp()
    shell("wm dismiss-keyguard")
    shell("pm clear $APP")
    forwarder.mode = Forwarder.Mode.Forward
  }

  @After
  fun stop() {
    forwarder.close()
    shell("pm clear $APP")
  }

  // The app

  private fun launch() = shell("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $ACTIVITY")

  private fun leave() {
    device.pressHome()
    device.wait(Until.gone(By.pkg(APP)), TIMEOUT)
    // Gone from the screen is not yet stopped.
    Thread.sleep(2_000)
  }

  private fun kill() {
    leave()
    val deadline = System.currentTimeMillis() + TIMEOUT
    while (shell("pidof $APP").isNotEmpty() && System.currentTimeMillis() < deadline) {
      shell("am kill $APP")
      Thread.sleep(200)
    }
    assertEquals("killed", "", shell("pidof $APP"))
  }

  private fun find(selector: BySelector, timeout: Long = TIMEOUT): UiObject2 {
    val found = device.wait(Until.findObject(selector), timeout)
    assertNotNull("$selector", found)
    return found
  }

  private fun tag(tag: String, timeout: Long = TIMEOUT) = find(By.res(tag), timeout)

  private fun text(text: String, timeout: Long = TIMEOUT) = find(By.text(text), timeout)

  /** After the first sign-in the app asks for what backup needs. Not what is tested here. */
  private fun signedIn(timeout: Long = TIMEOUT) {
    val shown = device.wait(Until.findObject(By.res(Pattern.compile("signed-in|not-now"))), timeout)
    assertNotNull("signed in", shown)
    if (shown.resourceName == "not-now") shown.click()
    tag("signed-in", timeout)
  }

  /** Only into a field that has the focus: the keyboard moves it while it comes, and its own key acts on the one that has it. */
  private fun type(tag: String, text: String) {
    for (attempt in 1..4) {
      try {
        tap(tag)
        if (device.wait(Until.hasObject(By.res(tag).focused(true)), 3_000) != true) continue
        device.waitForIdle()
        tag(tag).text = text
        return
      } catch (e: StaleObjectException) {
        if (attempt == 4) throw e
      }
    }
    fail("$tag does not take the focus")
  }

  /** Where it is once it has come to rest: cards and the keyboard move what is below them. */
  private fun tap(tag: String) {
    device.waitForIdle()
    var before: Rect? = null
    repeat(20) {
      try {
        val found = tag(tag)
        val now = found.visibleBounds
        if (now == before) return found.click()
        before = now
      } catch (_: StaleObjectException) {
        // The page was drawn anew between finding and tapping.
        before = null
      }
      Thread.sleep(150)
    }
    tag(tag).click()
  }

  /** The page may be drawn anew between finding and reading. */
  private fun textOf(tag: String): String? {
    device.waitForIdle()
    return try {
      tag(tag).text
    } catch (_: StaleObjectException) {
      tag(tag).text
    }
  }

  private fun toLogin() {
    type("address", address)
    tap("next")
    tag("password")
  }

  private fun password(email: String, password: String, warned: Boolean = true) {
    type("email", email)
    type("password", password)
    // The keyboard may cover the button.
    device.pressEnter()
    if (!warned) tap("confirm")
  }

  private fun signIn(email: String = "alice@test.local") {
    toLogin()
    password(email, "password", warned = false)
    signedIn()
  }

  /** Who is signed in and how the server is, is in the account sheet. */
  private fun account() {
    if (!device.hasObject(By.res("account-sheet"))) {
      signedIn()
      tap("account")
      tag("account-sheet")
    }
  }

  private fun closeAccount() {
    if (device.hasObject(By.res("account-sheet"))) {
      device.pressBack()
      device.wait(Until.gone(By.res("account-sheet")), TIMEOUT)
    }
  }

  private fun link(state: String, timeout: Long = TIMEOUT) {
    account()
    tag("link:$state", timeout)
  }

  private fun signOut() {
    account()
    tap("sign-out")
    tap("confirm")
    tag("address")
  }

  private fun assertSignedIn(name: String) {
    closeAccount()
    signedIn()
    find(By.desc("Logged in as $name"))
    assertFalse("no sign-in screen", device.hasObject(By.res("address")))
  }

  private fun claims() =
    "OAuthCallbackActivity" in shell("cmd package query-activities -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d app.immich:///oauth-callback")

  // The server, as its administrator

  /** By hand: the benchmark library's network rules forbid plain http to the platform's client. */
  private fun http(method: String, path: String, token: String? = null, body: String = ""): String =
    Socket(InetAddress.getByName("127.0.0.1"), server + offset).use { socket ->
      val authorization = token?.let { "Authorization: Bearer $it\r\n" }.orEmpty()
      socket.getOutputStream().write(
        ("$method /api$path HTTP/1.0\r\nHost: 127.0.0.1\r\nAccept: application/json\r\n$authorization" +
          "Content-Type: application/json\r\nContent-Length: ${body.length}\r\n\r\n$body").toByteArray(),
      )
      val answer = socket.getInputStream().readBytes().decodeToString()
      assertTrue("$method $path $answer", Regex("HTTP/1.1 2..").matchesAt(answer, 0))
      answer.substringAfter("\r\n\r\n")
    }

  private fun token(email: String) =
    JSONObject(http("POST", "/auth/login", body = """{"email":"$email","password":"password"}""")).getString("accessToken")

  @Test
  fun signInKillOfflineSignOutAnotherUser() {
    launch()
    toLogin()
    find(By.textStartsWith(address))
    password("alice@test.local", "wrong", warned = false)
    tag("problem")
    password("alice@test.local", "password")
    assertSignedIn("Alice")
    account()
    text(version)
    link("Reachable")

    kill()
    launch()
    assertSignedIn("Alice")
    link("Reachable")

    for (mode in listOf(Forwarder.Mode.Refuse, Forwarder.Mode.Silent, Forwarder.Mode.Portal)) {
      forwarder.mode = Forwarder.Mode.Forward
      link("Reachable", 20_000)
      // While the app is open: noticed when a screen comes up again.
      forwarder.mode = mode
      leave()
      launch()
      link("Unreachable", 8_000)
      assertSignedIn("Alice")
      // From a cold start.
      shell("am force-stop $APP")
      launch()
      assertSignedIn("Alice")
      link("Unreachable", 8_000)
      assertSignedIn("Alice")
    }
    forwarder.mode = Forwarder.Mode.Forward
    link("Reachable", 70_000)

    signOut()
    shell("am force-stop $APP")
    launch()
    assertEquals("the address is remembered", address, tag("address").text)
    tap("next")
    tag("password")
    password("bob@test.local", "password", warned = false)
    assertSignedIn("Bob")
    shell("am force-stop $APP")
    launch()
    assertSignedIn("Bob")
  }

  @Test
  fun signingOutWorksWithoutTheServer() {
    launch()
    signIn()
    forwarder.mode = Forwarder.Mode.Silent
    signOut()
    shell("am force-stop $APP")
    launch()
    tag("address")
  }

  @Test
  fun aSessionEndedOnTheServerEndsHere() {
    launch()
    signIn("bob@test.local")
    val token = token("bob@test.local")
    http("DELETE", "/sessions", token)
    leave()
    launch()
    tag("address", 20_000)
    find(By.textContains("ended this session"))
  }

  @Test
  fun aPasswordThatMustBeChanged() {
    val admin = token("alice@test.local")
    val users = JSONArray(http("GET", "/admin/users", admin))
    val carol = (0 until users.length()).map(users::getJSONObject).first { it.getString("email") == "carol@test.local" }.getString("id")
    http("PATCH", "/admin/users/$carol", admin, """{"password":"password","shouldChangePassword":true}""")
    launch()
    toLogin()
    password("carol@test.local", "password", warned = false)
    type("current", "password")
    type("new", "changed-password")
    type("again", "changed-passwor")
    find(By.textContains("do not match"))
    type("again", "changed-password")
    device.pressEnter()
    tag("email")
    find(By.textContains("updated"))
    password("carol@test.local", "changed-password")
    assertSignedIn("Carol")
  }

  @Test
  fun oauthThroughABrowser() {
    launch()
    toLogin()
    text("Sign in with Test IdP").click()
    tap("confirm")
    find(By.text("Deny"), 60_000)
    assertTrue("the scheme is claimed while the browser is open", claims())
    find(By.text("Deny")).click()
    device.wait(Until.gone(By.text("Deny")), TIMEOUT)
    find(By.res("oauth").enabled(true), 30_000)
    Thread.sleep(1_000)
    assertFalse("no error", device.hasObject(By.res("problem")))
    tap("oauth")
    find(By.text("Allow oliver"), 60_000).click()
    signedIn(30_000)
    find(By.desc("Logged in as OAuth oliver"))
    assertFalse("the scheme is given back", claims())
  }

  @Test
  fun oauthWhileTheAppIsKilled() {
    launch()
    toLogin()
    tap("oauth")
    tap("confirm")
    find(By.text("Allow oliver"), 60_000)
    val deadline = System.currentTimeMillis() + TIMEOUT
    while (shell("pidof $APP").isNotEmpty() && System.currentTimeMillis() < deadline) {
      shell("am kill $APP")
      Thread.sleep(300)
    }
    find(By.text("Allow oliver")).click()
    signedIn(30_000)
    find(By.desc("Logged in as OAuth oliver"))
  }

  @Test
  fun headersLanguageAndLogsBeforeSignIn() {
    launch()
    tap("settings")
    tap("language")
    type("language-search", "germ")
    tap("language:de")
    text("Sprache")
    type("language-search", "")
    tap("language:device")
    text("Language")
    tap("back")
    tap("advanced")
    tap("level:Debug")
    type("for-server", address)
    tap("headers")
    find(By.textStartsWith(address))
    type("header-name:0", "X-Left-Behind")
    tap("back")
    tap("headers")
    assertFalse("left without saving", device.hasObject(By.text("X-Left-Behind")))
    type("header-name:0", "X-Test-Header")
    type("header-value:0", "open sesame")
    tap("header-save")
    tag("for-server")
    // A tap on a page that is still moving is dropped.
    Thread.sleep(1_000)
    tap("back")
    tag("preferences")
    Thread.sleep(1_000)
    tap("back")
    type("address", address)
    tap("next")
    // Headers would travel unencrypted.
    tap("confirm")
    tag("password")
    val asked = forwarder.sent.joinToString("\n")
    assertTrue("X-Test-Header: open sesame" in asked)
    assertTrue("GET /.well-known/immich" in asked && "GET /api/server/ping" in asked)
    // Warned once is enough.
    password("alice@test.local", "password")
    signedIn()
    assertTrue("the token is a cookie", "immich_access_token=" in forwarder.sent.joinToString("\n"))
    val token = Regex("immich_access_token=([^;]+)").find(forwarder.sent.joinToString("\n"))!!.groupValues[1]
    account()
    tap("logs")
    find(By.textContains("/api/"))
    val shown = device.findObjects(By.pkg(APP)).mapNotNull { it.text }.joinToString("\n")
    for (secret in listOf(token, "open sesame", "127.0.0.1", "alice@")) assertFalse(secret, secret in shown)
  }

  @Test
  fun theFormSurvivesRotationAndTheProcess() {
    launch()
    toLogin()
    type("email", "alice@test.local")
    type("password", "password")
    try {
      device.setOrientationLandscape()
      assertEquals("alice@test.local", textOf("email"))
    } finally {
      device.setOrientationNatural()
      device.unfreezeRotation()
    }
    kill()
    forwarder.mode = Forwarder.Mode.Refuse
    launch()
    assertEquals("alice@test.local", textOf("email"))
    forwarder.mode = Forwarder.Mode.Forward
    password("alice@test.local", "password", warned = false)
    assertSignedIn("Alice")
  }

  @Test
  fun aNewNetworkIsSentNothingBeforeTheUserSaysYes() {
    // The emulator's name for this machine: a private address that is not the device itself.
    val lan = "http://10.0.2.2:${server + offset}"
    launch()
    type("address", lan)
    tap("next")
    tag("password")
    password("alice@test.local", "password", warned = false)
    link("Reachable")
    closeAccount()
    assertFalse("home is known", device.hasObject(By.res("attention")))
    try {
      shell("svc wifi disable")
      tag("attention", 30_000)
      account()
      assertFalse("and it does not count as online", device.hasObject(By.res("link:Reachable")))
      shell("am force-stop $APP")
      launch()
      tag("attention", 30_000)
      assertSignedIn("Alice")
      account()
      tap("approve")
      link("Reachable", 20_000)
      assertFalse(device.hasObject(By.res("approve")))
      shell("am force-stop $APP")
      launch()
      link("Reachable", 20_000)
    } finally {
      shell("svc wifi enable")
    }
    link("Reachable", 30_000)
    closeAccount()
    assertFalse("home is still known", device.hasObject(By.res("attention")))
  }

  companion object {
    /** `GNA_PORT_OFFSET` of the servers, as the argument `offset`. */
    private val offset = InstrumentationRegistry.getArguments().getString("offset")?.toInt() ?: 0
    private const val APP = "de.opennoodle.gallery.preview"
    private const val ACTIVITY = "$APP/de.opennoodle.gallery.app.MainActivity"
    private const val TIMEOUT = 15_000L
    private const val FRONT = 24_800

    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun variants() = listOf(
      arrayOf<Any>("gallery", "5.11.1", 24_811),
      arrayOf<Any>("old", "5.2.0", 24_812),
      arrayOf<Any>("immich", "3.4.2", 24_813),
    )
  }
}
