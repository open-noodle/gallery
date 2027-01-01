package de.opennoodle.gallery.bench

import android.graphics.Point
import android.graphics.Rect
import android.os.SystemClock
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.io.ByteArrayOutputStream
import java.util.regex.Pattern
import org.junit.Assert.fail

/**
 * The app as a user has it, driven by touch for [RealAppBenchmark]. It measures builds older than itself, so it knows only screens and
 * tags that v6.0.1 has too. What is not where it should be fails with the tags that are there: a gesture into nothing would be a very
 * fast one.
 */
class RealApp(private val device: UiDevice, private val port: Int) {
  private val width get() = device.displayWidth
  private val height get() = device.displayHeight

  fun shell(command: String): String = device.executeShellCommand(command).trim()

  fun has(tag: String) = device.hasObject(By.res(tag))

  fun missing(what: String): Nothing {
    val out = ByteArrayOutputStream()
    device.dumpWindowHierarchy(out)
    val seen = Regex("resource-id=\"([^\"]+)\"").findAll(out.toString()).map { it.groupValues[1] }.distinct().toList()
    fail("no $what; seen $seen")
    error("unreachable")
  }

  fun tag(tag: String, timeout: Long = TIMEOUT): UiObject2 = device.wait(Until.findObject(By.res(tag)), timeout) ?: missing(tag)

  fun gone(tag: String) {
    if (device.wait(Until.gone(By.res(tag)), TIMEOUT) != true) missing("end of $tag")
  }

  /** What is found goes stale while the screen is drawn anew. */
  private fun <T> steady(act: () -> T): T {
    repeat(5) {
      try {
        return act()
      } catch (_: StaleObjectException) {
        SystemClock.sleep(100)
      }
    }
    return act()
  }

  fun tap(tag: String) = steady { tag(tag).click() }

  private fun type(tag: String, text: String) {
    tap(tag)
    steady { tag(tag).text = text }
  }

  /** It may lie over what is wanted next. */
  private fun hideKeyboard() {
    device.waitForIdle()
    if ("mInputShown=true" in shell("dumpsys input_method")) device.pressBack()
    device.waitForIdle()
  }

  /** Without UiAutomator's wait for half a second of quiet before every look, which would be measured with what is waited for. */
  fun <T> atOnce(act: () -> T): T {
    val configurator = Configurator.getInstance()
    val before = configurator.waitForIdleTimeout
    configurator.waitForIdleTimeout = 0
    try {
      return act()
    } finally {
      configurator.waitForIdleTimeout = before
    }
  }

  // Photos

  /** The first photo there is, by what it says of itself: its kind and its date. */
  fun firstPhoto(): String = steady { photos().first().contentDescription }

  private fun photos(): List<UiObject2> =
    device.wait(Until.findObjects(PHOTO), TIMEOUT).orEmpty().ifEmpty { missing("photo") }.sortedWith(compareBy({ it.visibleBounds.top }, { it.visibleBounds.left }))

  fun year(photo: String): Int = Regex("\\b(?:19|20)\\d\\d\\b").find(photo)?.value?.toInt() ?: error("no year in \"$photo\"")

  /** The year of the first photo, given time to become [wanted]: after a jump the screen catches up. */
  fun yearOnceIn(wanted: Int): Int {
    val end = SystemClock.uptimeMillis() + TIMEOUT
    while (true) {
      val year = year(firstPhoto())
      if (year == wanted || SystemClock.uptimeMillis() > end) return year
      SystemClock.sleep(200)
    }
  }

  fun launch() {
    shell("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $ACTIVITY")
  }

  /** The newest photos on the screen, whatever was there before. */
  fun toTop() {
    // Out of a photo, its details or a search that a failed pass left open.
    repeat(4) {
      if (!has("viewer") && !has("search-close") && !has("search-hide-keyboard")) return@repeat
      device.pressBack()
      device.waitForIdle()
    }
    tap("tab:Photos")
    val deadline = SystemClock.uptimeMillis() + TIMEOUT
    // The first tap may only come back from another page.
    while (year(firstPhoto()) != NEWEST) {
      if (SystemClock.uptimeMillis() > deadline) fail("not at the top: ${firstPhoto()}")
      tap("tab:Photos")
      SystemClock.sleep(500)
    }
    device.waitForIdle()
  }

