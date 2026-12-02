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

/** Shared links, partners and activity of the build that ships, against real servers and without them. Run like [ConnectTest]. */
@RunWith(Parameterized::class)
class SharingTest(private val variant: String, private val server: Int) {
  private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
  private val forwarder = Forwarder(FRONT, server + offset)
  private val name = "Trip ${System.currentTimeMillis()}"
  private lateinit var alice: String
  private lateinit var bob: String
  private lateinit var bobId: String
  private lateinit var album: String
  private lateinit var link: String

  private fun shell(command: String) = device.executeShellCommand(command).trim()

  private fun http(method: String, path: String, token: String? = null, body: String = "", fails: Boolean = false): String =
    Socket(InetAddress.getByName("127.0.0.1"), server + offset).use { socket ->
      val authorization = token?.let { "Authorization: Bearer $it\r\n" }.orEmpty()
      socket.getOutputStream().write(
        ("$method /api$path HTTP/1.0\r\nHost: 127.0.0.1\r\nAccept: application/json\r\n$authorization" +
          "Content-Type: application/json\r\nContent-Length: ${body.length}\r\n\r\n$body").toByteArray(),
      )
      val answer = socket.getInputStream().readBytes().decodeToString()
      assertTrue("$method $path $answer", fails || Regex("HTTP/1.1 2..").matchesAt(answer, 0))
      answer.substringAfter("\r\n\r\n")
    }

  private fun login(email: String) = JSONObject(http("POST", "/auth/login", body = """{"email":"$email","password":"password"}"""))

  private fun <T> until(what: String, want: T, get: () -> T) {
    val deadline = System.currentTimeMillis() + TIMEOUT
    while (get() != want && System.currentTimeMillis() < deadline) Thread.sleep(200)
    assertEquals(what, want, get())
  }

  private fun tag(tag: String, timeout: Long = TIMEOUT): UiObject2 {
    val found = device.wait(Until.findObject(By.res(tag)), timeout)
    assertNotNull(tag, found)
    return found
  }

  private fun <T> of(tag: String, what: (UiObject2) -> T): T {
    device.waitForIdle()
    // The page may be drawn anew between finding and asking.
    repeat(5) {
      try {
        return what(tag(tag))
      } catch (_: StaleObjectException) {
      }
    }
    return what(tag(tag))
  }

  private fun tap(tag: String) = of(tag) { it.click() }

  private fun tapBelow(tag: String) {
    // The form is longer than the window. Only one that rests well inside it is under the finger.
    repeat(8) {
      val bounds = device.findObject(By.res(tag))?.visibleBounds
      device.waitForIdle()
      Thread.sleep(500)
      if (bounds != null && bounds.bottom < device.displayHeight * .95 && device.findObject(By.res(tag))?.visibleBounds == bounds) return tap(tag)
      device.swipe(device.displayWidth / 2, (device.displayHeight * .7).toInt(), device.displayWidth / 2, (device.displayHeight * .4).toInt(), 20)
    }
    tap(tag)
  }

