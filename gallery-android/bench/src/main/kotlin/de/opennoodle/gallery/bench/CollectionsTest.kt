package de.opennoodle.gallery.bench

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.net.InetAddress
import java.net.Socket

/**
 * Albums and spaces of the build that ships (slices 17 to 19), against real servers and without them: what the server holds after
 * each change, a process that ends, and a server that goes away. Run like [ConnectTest]. A server without spaces has no Spaces.
 */
@RunWith(Parameterized::class)
class CollectionsTest(private val variant: String, private val server: Int) {
  private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
  private val forwarder = Forwarder(FRONT, server + offset)
  private val stamp = System.currentTimeMillis()
  private lateinit var alice: String
  private lateinit var bobId: String
  private lateinit var album: String

  private fun shell(command: String) = device.executeShellCommand(command).trim()

  private fun http(method: String, path: String, token: String? = null, body: String = "", fails: Boolean = false): String =
    Socket(InetAddress.getByName("127.0.0.1"), server + offset).use { socket ->
      val authorization = token?.let { "Authorization: Bearer $it\r\n" }.orEmpty()
      socket.getOutputStream().write(
        ("$method /api$path HTTP/1.0\r\nHost: 127.0.0.1\r\nAccept: application/json\r\n$authorization" +
          "Content-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\n\r\n$body").toByteArray(),
      )
      val answer = socket.getInputStream().readBytes().decodeToString()
      assertTrue("$method $path $answer", fails || Regex("HTTP/1.1 2..").matchesAt(answer, 0))
      answer.substringAfter("\r\n\r\n")
    }

  private fun login(email: String) = JSONObject(http("POST", "/auth/login", body = """{"email":"$email","password":"password"}"""))

  private fun <T> until(what: String, want: T, get: () -> T) {
    val deadline = System.currentTimeMillis() + TIMEOUT * 2
    while (get() != want && System.currentTimeMillis() < deadline) Thread.sleep(250)
    assertEquals(what, want, get())
  }

  private fun tag(tag: String, timeout: Long = TIMEOUT): UiObject2 {
    val found = device.wait(Until.findObject(By.res(tag)), timeout)
    if (found == null) {
      val seen = device.findObjects(By.res(java.util.regex.Pattern.compile("[^:]+"))).mapNotNull { runCatching { it.resourceName }.getOrNull() }
      val words = device.findObjects(By.text(java.util.regex.Pattern.compile(".+"))).mapNotNull { runCatching { it.text }.getOrNull() }
      throw AssertionError("$tag not shown; there are $seen $words")
    }
    return found
  }

  private fun <T> of(tag: String, what: (UiObject2) -> T): T {
    device.waitForIdle()
    repeat(5) {
      try {
        return what(tag(tag))
      } catch (_: StaleObjectException) {
      }
    }
    return what(tag(tag))
  }

  private fun tap(tag: String) = of(tag) { it.click() }

  private fun type(tag: String, text: String) {
    tap(tag)
    of(tag) { it.text = text }
  }

  private fun launch() = shell("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $ACTIVITY")

  private fun kill() {
    device.pressHome()
    device.wait(Until.gone(By.pkg(APP)), TIMEOUT)
    Thread.sleep(2_000)
    val deadline = System.currentTimeMillis() + TIMEOUT
    while (shell("pidof $APP").isNotEmpty() && System.currentTimeMillis() < deadline) {
      shell("am kill $APP")
      Thread.sleep(200)
    }
    assertEquals("killed", "", shell("pidof $APP"))
  }