  fun fling(down: Boolean) {
    val (from, to) = if (down) .8f to .2f else .2f to .8f
    // 8 steps of 5 ms: a flick that keeps going when the finger is off.
    device.swipe(width / 2, (height * from).toInt(), width / 2, (height * to).toInt(), 8)
    SystemClock.sleep(900)
  }

  /** Holds the handle at the edge and moves it to [to] of the way down over [ms], then lets go there or, asked [andBack], where it was. */
  fun scrub(to: Float, ms: Int, andBack: Boolean, halfway: () -> Unit = {}) {
    // The handle shows itself once the list moves.
    device.swipe(width / 2, height / 2, width / 2, height / 2 - height / 10, 10)
    val track = steady { (device.wait(Until.findObject(SCRUBBER), TIMEOUT) ?: missing("scrubber")).visibleBounds }
    val x = track.right - 20f
    val steps = ms / 10
    val touch = Touch()
    touch.down(x, track.top + 4f)
    SystemClock.sleep(150)
    for (step in 1..steps) touch.move(x, track.top + 4f + (track.height() * to - 4f) * step / steps)
    halfway()
    if (andBack) for (step in steps downTo 0) touch.move(x, track.top + 4f + (track.height() * to - 4f) * step / steps)
    touch.up()
  }

  // A photo

  fun openPhoto() {
    steady { photos().first().click() }
    tag("viewer")
    // Android explains the full screen once.
    if (!knowsFullScreen) device.wait(Until.findObject(By.res("com.android.systemui:id/ok")), 3_000)?.click()
    knowsFullScreen = true
  }

  fun openDetails() {
    if (!has("viewer-menu")) tap("viewer-pages")
    tap("viewer-menu")
    tap("menu:OpenInfo")
    tag("photo-details")
  }

  /** Down the details until [to] is on the screen. */
  fun scrollDetails(to: String) {
    val bounds = steady { tag("photo-details").visibleBounds }
    repeat(8) {
      if (has(to)) return
      device.swipe(bounds.centerX(), (height * .8f).toInt(), bounds.centerX(), (height * .35f).toInt(), 20)
      SystemClock.sleep(300)
    }
    if (!has(to)) missing(to)
  }

  fun closeDetails() {
    device.pressBack()
    gone("photo-details")
  }

  fun nextPhoto() {
    device.swipe((width * .8f).toInt(), height / 2, (width * .2f).toInt(), height / 2, 12)
    SystemClock.sleep(700)
  }

  fun closeViewer() {
    device.pressBack()
    gone("viewer")
  }

  // The other pages

  /** The Collections tab from its top, whatever page of it was open. */
  fun openCollections() {
    repeat(4) {
      if (!has("library")) tap("tab:Library")
      device.waitForIdle()
      if (has("library")) return@repeat
    }
    tag("library")
    // Again goes to its top.
    tap("tab:Library")
    device.waitForIdle()
  }

  /** Scrolls slowly until [tag] stands clear of the bars. */
  fun reach(tag: String) {
    repeat(15) {
      if (clear(still { device.findObject(By.res(tag))?.visibleBounds })) return
      device.swipe(width / 2, (height * .7f).toInt(), width / 2, (height * .45f).toInt(), 25)
      device.waitForIdle()
    }
    missing("$tag clear of the bars")
  }

  /** Once it stays where it is: a tap on a list that still moves only stops it. */
  private fun still(bounds: () -> Rect?): Rect? {
    var last = steady(bounds)
    var same = 0
    repeat(30) {
      SystemClock.sleep(150)
      val now = steady(bounds)
      // What is not there yet need not stand still. What is there is told where it was a moment ago while its list still glides.
      same = if (now == last) same + 1 else 0
      if (same >= if (now == null) 1 else 3) return now
      last = now
    }
    return last
  }

  // On a tall screen the first row of a page stands at an eighth of it.
  private fun clear(bounds: Rect?) = bounds != null && bounds.centerY() in (height * .11f).toInt()..(height * .82f).toInt()

  fun awaitOne(what: Pattern) {
    device.wait(Until.hasObject(By.res(what)), TIMEOUT).let { if (it != true) missing(what.pattern()) }
  }

