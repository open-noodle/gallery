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
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.Socket
import java.util.UUID
import java.util.regex.Pattern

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
    val deadline = System.currentTimeMillis() + 60_000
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

  /** Where it is once it has come to rest: shelves that arrive move what is below them. */
  private fun tap(tag: String, timeout: Long = TIMEOUT) {
    var before: android.graphics.Rect? = null
    repeat(20) {
      val now = of(tag, timeout) { it.visibleBounds }
      if (now == before) return of(tag, timeout) { it.click() }
      before = now
      Thread.sleep(250)
    }
    of(tag, timeout) { it.click() }
  }

  /** Only into a field that has the focus: the keyboard moves it while it comes. */
  private fun type(tag: String, text: String) {
    repeat(4) {
      try {
        tap(tag)
        if (device.wait(Until.hasObject(By.res(tag).focused(true)), 3_000) != true) return@repeat
        device.waitForIdle()
        tag(tag).text = text
        return
      } catch (_: StaleObjectException) {
      }
    }
    fail("$tag does not take the focus")
  }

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
    type("address", "http://127.0.0.1:$FRONT")
    tap("next")
    type("email", "alice@test.local")
    type("password", "password")
    device.pressEnter()
    // Where the keyboard's key does not send it, the button does.
    if (device.wait(Until.findObject(By.res(Pattern.compile("confirm|signed-in|not-now"))), 5_000) == null) {
      device.pressBack()
      tap("login")
    }
    // A warning about a plain address, where the app gives one.
    device.wait(Until.findObject(By.res(Pattern.compile("confirm|signed-in|not-now"))), 30_000)?.takeIf { it.resourceName == "confirm" }?.click()
    // After the first sign-in the app asks for what backup needs; not what is tested here.
    val shown = device.wait(Until.findObject(By.res(Pattern.compile("signed-in|not-now"))), 30_000)
    assertNotNull("signed in", shown)
    if (shown.resourceName == "not-now") shown.click()
    tag("signed-in")
  }

  /** What the screen showed when it failed, in the app's own folder, for whoever looks: in /data/local/tmp. */
  @get:Rule val watcher = object : TestWatcher() {
    override fun failed(e: Throwable?, description: Description) {
      shell("screencap -p /data/local/tmp/library-$variant.png")
      shell("uiautomator dump /data/local/tmp/library-$variant.xml")
    }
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
    tag("pin:Photos(list=Trash)")

    // Without the server the trash is there, its actions say why they cannot be done.
    forwarder.mode = Forwarder.Mode.Refuse
    shell("am force-stop $APP")
    launch()
    tap("tab:Library")
    scrollTo("library:Trash")
    tap("library:Trash", 30_000)
    tag("list-page")
    tap("trash-menu")
    assertFalse(of("restore-all") { it.isEnabled })

    // Back online the open menu says so by itself, the server restores them, and the page empties.
    forwarder.mode = Forwarder.Mode.Forward
    until("online again", true) { of("restore-all", 60_000) { it.isEnabled } }
    tap("restore-all")
    tap("confirm")
    until("restored on the server", listOf(false, false)) { photos.drop(1).map(::isTrashed) }
    tag("empty", 30_000)
  }

  /** Taps [tag] until [shows] is there: a tap while the page still settles from a swipe only stops it. */
  private fun tapFor(tag: String, shows: String) {
    repeat(4) {
      tap(tag)
      if (device.wait(Until.findObject(By.res(shows)), 4_000) != null) return
    }
    tag(shows)
  }

  /** Scrolls back up until [tag] is in sight below the app bar. */
  private fun scrollUpTo(tag: String) {
    repeat(10) {
      val bounds = device.findObject(By.res(tag))?.visibleBounds
      if (bounds != null && bounds.top > device.displayHeight * .12) return
      device.swipe(device.displayWidth / 2, (device.displayHeight * .35).toInt(), device.displayWidth / 2, (device.displayHeight * .7).toInt(), 20)
      device.waitForIdle()
    }
  }

  private fun bounds(tag: String) = of(tag) { it.visibleBounds }

  /**
   * The Collections page draws from its layout (#1425, slice 9): untouched, it is today's page in today's order, but for Favorites,
   * Videos and Recently added, three tiles of one cell side by side; the Pinned row keeps its "+" and what is pinned in it across the
   * process, in the settings the app keeps.
   */
  @Test
  fun collectionsPage() {
    tap("tab:Library")
    tag("quick:Favorites", 60_000)
    val pinned = bounds("collections-pinned")
    val tiles = listOf("Favorites", "Videos", "RecentlyAdded").map { bounds("quick:$it") }
    assertTrue("the tiles under the Pinned row: $pinned ${tiles[0]}", pinned.bottom < tiles[0].top)
    // Albums, where the bar has no tab of it, between them (an untouched Albums follows the bar).
    device.findObject(By.res("collections-albums"))?.visibleBounds?.let { albums ->
      assertTrue("pinned above the albums: $pinned $albums", pinned.bottom <= albums.top)
      assertTrue("the tiles under the albums: $albums ${tiles[0]}", albums.bottom < tiles[0].top)
    }
    assertEquals("one row", 1, tiles.map { it.top }.distinct().size)
    assertTrue("side by side: $tiles", tiles.zipWithNext().all { (a, b) -> a.right < b.left })
    assertTrue("as wide as each other, to a pixel: $tiles", tiles.maxOf { it.width() } - tiles.minOf { it.width() } <= 1)
    assertTrue("a cell, not a third of the page: ${tiles[0]}", tiles[0].width() * 3 < device.displayWidth * 2 / 3)
    // People under the tiles, where both are in sight at once; there either way.
    device.findObject(By.res("collections-people"))?.visibleBounds?.let { people -> assertTrue("people under the tiles: $people", people.top >= tiles[0].bottom) }
    scrollTo("collections-people")

    // Pinned in the row, and still there after the process ended; the page is drawn as before.
    device.swipe(device.displayWidth / 2, device.displayHeight / 3, device.displayWidth / 2, device.displayHeight * 5 / 6, 10)
    tapFor("add-pin", "add-pin-sheet")
    // Found by name: on a short screen it is below the sheet's fold.
    of("pin-query") { it.text = "Videos" }
    tap("candidate:Photos(list=Videos)")
    tag("pin:Photos(list=Videos)")
    kill()
    launch()
    tap("tab:Library")
    tag("pin:Photos(list=Videos)")
    tag("add-pin")
    assertEquals("the same tiles", tiles.map { it.width() to it.height() }, listOf("Favorites", "Videos", "RecentlyAdded").map { bounds("quick:$it").let { b -> b.width() to b.height() } })
  }

  /**
   * Edit mode of the Collections page (#1425, slice 10): Favorites made small from its menu is two cells wide; People hidden by its − is
   * listed under Hidden; both still so after the process ended; Reset, confirmed, brings the untouched page back.
   */
  @Test
  fun collectionsEditing() {
    tap("tab:Library")
    tag("quick:Favorites", 60_000)
    val tile = bounds("collections-favorites")
    of("collections-favorites") { it.longClick() }
    tapFor("menu-size", "menu-size-small")
    tap("menu-size-small")
    device.wait(Until.gone(By.res("widget-menu")), TIMEOUT)
    val small = bounds("collections-favorites")
    assertTrue("two cells across: $tile $small", small.width() > tile.width() * 3 / 2 && small.height() > tile.height() * 3 / 2)

    scrollTo("collections-edit")
    tapFor("collections-edit", "collections-done")
    scrollUpTo("hide-people")
    tap("hide-people")
    assertTrue("people gone", device.wait(Until.gone(By.res("collections-people")), TIMEOUT))
    scrollTo("collections-restore-people")
    tag("collections-restore-people")
    scrollTo("collections-done")
    tap("collections-done")
    assertTrue("out of edit mode", device.wait(Until.gone(By.res("collections-done")), TIMEOUT))

    kill()
    launch()
    tap("tab:Library")
    tag("collections-favorites", 60_000)
    assertEquals("still small", small.width() to small.height(), bounds("collections-favorites").let { it.width() to it.height() })
    scrollTo("collections-edit")
    tapFor("collections-edit", "collections-done")
    scrollTo("collections-restore-people")
    tag("collections-restore-people")
    scrollTo("collections-reset")
    tapFor("collections-reset", "confirm")
    tap("confirm")
    assertTrue("nothing hidden", device.wait(Until.gone(By.res("collections-restore-people")), TIMEOUT))
    scrollTo("collections-done")
    tap("collections-done")
    device.swipe(device.displayWidth / 2, device.displayHeight / 3, device.displayWidth / 2, device.displayHeight * 5 / 6, 10)
    device.swipe(device.displayWidth / 2, device.displayHeight / 3, device.displayWidth / 2, device.displayHeight * 5 / 6, 10)
    assertEquals("a tile again", tile.width() to tile.height(), bounds("collections-favorites").let { it.width() to it.height() })
    scrollTo("collections-people")
    tag("collections-people")
  }

  /**
   * Places at each size (#1425, slice 10), from its menu: small the clustered map; large and extra large a grid of place cards with no
   * map, which a sideways swipe scrolls to the card that opens every place, while a vertical swipe on it scrolls the page. A card opens
   * its place. Pictures of each go to /data/local/tmp/gna-1425 for the contact sheet.
   */
  @Test
  fun collectionsPlacesSizes() {
    tap("tab:Library")
    tag("quick:Favorites", 60_000)
    shell("mkdir -p /data/local/tmp/gna-1425")
    for (wire in listOf("small", "large", "xlarge")) {
      scrollTo("collections-places")
      of("collections-places") { it.longClick() }
      tapFor("menu-size", "menu-size-$wire")
      tap("menu-size-$wire")
      device.wait(Until.gone(By.res("widget-menu")), TIMEOUT)
      val shown = if (wire == "small") "places-widget-map" else "places-grid"
      scrollUpTo(shown)
      scrollTo(shown)
      tag(shown)
      if (wire != "small") {
        assertFalse("no map", device.hasObject(By.res("places-widget-map")))
        assertNotNull("a place card", device.wait(Until.findObject(By.res(Pattern.compile("place:.*"))), TIMEOUT))
      }
      Thread.sleep(2_000)
      shell("screencap -p /data/local/tmp/gna-1425/places-$wire.png")
    }
    // Extra large: up and down on the grid is the page's; sideways is the grid's, to its end.
    val grid = bounds("places-grid")
    device.swipe(grid.centerX(), grid.centerY(), grid.centerX(), grid.centerY() - grid.height() / 3, 20)
    Thread.sleep(800)
    // What is seen of it moved up: its bottom (its top may already be under the page's top).
    assertTrue("the page scrolled: $grid ${bounds("places-grid")}", bounds("places-grid").bottom < grid.bottom - 20)
    repeat(6) {
      if (device.hasObject(By.res("places-all"))) return@repeat
      tag("places-grid").swipe(androidx.test.uiautomator.Direction.LEFT, .9f)
      Thread.sleep(500)
    }
    // Where every card fits across (few places, many rows), the card is the top of the last column, up the page from what is in sight.
    scrollUpTo("places-all")
    tapFor("places-all", "places")
  }

  /**
   * Recently added at medium (#1425, slice 10) is a mosaic of its latest photos: a tap on the third opens the viewer over Collections,
   * a swipe goes on to the next photo of the list, and closing it is Collections again, with no page pushed underneath. A picture of the
   * mosaic and of the viewer go to /data/local/tmp/gna-1425.
   */
  @Test
  fun collectionsMosaic() {
    tap("tab:Library")
    tag("quick:RecentlyAdded", 60_000)
    of("collections-recentlyAdded") { it.longClick() }
    tapFor("menu-size", "menu-size-medium")
    tap("menu-size-medium")
    device.wait(Until.gone(By.res("widget-menu")), TIMEOUT)
    scrollTo("pin-photo-2")
    assertEquals("five photos", 5, (0 until 9).count { device.wait(Until.findObject(By.res("pin-photo-$it")), 3_000) != null })
    shell("mkdir -p /data/local/tmp/gna-1425")
    Thread.sleep(1_500)
    shell("screencap -p /data/local/tmp/gna-1425/mosaic-medium.png")
    tapFor("pin-photo-2", "viewer")
    tag("viewer-pages")
    Thread.sleep(1_500)
    shell("screencap -p /data/local/tmp/gna-1425/mosaic-viewer.png")
    val first = shell("md5sum /data/local/tmp/gna-1425/mosaic-viewer.png").substringBefore(' ')
    tag("viewer-pages").swipe(androidx.test.uiautomator.Direction.LEFT, .8f)
    Thread.sleep(1_500)
    shell("screencap -p /data/local/tmp/gna-1425/mosaic-next.png")
    val next = shell("md5sum /data/local/tmp/gna-1425/mosaic-next.png").substringBefore(' ')
    assertTrue("still in the viewer, on another photo", device.hasObject(By.res("viewer")) && next != first)
    device.pressBack()
    assertTrue("closed", device.wait(Until.gone(By.res("viewer")), TIMEOUT))
    // Collections, not the list's page: the mosaic is there to tap again.
    tag("pin-photo-2")
    tag("collections-recentlyAdded")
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