  @Before
  fun signedIn() {
    assumeTrue("not asked for $variant", variant in InstrumentationRegistry.getArguments().getString("servers").orEmpty().split(','))
    alice = login("alice@test.local").getString("accessToken")
    bobId = login("bob@test.local").getString("userId")
    album = JSONObject(http("POST", "/albums", alice, """{"albumName":"Trip $stamp","description":"by the sea"}""")).getString("id")
    device.wakeUp()
    shell("wm dismiss-keyguard")
    shell("pm clear $APP")
    forwarder.mode = Forwarder.Mode.Forward
    launch()
    type("address", "http://127.0.0.1:$FRONT")
    tap("next")
    type("email", "alice@test.local")
    type("password", "password")
    device.pressEnter()
    // Whatever comes between: a warning to confirm, and after the first sign-in what backup needs, which is not tested here.
    val deadline = System.currentTimeMillis() + TIMEOUT * 3
    while (System.currentTimeMillis() < deadline) {
      val shown = device.wait(Until.findObject(By.res(java.util.regex.Pattern.compile("signed-in|not-now|confirm"))), 3_000)
      if (shown == null) {
        // The question may lie below the keyboard, or below what is said of an older server.
        if (device.findObject(By.res("plain-http")) != null) device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4, device.displayWidth / 2, device.displayHeight / 4, 20)
        continue
      }
      // It may be drawn anew between finding and asking.
      if ((runCatching { shown.resourceName }.getOrNull() ?: continue) == "signed-in") return
      runCatching { shown.click() }
      device.waitForIdle()
    }
    val seen = device.findObjects(By.res(java.util.regex.Pattern.compile(".+"))).mapNotNull { runCatching { it.resourceName }.getOrNull() }
    val words = device.findObjects(By.text(java.util.regex.Pattern.compile(".+"))).mapNotNull { runCatching { it.text }.getOrNull() }
    throw AssertionError("not signed in; shown: $seen $words")
  }

  @After
  fun stop() {
    forwarder.close()
    shell("pm clear $APP")
    if (::album.isInitialized) http("DELETE", "/albums/$album", alice, fails = true)
  }

  private fun albumName(): String? = http("GET", "/albums/$album", alice, fails = true).let { runCatching { JSONObject(it).getString("albumName") }.getOrNull() }

  /** Spaces take the place of Albums in a phone's dock; Albums comes back when the user says so. */
  private fun albumsInDock() {
    if (variant == "immich") return
    tap("account")
    tap("settings")
    tap("preferences")
    tap("spaces-in-dock")
    device.pressBack()
    device.pressBack()
  }

  @Test
  fun albumPage() {
    albumsInDock()
    tap("tab:Albums")
    tap("album:$album")
    tag("album-header", TIMEOUT * 2)
    tag("album-empty")
    tap("album-menu")
    tap("menu-edit")
    type("name", "Trip $stamp, renamed")
    tap("confirm")
    until("renamed on the server", "Trip $stamp, renamed") { albumName() }
    kill()
    launch()
    until("the page comes back with the process", "Trip $stamp, renamed") { of("title") { it.text } }
    // Without the server the album is there, and what needs it is shown and does nothing.
    // A force stop is the user's own: nothing comes back with the app, so the album is opened again.
    forwarder.mode = Forwarder.Mode.Refuse
    shell("am force-stop $APP")
    launch()
    tap("tab:Albums")
    tap("album:$album")
    tag("album-header", TIMEOUT * 2)
    tap("album-menu")
    assertFalse("offline", of("menu-delete") { it.isEnabled })
    device.pressBack()
    forwarder.mode = Forwarder.Mode.Forward
    shell("am force-stop $APP")
    launch()
    tap("tab:Albums")
    tap("album:$album")
    tag("album-header", TIMEOUT * 2)
    // Reachability is noticed in a while; until then delete stays off.
    val deadline = System.currentTimeMillis() + TIMEOUT * 4
    while (System.currentTimeMillis() < deadline) {
      tap("album-menu")
      if (of("menu-delete") { it.isEnabled }) break
      device.pressBack()
      Thread.sleep(1_000)
    }
    tap("menu-delete")
    tap("confirm")
    until("deleted on the server", null) { albumName() }
  }

  @Test
  fun albumsTab() {
    albumsInDock()
    tap("tab:Albums")
    tag("album:$album", TIMEOUT * 2)
    type("albums-query", "zzz $stamp")
    tag("albums-none")
  }

  private fun spaces(): List<JSONObject> = JSONArray(http("GET", "/shared-spaces", alice)).let { all -> (0 until all.length()).map(all::getJSONObject) }

  @Test
  fun spacePage() {
    assumeTrue("a server with spaces", variant != "immich")
    tap("tab:Spaces")
    tap("create-space")
    type("name", "Family $stamp")
    tap("confirm")
    var id: String? = null
    until("made on the server", true) { spaces().firstOrNull { it.getString("name") == "Family $stamp" }?.getString("id")?.also { id = it } != null }
    tag("space-header", TIMEOUT * 2)
    tap("space-menu")
    tap("menu-members")
    tap("add-member")
    tap("user:$bobId")
    tap("add-users")
    until("bob is in it", true) {
      JSONArray(http("GET", "/shared-spaces/$id/members", alice)).let { all -> (0 until all.length()).any { all.getJSONObject(it).getString("userId") == bobId } }
    }
    tag("member:$bobId")
    device.pressBack()
    tap("space-menu")
    tap("menu-delete")
    tap("confirm")
    until("gone from the server", false) { spaces().any { it.getString("id") == id } }
  }

  companion object {
    private val offset = InstrumentationRegistry.getArguments().getString("offset")?.toInt() ?: 0
    private const val APP = "de.opennoodle.gallery.preview"
    private const val ACTIVITY = "$APP/de.opennoodle.gallery.app.MainActivity"
    private const val TIMEOUT = 15_000L
    private const val FRONT = 24_800

    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun variants() = listOf(arrayOf<Any>("gallery", 24_811), arrayOf<Any>("old", 24_812), arrayOf<Any>("immich", 24_813))
  }
}
