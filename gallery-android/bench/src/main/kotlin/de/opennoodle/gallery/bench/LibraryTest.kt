package de.opennoodle.gallery.bench

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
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
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.Socket
import java.util.UUID

/**
 * Library of the build that ships, against real servers and without them: its lists from what was synced, the trash's actions on
 * the server, the pinned row after the process ended. Run like [ConnectTest], with `class=de.opennoodle.gallery.bench.LibraryTest`.
 */
@RunWith(Parameterized::class)
class LibraryTest(private val variant: String, private val server: Int) {
  private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
  private val forwarder = Forwarder(FRONT, server + offset)
  private lateinit var alice: String
  private val photos = ArrayList<String>()

  private fun shell(command: String) = device.executeShellCommand(command).trim()

  private fun http(method: String, path: String, token: String? = null, body: ByteArray = ByteArray(0), type: String = "application/json"): String =
    Socket(InetAddress.getByName("127.0.0.1"), server + offset).use { socket ->
      val authorization = token?.let { "Authorization: Bearer $it\r\n" }.orEmpty()
      socket.getOutputStream().write(
        ("$method /api$path HTTP/1.0\r\nHost: 127.0.0.1\r\nAccept: application/json\r\n$authorization" +
          "Content-Type: $type\r\nContent-Length: ${body.size}\r\n\r\n").toByteArray() + body,
      )
      val answer = socket.getInputStream().readBytes().decodeToString()
      assertTrue("$method $path $answer", Regex("HTTP/1.1 2..").matchesAt(answer, 0))
      answer.substringAfter("\r\n\r\n")
    }

  private fun json(method: String, path: String, token: String? = null, body: String = "") = http(method, path, token, body.toByteArray())

  /** A photo of one color, new bytes each time. */
  private fun upload(token: String, hue: Float): String {
    val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply {
      eraseColor(Color.HSVToColor(floatArrayOf(hue, .5f, .8f)))
      setPixel(0, 0, (System.nanoTime() and 0xffffff).toInt() or Color.BLACK)
    }
    val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
    val boundary = "----library${UUID.randomUUID()}"
    val at = "2024-05-0${photos.size + 1}T12:00:00.000Z"
    val body = ByteArrayOutputStream()
    fun field(name: String, value: String) = body.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
    field("deviceAssetId", "library-${UUID.randomUUID()}")
    field("deviceId", "library-test")
    field("fileCreatedAt", at)
    field("fileModifiedAt", at)
    body.write("--$boundary\r\nContent-Disposition: form-data; name=\"assetData\"; filename=\"photo.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n".toByteArray())
    body.write(jpeg)
    body.write("\r\n--$boundary--\r\n".toByteArray())
    return JSONObject(http("POST", "/assets", token, body.toByteArray(), "multipart/form-data; boundary=$boundary")).getString("id").also { photos += it }
  }

  private fun <T> until(what: String, want: T, get: () -> T) {
    val deadline = System.currentTimeMillis() + TIMEOUT * 2
    while (get() != want && System.currentTimeMillis() < deadline) Thread.sleep(200)
    assertEquals(what, want, get())
  }

  private fun tag(tag: String, timeout: Long = TIMEOUT): UiObject2 {
    val found = device.wait(Until.findObject(By.res(tag)), timeout)
    assertNotNull(tag, found)
    return found
  }

  private fun <T> of(tag: String, timeout: Long = TIMEOUT, what: (UiObject2) -> T): T {
    device.waitForIdle()
    repeat(5) {
      try {
        return what(tag(tag, timeout))
      } catch (_: StaleObjectException) {
      }
    }
    return what(tag(tag, timeout))
  }

  private fun tap(tag: String, timeout: Long = TIMEOUT) = of(tag, timeout) { it.click() }

  /** The row is below the shelves: scrolls until it is well inside the window. */
  private fun scrollTo(tag: String) {
    repeat(10) {
      val bounds = device.findObject(By.res(tag))?.visibleBounds
      if (bounds != null && bounds.bottom < device.displayHeight * .8) return
      device.swipe(device.displayWidth / 2, (device.displayHeight * .7).toInt(), device.displayWidth / 2, (device.displayHeight * .35).toInt(), 20)
      device.waitForIdle()
    }
  }

  /** What a node and those in it say: a row merges its texts, or keeps them as children. */
  private fun texts(node: UiObject2): List<String> = try {
    listOfNotNull(node.text, node.contentDescription) + node.children.flatMap(::texts)
  } catch (_: StaleObjectException) {
    emptyList()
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

  private fun isTrashed(id: String) = JSONObject(json("GET", "/assets/$id", alice)).getBoolean("isTrashed")

  @Before
  fun signedIn() {
    assumeTrue("not asked for $variant", variant in InstrumentationRegistry.getArguments().getString("servers").orEmpty().split(','))
    alice = JSONObject(json("POST", "/auth/login", body = """{"email":"alice@test.local","password":"password"}""")).getString("accessToken")
    // What an earlier run left in the trash is gone, so that the counts are this run's.
    json("POST", "/trash/empty", alice)
    for (hue in listOf(10f, 120f, 240f)) upload(alice, hue)
    json("PUT", "/assets", alice, """{"ids":["${photos[0]}"],"isFavorite":true}""")
    json("DELETE", "/assets", alice, """{"ids":["${photos[1]}","${photos[2]}"]}""")
    device.wakeUp()
    shell("wm dismiss-keyguard")
    shell("pm clear $APP")
    forwarder.mode = Forwarder.Mode.Forward
    launch()
    of("address") { it.click(); it.text = "http://127.0.0.1:$FRONT" }
    tap("next")
    of("email") { it.click(); it.text = "alice@test.local" }
    of("password") { it.click(); it.text = "password" }
    device.pressEnter()
    tap("confirm")
    tag("signed-in", 30_000)
  }

  @After
  fun stop() {
    forwarder.close()
    shell("pm clear $APP")
    if (::alice.isInitialized) json("POST", "/trash/empty", alice)
  }

  @Test
  fun library() {
    tap("tab:Library")
    // From the synced database: the favorite is a tile, the trash a row with its count.
    tag("quick:Favorites", 60_000)
    scrollTo("library:Trash")
    until("two in the trash", true) { device.findObject(By.res("library:Trash"))?.let { "2" in texts(it) } == true }

    // Pinned, and still there after the process ended.
    tap("add-pin")
    tap("candidate:Photos(list=Trash)")
    tag("pin:Photos(list=Trash)")
    kill()
    launch()
    tap("tab:Library")
    tap("pin:Photos(list=Trash)")
    tag("list-page")

    // Without the server the trash is there, its actions say why they cannot be done.
    forwarder.mode = Forwarder.Mode.Refuse
    shell("am force-stop $APP")
    launch()
    tap("tab:Library")
    tap("pin:Photos(list=Trash)", 30_000)
    tag("grid")
    tap("trash-menu")
    assertFalse(of("restore-all") { it.isEnabled })
    device.pressBack()

    // Back online the server restores them, and the page empties.
    forwarder.mode = Forwarder.Mode.Forward
    until("online again", true) {
      tap("trash-menu")
      of("restore-all") { it.isEnabled }.also { if (!it) device.pressBack().also { Thread.sleep(1_000) } }
    }
    tap("restore-all")
    tap("confirm")
    until("restored on the server", listOf(false, false)) { photos.drop(1).map(::isTrashed) }
    tag("empty", 30_000)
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