  /** Where one of them stands near the middle of the screen. Looked up before a tap is timed. */
  fun middle(what: Pattern, from: Float = .3f): Point = steady {
    still { device.findObject(By.res(what))?.visibleBounds }
    val all = device.findObjects(By.res(what)).map { it.visibleBounds }.filter { it.centerY() in (height * from).toInt()..(height * .8f).toInt() }
    all.firstOrNull()?.let { Point(it.centerX(), it.centerY()) } ?: missing("${what.pattern()} in the middle")
  }

  /** On a page of many photos that has just opened. */
  fun flingPhotos(times: Int) {
    // A place has a grid of its own, whose cells are tagged.
    fun now() = steady { device.findObjects(By.res("photo")).ifEmpty(::photos).map { it.contentDescription to it.visibleBounds } }
    val before = now()
    repeat(times) { fling(down = true) }
    if (now() == before) fail("the photos did not move")
  }

  /** All that the node with [tag] and those in it say. */
  fun says(tag: String): String = steady { all(tag(tag)) }

  fun awaitChange(tag: String, from: String) {
    val deadline = SystemClock.uptimeMillis() + TIMEOUT
    while (says(tag) == from) if (SystemClock.uptimeMillis() > deadline) fail("$tag still says $from") else SystemClock.sleep(50)
  }

  /** Flings the list of [what] back until its first one stays where it is. */
  fun toListTop(what: Pattern) {
    fun first() = device.findObjects(By.res(what)).firstOrNull()?.let { it.resourceName to it.visibleBounds }
    repeat(20) {
      val before = steady { first() }
      fling(down = false)
      if (steady { first() } == before) return
    }
    fail("the list does not end")
  }

  /** Where the one that says [name] stands, further down or not. */
  fun find(what: Pattern, name: String): Point {
    repeat(40) {
      val at = still { device.findObjects(By.res(what)).firstOrNull { name in all(it) }?.visibleBounds }
      if (at != null && clear(at)) return Point(at.centerX(), at.centerY())
      device.swipe(width / 2, (height * .7f).toInt(), width / 2, (height * .4f).toInt(), 15)
      device.waitForIdle()
    }
    missing(name)
  }

  private fun all(node: UiObject2): String = listOfNotNull(node.text, node.contentDescription).joinToString(" ") + node.children.joinToString(" ") { " " + all(it) }

  fun tapAt(at: Point) {
    device.click(at.x, at.y)
  }

  /** Photos on a page that has come over the one with [without]. */
  fun awaitPhotos(without: Pattern) {
    val deadline = SystemClock.uptimeMillis() + TIMEOUT
    while (SystemClock.uptimeMillis() < deadline) {
      if (!device.hasObject(By.res(without)) && (device.hasObject(PHOTO) || has("photo"))) return
      SystemClock.sleep(16)
    }
    missing("photos without ${without.pattern()}")
  }

  fun back(times: Int = 1) = repeat(times) {
    device.pressBack()
    device.waitForIdle()
  }

  fun pinchMap(open: Boolean) {
    steady { tag("map").apply { setGestureMargin(width / 5) }.let { if (open) it.pinchOpen(.6f) else it.pinchClose(.6f) } }
    SystemClock.sleep(700)
  }

  fun dragMap(left: Boolean) {
    val (from, to) = if (left) .8f to .3f else .3f to .8f
    device.swipe((width * from).toInt(), height / 4, (width * to).toInt(), height / 4, 12)
    SystemClock.sleep(700)
  }

  /** Where the first card above the photos stands. In the grid it has no tag. */
  fun memory(): Point = still { (device.wait(Until.findObject(MEMORY), TIMEOUT) ?: missing("memory")).visibleBounds }!!.let { Point(it.centerX(), it.centerY()) }

  fun nextInMemory() {
    device.click((width * .85f).toInt(), height / 2)
    SystemClock.sleep(800)
  }

  /** Opens the first folder of each until there are photos, and says how many. */
  fun downToPhotos(): Int {
    for (deep in 0..8) {
      device.waitForIdle()
      if (device.hasObject(PHOTO)) return deep
      tapAt(middle(FOLDER, from = 0f))
      SystemClock.sleep(500)
    }
    missing("photos in the folders")
  }

  // Search

  fun openSearch() {
    tap("tab:Search")
    tag("search-field")
  }

