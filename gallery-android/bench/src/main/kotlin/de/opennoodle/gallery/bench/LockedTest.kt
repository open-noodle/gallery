package de.opennoodle.gallery.bench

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
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.Socket
import java.util.zip.CRC32
import java.util.zip.Deflater

/** The locked folder of the build that ships, against real servers: opened, closed in every way, and in no picture of the screen. Run like [ConnectTest]. */
@RunWith(Parameterized::class)
class LockedTest(private val variant: String, private val server: Int) {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val device = UiDevice.getInstance(instrumentation)
  private val forwarder = Forwarder(FRONT, server + offset)
  private lateinit var token: String
  private lateinit var photo: String

  private fun shell(command: String) = device.executeShellCommand(command).trim()

  private fun http(method: String, path: String, body: ByteArray = ByteArray(0), type: String = "application/json", fails: Boolean = false): String =
    Socket(InetAddress.getByName("127.0.0.1"), server + offset).use { socket ->
      val authorization = if (::token.isInitialized) "Authorization: Bearer $token\r\n" else ""
      socket.getOutputStream().write(
        ("$method /api$path HTTP/1.0\r\nHost: 127.0.0.1\r\nAccept: application/json\r\n${authorization}Content-Type: $type\r\nContent-Length: ${body.size}\r\n\r\n").toByteArray() + body,
      )
      val answer = socket.getInputStream().readBytes().decodeToString()
      assertTrue("$method $path $answer", fails || Regex("HTTP/1.1 2..").matchesAt(answer, 0))
      answer.substringAfter("\r\n\r\n")
    }

  private fun http(method: String, path: String, body: String, fails: Boolean = false) = http(method, path, body.toByteArray(), fails = fails)

