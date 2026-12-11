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
 * The details sheet of the build that ships against real servers (slice 23): a description, stars, a tag and another zone reach the
 * server; the sheet is open again after the process died; without the server it says so and changes nothing; a selection gets a new
 * date and a tag. Run like [LockedTest].
 */
@RunWith(Parameterized::class)
class DetailsTest(private val variant: String, private val server: Int) {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val device = UiDevice.getInstance(instrumentation)
  private val forwarder = Forwarder(FRONT, server + offset)
  private lateinit var token: String
  private lateinit var photos: List<String>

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
    val rows = ByteArray(64 * (1 + 64 * 3)) { if (it % 193 == 0) 0 else ((it * 7) % 251).toByte() }
    val packed = ByteArray(16384)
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

  private fun asset(id: String) = JSONObject(http("GET", "/assets/$id", ""))
  private fun exif(id: String) = asset(id).optJSONObject("exifInfo") ?: JSONObject()

  private fun tag(tag: String, timeout: Long = TIMEOUT): UiObject2 {
    val found = device.wait(Until.findObject(By.res(tag)), timeout)
    if (found == null) {
      val out = ByteArrayOutputStream()
      device.dumpWindowHierarchy(out)
      val seen = Regex("resource-id=\"([^\"]+)\"").findAll(out.toString()).map { it.groupValues[1] }.filter { it.isNotBlank() }.toList()
      fail("$tag; seen $seen")
    }
    return found!!
  }

  private fun has(tag: String) = device.hasObject(By.res(tag))

  /** Into view in the sheet first. */
  private fun inSheet(tag: String): UiObject2 {
    // The sheet is drawn anew while the server answers: what was found of it goes stale.
    repeat(4) {
      // Up past the top would take the sheet away, as a finger does.
      for (way in listOf(Direction.DOWN)) {
        if (has(tag)) return tag(tag)
        try {
          device.findObject(By.res("viewer-details"))?.findObject(By.scrollable(true))?.scrollUntil(way, Until.findObject(By.res(tag)))
        } catch (_: StaleObjectException) {
        }
      }
    }
    return tag(tag)
  }