  private fun assertGone(tag: String) = assertTrue(tag, device.wait(Until.gone(By.res(tag)), TIMEOUT))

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
    val other = login("bob@test.local")
    bob = other.getString("accessToken")
    bobId = other.getString("userId")
    album = JSONObject(http("POST", "/albums", alice, """{"albumName":"$name","albumUsers":[{"userId":"$bobId","role":"viewer"}]}""")).getString("id")
    link = JSONObject(http("POST", "/shared-links", alice, """{"type":"ALBUM","albumId":"$album","allowUpload":true}""")).getString("id")
    http("POST", "/activities", bob, """{"albumId":"$album","type":"comment","comment":"Hello"}""")
    http("POST", "/partners", bob, """{"sharedWithId":"${login("alice@test.local").getString("userId")}"}""", fails = true)
    http("DELETE", "/partners/$bobId", alice, fails = true)
    http("PUT", "/partners/$bobId", alice, """{"inTimeline":false}""")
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
    tap("confirm")
    tag("signed-in")
  }

  @After
  fun stop() {
    forwarder.close()
    shell("pm clear $APP")
  }

  private fun theLink(): JSONObject? = JSONArray(http("GET", "/shared-links", alice)).let { all -> (0 until all.length()).map(all::getJSONObject).firstOrNull { it.getString("id") == link } }

  @Test
  fun links() {
    tap("tab:Library")
    tap("library:links")
    tap("link:$link")
    type("description", "for everybody")
    kill()
    launch()
    assertEquals("what was typed outlives the process", "for everybody", of("description") { it.text })
    device.pressBack()
    tap("link:$link")
    type("description", "for everybody")
    device.pressBack() // the keyboard
    tapBelow("save")
    tag("links")
    until("changed", "for everybody") { theLink()?.getString("description") }
    assertTrue("and nothing else", theLink()!!.getBoolean("allowUpload"))
    forwarder.mode = Forwarder.Mode.Refuse
    shell("am force-stop $APP")
    launch()
    tap("tab:Library")
    tap("library:links")
    tag("last-known", 30_000)
    tap("link:$link")
    tag("needs-server")
    device.pressBack()
    forwarder.mode = Forwarder.Mode.Forward
    assertGoneWithin("last-known", 60_000)
    tap("more:$link")
    tap("delete")
    tap("confirm")
    assertGone("link:$link")
    until("deleted", null) { theLink() }
  }

  private fun assertGoneWithin(tag: String, millis: Long) = assertTrue(tag, device.wait(Until.gone(By.res(tag)), millis))

  private fun partner(direction: String): JSONObject? =
    JSONArray(http("GET", "/partners?direction=$direction", alice)).let { all -> (0 until all.length()).map(all::getJSONObject).firstOrNull { it.getString("id") == bobId } }

  @Test
  fun partners() {
    tap("tab:Library")
    tap("library:partner:$bobId")
    assertFalse(of("in-timeline") { it.isChecked })
    tap("in-timeline")
    until("the server's", true) { partner("shared-with")!!.getBoolean("inTimeline") }
    until("and here", true) { of("in-timeline") { it.isChecked } }
    kill()
    launch()
    assertTrue(of("in-timeline") { it.isChecked })
    device.pressBack()
    tap("library:partners")
    tap("add")
    tap("candidate:$bobId")
    tag("with:$bobId")
    until("shared", bobId) { partner("shared-by")?.getString("id") }
    tap("remove:$bobId")
    tap("confirm")
    assertGone("with:$bobId")
    until("not any more", null) { partner("shared-by") }
  }

  private fun said() = JSONArray(http("GET", "/activities?albumId=$album", bob)).let { all ->
    (0 until all.length()).map(all::getJSONObject).map { if (it.getString("type") == "like") "like" else it.getString("comment") }
  }

  @Test
  fun activity() {
    // The album has come.
    Thread.sleep(3_000)
    shell("am start -W -a android.intent.action.VIEW -d immich://activity?albumId=$album -n $ACTIVITY")
    tag("activities", 30_000)
    type("comment", "Nice")
    tap("send")
    until("said", listOf("Hello", "Nice")) { said() }
    tap("like")
    until("liked", listOf("Hello", "Nice", "like")) { said() }
    tap("like")
    until("not any more", listOf("Hello", "Nice")) { said() }
    type("comment", "half a")
    kill()
    launch()
    until("what was typed", "half a") { of("comment") { it.text } }
    forwarder.mode = Forwarder.Mode.Refuse
    tag("last-known", 60_000)
    assertFalse(of("comment") { it.isEnabled })
    forwarder.mode = Forwarder.Mode.Forward
    assertGoneWithin("last-known", 60_000)
    val hello = JSONArray(http("GET", "/activities?albumId=$album", bob)).getJSONObject(0).getString("id")
    of("activity:$hello") { it.longClick() }
    tap("confirm")
    assertGone("activity:$hello")
    until("the owner's to remove", listOf("Nice")) { said() }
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