  /** Of one color, and never the same file twice. */
  private fun png(): ByteArray {
    val out = ByteArrayOutputStream()
    fun chunk(kind: String, data: ByteArray) {
      val body = kind.toByteArray() + data
      val crc = CRC32().apply { update(body) }.value
      out.write(byteArrayOf(0, 0, (data.size shr 8).toByte(), data.size.toByte()) + body + ByteArray(4) { (crc shr (24 - 8 * it)).toByte() })
    }
    out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))
    chunk("IHDR", byteArrayOf(0, 0, 0, 64, 0, 0, 0, 64, 8, 2, 0, 0, 0))
    val rows = ByteArray(64 * (1 + 64 * 3)) { if (it % 193 == 0) 0 else if ((it % 193) % 3 == 1) 0xff.toByte() else 0 }
    val packed = ByteArray(4096)
    val size = Deflater().apply { setInput(rows); finish() }.deflate(packed)
    chunk("IDAT", packed.copyOf(size))
    chunk("tEXt", "Comment\u0000${System.nanoTime()}".toByteArray())
    chunk("IEND", ByteArray(0))
    return out.toByteArray()
  }

  private fun upload(): String {
    val boundary = "boundary${System.nanoTime()}"
    val at = "2024-03-01T10:00:00.000Z"
    val fields = mapOf("deviceAssetId" to boundary, "deviceId" to "test", "fileCreatedAt" to at, "fileModifiedAt" to at)
      .map { (name, value) -> "--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n" }.joinToString("")
    val body = fields.toByteArray() +
      "--$boundary\r\nContent-Disposition: form-data; name=\"assetData\"; filename=\"p.png\"\r\nContent-Type: image/png\r\n\r\n".toByteArray() + png() + "\r\n--$boundary--\r\n".toByteArray()
    return JSONObject(http("POST", "/assets", body, "multipart/form-data; boundary=$boundary")).getString("id")
  }

  private fun tag(tag: String, timeout: Long = TIMEOUT): UiObject2 {
    val found = device.wait(Until.findObject(By.res(tag)), timeout)
    assertNotNull(tag, found)
    return found
  }

  private fun tap(tag: String) {
    device.waitForIdle()
    repeat(5) {
      try {
        return tag(tag).click()
      } catch (_: StaleObjectException) {
      }
    }
    tag(tag).click()
  }

  private fun has(tag: String) = device.hasObject(By.res(tag))

  private fun assertGone(tag: String) = assertTrue(tag, device.wait(Until.gone(By.res(tag)), TIMEOUT))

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

  private fun keys(pin: String) = pin.forEach { tag("key:$it").click(); device.waitForIdle() }

  private fun launch() = shell("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $ACTIVITY")

  private fun openLibrary() {
    tap("tab:Library")
    tap("library:locked")
  }

  private fun locks() = forwarder.sent.count { "/api/auth/session/lock" in it }

  private fun awaitLock(before: Int) {
    val deadline = System.currentTimeMillis() + TIMEOUT
    while (locks() <= before && System.currentTimeMillis() < deadline) Thread.sleep(100)
    assertTrue("the server was told", locks() > before)
  }

  /** Of the window that is in front. */
  private val isSecure: Boolean get() = shell("dumpsys window windows").split("Window #").any { "MainActivity" in it.lineSequence().first() && Regex("fl=[^\\n]*\\bSECURE\\b").containsMatchIn(it) }

  /** The photo is the only thing this red. */
  private fun reds(): Int {
    val shot = instrumentation.uiAutomation.takeScreenshot() ?: return 0
    var found = 0
    for (y in 0 until shot.height step 8) for (x in 0 until shot.width step 8) {
      val pixel = shot.getPixel(x, y)
      if (pixel shr 16 and 255 > 235 && pixel shr 8 and 255 < 25 && pixel and 255 < 25) found++
    }
    return found
  }

  /** How much of the screen has any color, in percent. */
  private fun colored(): Int {
    val shot = instrumentation.uiAutomation.takeScreenshot() ?: return 0
    var lit = 0
    var all = 0
    for (y in shot.height / 4 until shot.height * 3 / 4 step 16) for (x in 0 until shot.width step 16) {
      all++
      if (shot.getPixel(x, y) and 0xffffff != 0) lit++
    }
    return lit * 100 / all
  }

  @Before
  fun signedIn() {
    assumeTrue("not asked for $variant", variant in InstrumentationRegistry.getArguments().getString("servers").orEmpty().split(','))
    val name = "locked-${System.nanoTime()}@test.local"
    token = JSONObject(http("POST", "/auth/login", """{"email":"alice@test.local","password":"password"}""")).getString("accessToken")
    http("POST", "/admin/users", """{"email":"$name","password":"password","name":"Lena","shouldChangePassword":false}""")
    token = JSONObject(http("POST", "/auth/login", """{"email":"$name","password":"password"}""")).getString("accessToken")
    photo = upload()
    // The picture has to be made.
    Thread.sleep(6_000)
    http("PUT", "/assets", """{"ids":["$photo"],"visibility":"locked"}""")
    device.wakeUp()
    shell("wm dismiss-keyguard")
    shell("pm clear $APP")
    forwarder.mode = Forwarder.Mode.Forward
    launch()
    type("address", "http://127.0.0.1:$FRONT")
    tap("next")
    type("email", name)
    type("password", "password")
    device.pressEnter()
    // Below the fold where the page says more, as for an older server; tapped once it rests where it is seen.
    for (attempt in 1..8) {
      val before = device.findObject(By.res("confirm"))?.visibleBounds
      device.waitForIdle()
      Thread.sleep(500)
      val now = device.findObject(By.res("confirm"))?.visibleBounds
      if (before != null && now == before && now.bottom < device.displayHeight * .9 && now.height() > 0) break
      device.swipe(device.displayWidth / 2, (device.displayHeight * .7).toInt(), device.displayWidth / 2, (device.displayHeight * .4).toInt(), 20)
    }
    tap("confirm")
    // After the first sign-in the app asks for what backup needs. Not what is tested here.
    val shown = device.wait(Until.findObject(By.res(java.util.regex.Pattern.compile("signed-in|not-now"))), TIMEOUT)
    if (shown == null) device.dumpWindowHierarchy(java.io.File(instrumentation.context.cacheDir, "signed-in.xml"))
    assertNotNull("signed in", shown)
    if (shown.resourceName == "not-now") shown.click()
    tag("signed-in")
  }

  @After
  fun stop() {
    forwarder.close()
    device.setOrientationNatural()
    device.unfreezeRotation()
    shell("pm clear $APP")
  }

  @Test
  fun openedAndClosedInEveryWay() {
    assertFalse(isSecure)
    assertTrue("the test can see a screen", colored() > 50)
    openLibrary()

    // The first time
    tag("pin")
    assertTrue("from the question on", isSecure)
    assertTrue("in no screenshot", colored() < 5)
    keys("111111")
    keys("111111")
    tag("grid")
    tag("tile")
    assertTrue(isSecure)
    assertTrue("in no screenshot", colored() < 5)

    // Turned it stays, left it does not.
    device.setOrientationLandscape()
    tag("tile")
    device.setOrientationNatural()
    tag("tile")
    var before = locks()
    device.pressBack()
    assertGone("grid")
    awaitLock(before)
    tag("library:locked")
    Thread.sleep(1_000)
    assertFalse("what is seen now may be pictured", isSecure)
    assertTrue(colored() > 50)

    // A wrong PIN, and the right one
    tap("library:locked")
    tag("pin")
    assertFalse(has("grid"))
    keys("000000")
    tag("problem")
    keys("111111")
    tag("tile")

    // In the background
    before = locks()
    device.pressHome()
    awaitLock(before)
    launch()
    tag("library:locked")
    assertFalse(has("grid") || has("pin"))

    // With the screen
    tap("library:locked")
    keys("111111")
    tag("tile")
    before = locks()
    device.sleep()
    awaitLock(before)
    device.wakeUp()
    shell("wm dismiss-keyguard")
    launch()
    device.waitForIdle()
    assertFalse(has("grid"))

    // The process ends while it is open.
    if (!has("library:locked")) device.pressBack()
    tap("library:locked")
    keys("111111")
    tag("tile")
    before = locks()
    shell("am force-stop $APP")
    launch()
    tag("signed-in")
    awaitLock(before)
    assertFalse(has("grid"))

    // Without the server
    openLibrary()
    tag("pin")
    forwarder.mode = Forwarder.Mode.Refuse
    shell("am force-stop $APP")
    launch()
    openLibrary()
    tag("offline", 30_000)
    assertFalse(has("pin") || has("grid"))
    forwarder.mode = Forwarder.Mode.Forward
    tag("pin", 70_000)

    // Out of it
    keys("111111")
    tag("tile").click()
    tap("action:Lock")
    tag("empty")
    val seen = JSONObject(http("GET", "/assets/$photo", ""))
    assertEquals("timeline", seen.getString("visibility"))
  }

  @Test
  fun sharedItIsInNoPreview() {
    openLibrary()
    keys("111111")
    keys("111111")
    tag("tile").click()
    tap("action:Share")
    assertTrue("the list of apps", device.wait(Until.hasObject(By.pkg(Regex("android|com.android.intentresolver").toPattern())), TIMEOUT))
    Thread.sleep(4_000)
    assertEquals("the photo is not in it", 0, reds())
    device.pressBack()
    tag("grid")
    shell("am force-stop $APP")
    launch()
    tag("signed-in")
    Thread.sleep(2_000)
  }

  @Test
  fun noLinkLeadsThere() {
    openLibrary()
    keys("111111")
    keys("111111")
    tag("tile")
    device.pressBack()
    tag("library:locked")
    for (link in listOf("noodle-gallery://locked", "immich://asset?id=$photo")) {
      shell("am start -W -a android.intent.action.VIEW -d '$link' -n $ACTIVITY")
      device.waitForIdle()
      assertFalse(link, has("grid") || has("tile") || has("pin"))
    }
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
