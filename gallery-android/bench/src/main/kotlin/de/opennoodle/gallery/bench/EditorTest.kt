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
 * The editor in the build that ships, against the three servers (slice 34): a turn saved from the viewer reaches the server's edits
 * and the viewer stays; colours only where Gallery keeps them apart; the editor comes back after the process died; a turn of a
 * selection; and without the server the editor does not open. Run like [ConnectTest].
 */
@RunWith(Parameterized::class)
class EditorTest(private val variant: String, private val server: Int) {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val device = UiDevice.getInstance(instrumentation)
  private val forwarder = Forwarder(FRONT, server + offset)
  private lateinit var token: String
  private lateinit var photo: String

  private fun shell(command: String) = device.executeShellCommand(command).trim()

  private fun http(method: String, path: String, body: ByteArray = ByteArray(0), type: String = "application/json"): String =
    Socket(InetAddress.getByName("127.0.0.1"), server + offset).use { socket ->
      val authorization = if (::token.isInitialized) "Authorization: Bearer $token\r\n" else ""
      socket.getOutputStream().write(
        ("$method /api$path HTTP/1.0\r\nHost: 127.0.0.1\r\nAccept: application/json\r\n${authorization}Content-Type: $type\r\nContent-Length: ${body.size}\r\n\r\n").toByteArray() + body,
      )
      val answer = socket.getInputStream().readBytes().decodeToString()
      assertTrue("$method $path $answer", Regex("HTTP/1.1 2..").matchesAt(answer, 0))
      answer.substringAfter("\r\n\r\n")
    }

  private fun http(method: String, path: String, body: String) = http(method, path, body.toByteArray())