  /** At the top of a sheet that opens anew. */
  private fun atTop(tag: String): UiObject2 {
    if (!has(tag)) {
      device.pressBack()
      assertTrue(device.wait(Until.gone(By.res("photo-details")), TIMEOUT))
      if (!has("viewer-menu")) tap("viewer-pages")
      tap("viewer-menu")
      tap("menu:OpenInfo")
    }
    return tag(tag)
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

  private fun awaitServer(what: String, check: () -> Boolean) {
    val deadline = System.currentTimeMillis() + 60_000
    while (!runCatching(check).getOrDefault(false)) {
      if (System.currentTimeMillis() > deadline) fail(what)
      Thread.sleep(500)
    }
  }

  private fun launch() = shell("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $ACTIVITY")

  private val tile = By.clazz("android.widget.ImageView").descStartsWith("Image")

  private fun tiles(): List<UiObject2> = device.wait(Until.findObjects(tile), TIMEOUT).orEmpty().sortedWith(compareBy({ it.visibleBounds.top }, { it.visibleBounds.left }))

  private fun openDetails() {
    tiles().first().click()
    tag("viewer")
    // Android explains the full screen once.
    device.wait(Until.findObject(By.res("com.android.systemui:id/ok")), 3_000)?.click()
    if (!has("viewer-menu")) tap("viewer-pages")
    tap("viewer-menu")
    tap("menu:OpenInfo")
    tag("photo-details")
  }

  private fun kill() {
    device.pressHome()
    device.wait(Until.gone(By.pkg(APP)), TIMEOUT)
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
    val name = "details-${System.nanoTime()}@test.local"
    token = JSONObject(http("POST", "/auth/login", """{"email":"alice@test.local","password":"password"}""")).getString("accessToken")
    http("POST", "/admin/users", """{"email":"$name","password":"password","name":"Dora","shouldChangePassword":false}""")
    token = JSONObject(http("POST", "/auth/login", """{"email":"$name","password":"password"}""")).getString("accessToken")
    // Stars and tags are the user's choice, synced to the app.
    http("PUT", "/users/me/preferences", """{"ratings":{"enabled":true},"tags":{"enabled":true}}""")
    photos = List(2) { upload() }
    awaitServer("the server read the files") { photos.all { exif(it).has("fileSizeInByte") } }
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
    device.waitForIdle()
    if ("mInputShown=true" in shell("dumpsys input_method")) device.pressBack()
    // Enter does not always reach the form while the keyboard goes.
    if (device.wait(Until.findObject(By.res(java.util.regex.Pattern.compile("plain-http|signed-in|not-now"))), 5_000) == null && has("login")) tap("login")
    if (device.wait(Until.findObject(By.res("plain-http")), TIMEOUT) != null) {
      if (!device.hasObject(By.res("confirm"))) device.findObject(By.scrollable(true))?.scrollUntil(Direction.DOWN, Until.findObject(By.res("confirm")))
      device.waitForIdle()
      tap("confirm")
    }
    val shown = device.wait(Until.findObject(By.res(java.util.regex.Pattern.compile("signed-in|not-now"))), TIMEOUT)
    assertNotNull("signed in", shown)
    if (shown!!.resourceName == "not-now") shown.click()
    tag("signed-in")
    assertEquals(2, device.wait(Until.findObjects(tile), 60_000).orEmpty().size)
  }

  @After
  fun stop() {
    forwarder.close()
    device.setOrientationNatural()
    device.unfreezeRotation()
    shell("pm clear $APP")
  }

  @Test
  fun changesReachTheServerAndTheSheetComesBack() {
    openDetails()
    tag("details-date")

    // A description, written where it is shown
    type("details-description", "By the lake")
    // The keyboard goes, then the sheet: leaving the field saves it.
    if ("mInputShown=true" in shell("dumpsys input_method")) device.pressBack()
    device.pressBack()
    assertTrue(device.wait(Until.gone(By.res("photo-details")), TIMEOUT))
    if (!has("viewer-menu")) tap("viewer-pages")
    tap("viewer-menu")
    tap("menu:OpenInfo")
    awaitServer("the description") { photos.any { exif(it).optString("description") == "By the lake" } }
    val id = photos.first { exif(it).optString("description") == "By the lake" }

    // Stars
    inSheet("details-star-3").click()
    awaitServer("three stars") { exif(id).optInt("rating") == 3 }

    // A tag that is made here
    inSheet("details-add-tag").click()
    type("tag-search", "lake/evening")
    tap("tag-create")
    tap("tag-save")
    awaitServer("the tag") { asset(id).optJSONArray("tags")?.let { tags -> (0 until tags.length()).any { tags.getJSONObject(it).getString("value") == "lake/evening" } } == true }
    inSheet("tag-lake/evening")

    // Another zone, with its offset on that day
    atTop("details-edit-date").click()
    tap("zone-field")
    type("zone-search", "Kolkata")
    device.wait(Until.findObject(By.text("Asia/Kolkata")), TIMEOUT).click()
    tap("date-time-save")
    awaitServer("the zone") { exif(id).optString("timeZone").let { "+5:30" in it || "+05:30" in it || "Kolkata" in it } }

    // The sheet is open again after the process died.
    kill()
    device.wait(Until.findObject(By.text("Ok")), 5_000)?.click()
    tag("photo-details")
    inSheet("tag-lake/evening")

    // Without the server it is said, and nothing is offered that cannot be done.
    forwarder.mode = Forwarder.Mode.Refuse
    atTop("details-date")
    tag("details-offline", 60_000)
    assertFalse("the date stays as it is", atTop("details-edit-date").isEnabled)
    forwarder.mode = Forwarder.Mode.Forward
    assertTrue("back with the server", device.wait(Until.gone(By.res("details-offline")), 70_000))
  }

  @Test
  fun aSelectionGetsADateAndATag() {
    tiles()[0].longClick()
    tag("clear-selection")
    tiles()[1].click()
    pick("EditDateTime")
    tag("date-time-dialog")
    tap("zone-field")
    type("zone-search", "Kathmandu")
    device.wait(Until.findObject(By.text("Asia/Kathmandu")), TIMEOUT).click()
    tap("date-time-save")
    awaitServer("both in Kathmandu") { photos.all { exif(it).optString("timeZone").let { zone -> "+5:45" in zone || "+05:45" in zone || "Kathmandu" in zone } } }

    tiles()[0].longClick()
    tag("clear-selection")
    tiles()[1].click()
    pick("Tag")
    type("tag-search", "both")
    tap("tag-create")
    tap("tag-save")
    awaitServer("both tagged") {
      photos.all { id -> asset(id).optJSONArray("tags")?.let { tags -> (0 until tags.length()).any { tags.getJSONObject(it).getString("value") == "both" } } == true }
    }
  }

  /** On the bar, or in its sheet. */
  private fun pick(action: String) {
    device.waitForIdle()
    if (has("action:$action")) return tap("action:$action")
    tap("action:more")
    tag("action-sheet")
    if (!has("sheet:$action")) device.findObject(By.res("action-sheet"))?.findObject(By.scrollable(true))?.scrollUntil(Direction.DOWN, Until.findObject(By.res("sheet:$action")))
    tap("sheet:$action")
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