  fun typeQuery(text: String) = type("search-field", text)

  /** Until [tag] says a number of photos that is accepted, and none are dimmed as the last answer's. */
  fun awaitCount(tag: String, accept: (Int) -> Boolean) {
    val deadline = SystemClock.uptimeMillis() + TIMEOUT
    var said = ""
    while (SystemClock.uptimeMillis() < deadline) {
      said = runCatching { texts(device.findObject(By.res(tag))) }.getOrDefault("")
      val count = said.filter(Char::isDigit).toIntOrNull()
      if (count != null && accept(count) && !has("search-busy")) return
      SystemClock.sleep(16)
    }
    missing("expected number in $tag, last \"$said\"")
  }

  private fun texts(node: UiObject2?): String = node?.let { it.text ?: it.contentDescription ?: it.children.joinToString(" ", transform = ::texts) }.orEmpty()

  fun closeSearch() {
    if (has("search-hide-keyboard")) tap("search-hide-keyboard")
    if (has("search-clear-text")) tap("search-clear-text")
    tap("search-close")
    gone("search-close")
  }

  // Signing in

  /** From nothing to the moment the password is sent, whose time it returns. */
  fun signIn(): Long {
    shell("pm clear $APP")
    launch()
    type("address", "http://127.0.0.1:$port")
    tap("next")
    type("email", "alice@test.local")
    hideKeyboard()
    type("password", "password")
    hideKeyboard()
    tap("login")
    // A server without TLS is asked about first.
    if (device.wait(Until.hasObject(By.res(Pattern.compile("confirm|not-now|signed-in"))), TIMEOUT) != true) missing("answer to the sign-in")
    if (has("plain-http")) {
      if (!has("confirm")) device.findObject(By.scrollable(true))?.scrollUntil(androidx.test.uiautomator.Direction.DOWN, Until.findObject(By.res("confirm")))
      tap("confirm")
    }
    val sent = SystemClock.uptimeMillis()
    device.wait(Until.findObject(By.res(Pattern.compile("not-now|signed-in"))), TIMEOUT)?.let { if (it.resourceName == "not-now") it.click() }
    tag("signed-in")
    return sent
  }

  /** Until nothing has been synced for five seconds. The time the last sync ended, and the most memory on the way, in MB. */
  fun awaitSynced(): Pair<Long, Int> = atOnce {
    tag("sync-line")
    var last = SystemClock.uptimeMillis()
    var peak = 0
    var sampled = 0L
    val deadline = last + 15 * 60_000
    while (SystemClock.uptimeMillis() - last < 5_000) {
      val now = SystemClock.uptimeMillis()
      if (now > deadline) fail("still syncing after 15 minutes")
      if (has("sync-line")) last = SystemClock.uptimeMillis()
      if (now - sampled > 2_000) {
        peak = maxOf(peak, pss())
        sampled = now
      }
      SystemClock.sleep(100)
    }
    last to peak
  }

  private fun pss(): Int = Regex("TOTAL(?: PSS)?:?\\s+(\\d+)").find(shell("dumpsys meminfo $APP"))?.let { it.groupValues[1].toInt() / 1024 } ?: fail("$APP is gone").let { 0 }

  companion object {
    const val APP = "de.opennoodle.gallery.preview"
    private const val ACTIVITY = "$APP/de.opennoodle.gallery.app.MainActivity"
    private const val TIMEOUT = 20_000L

    /** The library's years: `tools/realbench/library.py`. */
    const val NEWEST = 2026
    const val OLDEST = 2007

    val PLACE: Pattern = Pattern.compile("place:.*")
    val PERSON: Pattern = Pattern.compile("person:.*")
    val ALBUM: Pattern = Pattern.compile("album:.*")
    val SPACE: Pattern = Pattern.compile("space:.*")
    val FOLDER: Pattern = Pattern.compile("folder:.*")
    val COLLECTIONS: Pattern = Pattern.compile("library")

    private val MEMORY: BySelector = By.pkg(APP).descStartsWith("Memory, ")
    private val PHOTO: BySelector = By.pkg(APP).clazz("android.widget.ImageView").descStartsWith("Image")
    private val SCRUBBER: BySelector = By.pkg(APP).desc("Position in time")
    private var knowsFullScreen = false
  }
}