  /** Two colours, left and right, 96 by 64: a turn shows. */
  private fun png(): ByteArray {
    val out = ByteArrayOutputStream()
    fun chunk(kind: String, data: ByteArray) {
      val body = kind.toByteArray() + data
      val crc = CRC32().apply { update(body) }.value
      out.write(byteArrayOf((data.size shr 24).toByte(), (data.size shr 16).toByte(), (data.size shr 8).toByte(), data.size.toByte()) + body + ByteArray(4) { (crc shr (24 - 8 * it)).toByte() })
    }
    out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))
    val width = 96
    val height = 64
    chunk("IHDR", byteArrayOf(0, 0, 0, width.toByte(), 0, 0, 0, height.toByte(), 8, 2, 0, 0, 0))
    val row = 1 + width * 3
    val rows = ByteArray(height * row) { i ->
      val x = (i % row - 1) / 3
      val c = (i % row - 1) % 3
      when {
        i % row == 0 -> 0
        x < width / 2 -> if (c == 0) 0xe0.toByte() else 0x30
        else -> if (c == 2) 0xe0.toByte() else 0x30
      }
    }
    val packed = ByteArray(rows.size + 1024)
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

  private fun tiles(): List<UiObject2> = device.wait(Until.findObjects(tile), TIMEOUT).orEmpty()

  /** The server's edits of the photo, as "crop,mirror,rotate:90". */
  private fun edits(): String {
    val list = JSONObject(http("GET", "/assets/$photo/edits", "")).getJSONArray("edits")
    return (0 until list.length()).joinToString(",") { i ->
      val edit = list.getJSONObject(i)
      val action = edit.getString("action")
      if (action == "rotate") "rotate:${edit.getJSONObject("parameters").getInt("angle")}" else action
    }
  }

  private fun awaitServer(what: String, check: () -> Boolean) {
    val deadline = System.currentTimeMillis() + TIMEOUT
    while (!check()) {
      if (System.currentTimeMillis() > deadline) fail(what)
      Thread.sleep(250)
    }
  }

  private fun openViewer() {
    tiles().first().click()
    tag("viewer")
    // A tap shows the bar where it hid.
    if (device.wait(Until.findObject(By.res("bar:Edit")), 3_000) == null) tap("viewer-pages")
  }

  private fun kill() {
    device.pressHome()
    Thread.sleep(2_000)
    val deadline = System.currentTimeMillis() + TIMEOUT
    while (shell("pidof $APP").isNotEmpty() && System.currentTimeMillis() < deadline) {
      shell("am kill $APP")
      Thread.sleep(200)
    }
    launch()
  }

  @Before
  fun signedIn() {
    assumeTrue("not asked for $variant", variant in InstrumentationRegistry.getArguments().getString("servers").orEmpty().split(','))
    val name = "editor-${System.nanoTime()}@test.local"
    token = JSONObject(http("POST", "/auth/login", """{"email":"alice@test.local","password":"password"}""")).getString("accessToken")
    http("POST", "/admin/users", """{"email":"$name","password":"password","name":"Edda","shouldChangePassword":false}""")
    token = JSONObject(http("POST", "/auth/login", """{"email":"$name","password":"password"}""")).getString("accessToken")
    photo = upload()
    // Its size and pictures have to be made.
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
    assertEquals(1, device.wait(Until.findObjects(tile), 60_000).orEmpty().size)
  }

  @After
  fun stop() {
    forwarder.close()
    shell("pm clear $APP")
  }

  @Test
  fun aTurnFromTheViewerReachesTheServerAndTheViewerStays() {
    openViewer()
    tap("bar:Edit")
    tag("editor")
    assertFalse("nothing to save yet", tag("save").isEnabled)
    tap("rotate-right")
    tap("save")
    awaitServer("turned on the server") { edits() == "rotate:90" }
    assertTrue("the editor closes", device.wait(Until.gone(By.res("editor")), TIMEOUT))
    tag("viewer")
    // Colours are Gallery's, from 5.11.1: the older one and stock Immich are never asked.
    openEditorAgain()
    assertEquals(variant == "gallery", device.wait(Until.hasObject(By.res("tool-Adjust")), 3_000) == true)
    if (variant == "gallery") {
      tap("tool-Adjust")
      tap("invert")
      tap("save")
      awaitServer("inverted on the server") { JSONObject(http("GET", "/assets/$photo/adjust", "")).getBoolean("invert") }
      assertEquals("the turn stays", "rotate:90", edits())
    } else {
      tap("editor-close")
    }
  }

  private fun openEditorAgain() {
    if (device.wait(Until.findObject(By.res("bar:Edit")), 3_000) == null) tap("viewer-pages")
    tap("bar:Edit")
    tag("editor")
  }

  @Test
  fun theEditorIsThereAfterTheProcessDied() {
    openViewer()
    tap("bar:Edit")
    tag("editor")
    tap("flip-horizontal")
    tap("rotate-left")
    kill()
    device.wait(Until.findObject(By.text("Ok")), 5_000)?.click()
    tag("editor", 60_000)
    assertTrue("the changes are still there to save", device.wait(Until.hasObject(By.res("save").enabled(true)), TIMEOUT))
    tap("undo")
    tap("save")
    awaitServer("mirrored on the server") { edits() == "mirror" }
  }

  @Test
  fun aSelectionTurnsKeepingItsOtherEdits() {
    http("PUT", "/assets/$photo/edits", """{"edits":[{"action":"mirror","parameters":{"axis":"horizontal"}}]}""")
    awaitServer("mirrored") { edits() == "mirror" }
    tiles().first().longClick()
    tag("clear-selection")
    tap("action:more")
    tag("action-sheet")
    if (!device.hasObject(By.res("sheet:Rotate"))) device.findObject(By.res("action-sheet"))?.findObject(By.scrollable(true))?.scrollUntil(Direction.DOWN, Until.findObject(By.res("sheet:Rotate")))
    tap("sheet:Rotate")
    tap("rotate-180")
    awaitServer("turned half, mirror kept") { edits() == "mirror,rotate:180" }
    assertTrue(device.wait(Until.gone(By.res("clear-selection")), TIMEOUT))
  }

  @Test
  fun withoutTheServerTheEditorDoesNotOpen() {
    forwarder.mode = Forwarder.Mode.Refuse
    shell("am force-stop $APP")
    launch()
    tag("page:Photos")
    Thread.sleep(6_000)
    openViewer()
    assertFalse("dimmed", tag("bar:Edit").isEnabled)
    val sent = forwarder.sent.size
    tag("bar:Edit").click()
    Thread.sleep(1_000)
    assertFalse(device.hasObject(By.res("editor")))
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
