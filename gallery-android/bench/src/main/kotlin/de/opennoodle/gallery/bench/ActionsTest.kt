package de.opennoodle.gallery.bench

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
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

/**
 * The actions of a selection in the build that ships, against the three servers: favorite, archive and back, the trash and back,
 * download, stack, and nothing asked without the server. Run like [ConnectTest].
 */
@RunWith(Parameterized::class)
class ActionsTest(private val variant: String, private val server: Int) {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val device = UiDevice.getInstance(instrumentation)
  private val forwarder = Forwarder(FRONT, server + offset)
  private lateinit var token: String
  private lateinit var photos: List<String>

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


  private fun launch() = shell("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $ACTIVITY")

  private val tile = By.clazz("android.widget.ImageView").descStartsWith("Image")

  private fun tiles(): List<UiObject2> = device.wait(Until.findObjects(tile), TIMEOUT).orEmpty().sortedWith(compareBy({ it.visibleBounds.top }, { it.visibleBounds.left }))

  private fun select(count: Int) {
    device.waitForIdle()
    val some = tiles()
    assertTrue("${some.size} photos", some.size >= count)
    some[0].longClick()
    tag("clear-selection")
    for (i in 1 until count) tiles()[i].click()
    if (device.wait(Until.findObject(By.desc("$count selected")), TIMEOUT) == null) {
      val out = java.io.ByteArrayOutputStream()
      device.dumpWindowHierarchy(out)
      val seen = Regex("(resource-id|content-desc)=\"([^\"]+)\"").findAll(out.toString()).map { it.groupValues[2] }.filter { it.isNotBlank() }.toList()
      fail("$count selected; seen $seen")
    }
  }

  private fun asset(id: String) = JSONObject(http("GET", "/assets/$id", ""))

  /** The server comes to say so. */
  private fun awaitServer(what: String, check: () -> Boolean) {
    val deadline = System.currentTimeMillis() + TIMEOUT
    while (!check()) {
      if (System.currentTimeMillis() > deadline) fail(what)
      Thread.sleep(250)
    }
  }

  private fun undo() = find(By.text("Undo")).click()

  private fun find(selector: androidx.test.uiautomator.BySelector): UiObject2 = device.wait(Until.findObject(selector), TIMEOUT).also { assertNotNull("$selector", it) }

  private fun more(action: String) {
    tap("action:more")
    tag("action-sheet")
    if (!has("sheet:$action")) device.findObject(By.res("action-sheet"))?.findObject(By.scrollable(true))?.scrollUntil(Direction.DOWN, Until.findObject(By.res("sheet:$action")))
    tap("sheet:$action")
  }

  private fun inDownloads(): Set<String> = shell("ls /sdcard/DCIM/Immich").lines().filter { it.isNotBlank() && "No such file" !in it }.toSet()

  @Before
  fun signedIn() {
    assumeTrue("not asked for $variant", variant in InstrumentationRegistry.getArguments().getString("servers").orEmpty().split(','))
    val name = "actions-${System.nanoTime()}@test.local"
    token = JSONObject(http("POST", "/auth/login", """{"email":"alice@test.local","password":"password"}""")).getString("accessToken")
    http("POST", "/admin/users", """{"email":"$name","password":"password","name":"Ada","shouldChangePassword":false}""")
    token = JSONObject(http("POST", "/auth/login", """{"email":"$name","password":"password"}""")).getString("accessToken")
    photos = List(3) { upload() }
    // Their pictures have to be made.
    Thread.sleep(6_000)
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
    // Whatever comes between: a warning to confirm, and after the first sign-in what backup needs (as CollectionsTest).
    val deadline = System.currentTimeMillis() + TIMEOUT * 3
    while (System.currentTimeMillis() < deadline) {
      val shown = device.wait(Until.findObject(By.res(java.util.regex.Pattern.compile("signed-in|not-now|confirm"))), 3_000)
      if (shown == null) {
        if (device.findObject(By.res("plain-http")) != null) device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4, device.displayWidth / 2, device.displayHeight / 4, 20)
        continue
      }
      if ((runCatching { shown.resourceName }.getOrNull() ?: continue) == "signed-in") break
      runCatching { shown.click() }
      device.waitForIdle()
    }
    tag("page:Photos")
    assertEquals(3, device.wait(Until.findObjects(tile), 60_000).orEmpty().size)
  }

  @After
  fun stop() {
    forwarder.close()
    shell("pm clear $APP")
  }

  @Test
  fun eachActionReachesTheServerAndUndoes() {
    // Favorite
    select(2)
    tap("action:Favorite")
    awaitServer("two favorites") { photos.count { asset(it).getBoolean("isFavorite") } == 2 }
    assertTrue(device.wait(Until.gone(By.res("clear-selection")), TIMEOUT))

    // Archive, and back
    select(1)
    more("Archive")
    awaitServer("one archived") { photos.count { asset(it).getString("visibility") == "archive" } == 1 }
    undo()
    awaitServer("none archived") { photos.none { asset(it).getString("visibility") == "archive" } }

    // Into the trash, and back
    select(1)
    tap("action:Delete")
    awaitServer("one in the trash") { photos.count { asset(it).getBoolean("isTrashed") } == 1 }
    undo()
    awaitServer("none in the trash") { photos.none { asset(it).getBoolean("isTrashed") } }

    // Onto this phone, into DCIM/Immich
    val before = inDownloads()
    select(1)
    more("Download")
    find(By.textContains("Download complete"))
    val added = inDownloads() - before
    try {
      assertEquals("one new file", 1, added.size)
    } finally {
      for (file in added) shell("rm '/sdcard/DCIM/Immich/$file'")
    }

    // A stack of two
    select(2)
    more("Stack")
    awaitServer("stacked") { photos.count { !asset(it).isNull("stack") } >= 1 }

    // Without the server nothing is asked of it.
    forwarder.mode = Forwarder.Mode.Refuse
    shell("am force-stop $APP")
    launch()
    tag("page:Photos")
    Thread.sleep(6_000)
    select(1)
    tag("offline-note")
    assertFalse("dimmed, with why", tag("action:Favorite").isEnabled)
    val sent = forwarder.sent.size
    tap("action:Favorite")
    Thread.sleep(1_000)
    assertEquals("nothing was sent", sent, forwarder.sent.size)
  }

  companion object {
    private val offset = InstrumentationRegistry.getArguments().getString("offset")?.toInt() ?: 0
    private const val APP = "de.opennoodle.gallery.preview"
    private const val ACTIVITY = "$APP/de.opennoodle.gallery.app.MainActivity"
    private const val TIMEOUT = 20_000L
    private const val FRONT = 24_800

    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun variants() = listOf(arrayOf<Any>("gallery", 24_811), arrayOf<Any>("old", 24_812), arrayOf<Any>("immich", 24_813))
  }
}
