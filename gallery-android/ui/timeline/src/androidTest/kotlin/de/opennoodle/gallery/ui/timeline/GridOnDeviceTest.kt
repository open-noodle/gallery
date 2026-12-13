package de.opennoodle.gallery.ui.timeline

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.image.BitmapGraphics
import de.opennoodle.gallery.core.image.ImageBudgets
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.image.Loaded
import de.opennoodle.gallery.core.image.Pages
import de.opennoodle.gallery.core.image.Squares
import de.opennoodle.gallery.core.image.Tiles
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max

/** The grid with a GPU, real pictures, real time, and the tree a screen reader really gets. */
@RunWith(AndroidJUnit4::class)
class GridOnDeviceTest {
  private val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val jpegs = Array(16) { k ->
    val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
    Canvas(bitmap).apply {
      drawColor(Color.HSVToColor(floatArrayOf(k * 22f, .6f, .8f)))
      drawCircle(160f, 160f, 60f + k * 4, Paint().apply { color = Color.WHITE })
    }
    ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
  }
  private lateinit var scenario: ActivityScenario<ComponentActivity>
  private lateinit var view: TimelineView
  private val opened = ArrayList<Int>()
  private val selection = RowSelection()

  @Before fun start() {
    scenario = ActivityScenario.launch(ComponentActivity::class.java)
    scenario.onActivity { activity ->
      val photos: suspend (List<RowKey>) -> List<ImageSubject.Photo> = { rows -> rows.map { ImageSubject.Photo(AssetRef(it, RemoteId(1, it.low)), 1) } }
      val load: suspend (ImageSubject.Photo, Int) -> Loaded<Bitmap> = { photo, side ->
        val bytes = jpegs[(photo.ref.row.low % jpegs.size).toInt()]
        val full = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        val small = Bitmap.createScaledBitmap(full, side.coerceAtMost(320), side.coerceAtMost(320), true)
        if (small !== full) full.recycle()
        Loaded(small, true)
      }
      val squares = Squares(BitmapGraphics)
      view = TimelineView(activity).apply {
        pictures = GridPictures(
          { Pages(scope, BitmapGraphics, photos, { photo, side, _ -> load(photo, side) }, squares, Dispatchers.IO, SystemClock::uptimeMillis, 4, onReady = it) },
          { Tiles(scope, BitmapGraphics, photos, { photo, side, _ -> load(photo, side) }, BitmapGraphics::hash, squares, Dispatchers.IO, SystemClock::uptimeMillis, 4, onReady = it) },
          ImageBudgets.of(8L shl 30, false),
        )
        words = AppGridWords(StringsLoader(activity.applicationContext).load(activity.resources.configuration))
        selection = this@GridOnDeviceTest.selection
        listener = object : GridListener {
          override fun onOpen(position: Int) { opened += position }
        }
        setRoom(80f, 60f, 200f, 300f)
      }
      activity.setContentView(FrameLayout(activity).apply { addView(view, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT) })
    }
    instrumentation.waitForIdleSync()
  }

  @After fun stop() {
    scenario.close()
    scope.cancel()
  }

  private fun <T> main(block: () -> T): T {
    var result: Result<T>? = null
    instrumentation.runOnMainSync { result = runCatching(block) }
    return result!!.getOrThrow()
  }

  private fun until(what: String, ms: Long = 10_000, check: () -> Boolean) {
    val end = SystemClock.uptimeMillis() + ms
    while (!main(check)) {
      assertTrue("never: $what", SystemClock.uptimeMillis() < end)
      SystemClock.sleep(30)
    }
  }

  private fun list(size: Int, from: Int = 0) = IndexSnapshot(
    from + 1L, size, null, LongArray(size) { size + from - it.toLong() }, IntArray(size) { 20_400 - it / 9 }, IntArray(size) { 0xFF556677.toInt() }, IntArray(size) { 32 },
    IntArray((size + 8) / 9) { it * 9 },
  )

  private fun show(size: Int, level: Int = Levels.START) = main {
    view.snapTo(level)
    view.submit(list(size), afresh = true)
  }

  private fun pixels(): Bitmap {
    val bitmap = Bitmap.createBitmap(main { view.width }, main { view.height }, Bitmap.Config.ARGB_8888)
    val done = CountDownLatch(1)
    scenario.onActivity { activity -> PixelCopy.request(activity.window, bitmap, { done.countDown() }, Handler(Looper.getMainLooper())) }
    assertTrue(done.await(5, TimeUnit.SECONDS))
    return bitmap
  }

  /** The share of sampled pixels that are no placeholder's color. */
  private fun painted(bitmap: Bitmap): Float {
    var n = 0
    var all = 0
    for (y in bitmap.height / 4 until bitmap.height * 3 / 4 step 23) for (x in 3 until bitmap.width step 17) {
      all++
      val c = bitmap.getPixel(x, y)
      if (max(Color.red(c), max(Color.green(c), Color.blue(c))) - minOf(Color.red(c), Color.green(c), Color.blue(c)) > 40) n++
    }
    return n / all.toFloat()
  }

  @Test fun every_level_shows_its_pictures() {
    for (level in 0..5) {
      show(3000, level)
      until("level $level is complete") { view.isComplete }
      SystemClock.sleep(700)
      val share = painted(pixels())
      assertTrue("level $level: $share", share > .4f)
    }
  }

  @Test fun a_pinch_by_hand_keeps_the_photo_and_ends_on_a_level() {
    show(20_000)
    until("complete") { view.isComplete }
    main { view.jumpTo(9_000) }
    val x = main { view.width } / 2f
    val y = main { view.height } / 2f
    val down = SystemClock.uptimeMillis()
    fun send(action: Int, span: Float) {
      val properties = Array(2) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
      val coords = arrayOf(-1, 1).map { side -> MotionEvent.PointerCoords().apply { this.x = x; this.y = y + side * span / 2; pressure = 1f; size = 1f } }.toTypedArray()
      val count = if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP) 1 else 2
      instrumentation.uiAutomation.injectInputEvent(
        MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, count, properties, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0), true,
      )
    }
    val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
    send(MotionEvent.ACTION_DOWN, 900f)
    send(MotionEvent.ACTION_POINTER_DOWN or second, 900f)
    for (k in 1..30) {
      send(MotionEvent.ACTION_MOVE, 900f - k * 13)
      SystemClock.sleep(12)
    }
    assertTrue(main { view.model.isZooming })
    send(MotionEvent.ACTION_POINTER_UP or second, 510f)
    send(MotionEvent.ACTION_UP, 510f)
    until("settled") { !view.model.isZooming }
    assertEquals(3, main { view.model.settled })
    assertTrue(opened.isEmpty())
    until("complete") { view.isComplete }
  }

  // ---- what a screen reader gets

  private fun nodes(): List<AccessibilityNodeInfo> {
    instrumentation.uiAutomation.serviceInfo = instrumentation.uiAutomation.serviceInfo.apply {
      flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
    }
    val out = ArrayList<AccessibilityNodeInfo>()
    fun walk(node: AccessibilityNodeInfo?) {
      node ?: return
      out += node
      for (i in 0 until node.childCount) walk(node.getChild(i))
    }
    walk(instrumentation.uiAutomation.rootInActiveWindow)
    return out
  }

  private fun photosFound(): List<AccessibilityNodeInfo> {
    val end = SystemClock.uptimeMillis() + 10_000
    while (true) {
      val found = nodes().filter { it.className == "android.widget.ImageView" && it.contentDescription?.startsWith("Image") == true }
      if (found.isNotEmpty() || SystemClock.uptimeMillis() > end) return found
      SystemClock.sleep(100)
    }
  }

  @Test fun a_service_finds_the_photos_opens_and_selects_them() {
    show(2000)
    val found = photosFound()
    assertTrue("${found.size}", found.size >= 8)
    assertTrue(found.first().performAction(AccessibilityNodeInfo.ACTION_CLICK))
    until("opened") { opened.isNotEmpty() }
    assertTrue(found[1].performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
    until("selected") { selection.size == 1 }
    val grid = nodes().first { it.className == "android.widget.GridView" }
    assertNotNull(grid.collectionInfo)
    val larger = grid.actionList.first { it.id == GridNodes.ZOOM_OUT }
    assertTrue(grid.performAction(larger.id))
    until("zoomed") { view.model.settled == 3 && !view.model.isZooming }
  }

  /** As TalkBack asks for it; without it nothing has the focus. */
  private fun explore() {
    instrumentation.uiAutomation.serviceInfo = instrumentation.uiAutomation.serviceInfo.apply {
      flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE
    }
    val manager = instrumentation.targetContext.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
    until("touch exploration") { manager.isTouchExplorationEnabled }
  }

  @Test fun the_focus_survives_a_changed_list() {
    explore()
    show(2000)
    val focused = photosFound()[4]
    val said = focused.contentDescription.toString()
    assertTrue(focused.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS))
    main { view.submit(list(2000).let { old -> IndexSnapshot(9, 2001, null, LongArray(2001) { if (it == 0) 99_999 else old.keyLow(it - 1) }, IntArray(2001) { if (it == 0) old.days[0] else old.days[it - 1] }, IntArray(2001), IntArray(2001) { 32 }, intArrayOf(0) + IntArray(old.sectionStarts.size - 1) { old.sectionStarts[it + 1] + 1 }) }) }
    SystemClock.sleep(1_200)
    val now = instrumentation.uiAutomation.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
    assertNotNull("the focus is gone", now)
    assertEquals(said, now.contentDescription.toString())
  }

  // ---- it never falls over

  @Test fun a_sweep_of_everything() {
    for (size in listOf(0, 1, 5, 6_000, 200_000)) for (rtl in listOf(false, true)) for (headings in listOf(false, true)) {
      main {
        view.isRtl = rtl
        view.setStyle(GridStyle(dayHeadings = headings))
        view.submit(list(size), afresh = true, wave = true)
      }
      for (level in 0..5) {
        main { view.zoomTo(level) }
        SystemClock.sleep(90)
        main {
          view.jumpTo(size / 2)
          view.submit(list(max(0, size - 2)))
        }
        SystemClock.sleep(60)
        main {
          view.scrollToTop()
          if (size > 0) selection.set(view.model.snapshot ?: list(size), 0, minOf(3, view.model.size), level % 2 == 0)
          view.selectionMoved()
          view.hidden = if (level == 3) RowKey(0, 1) else null
        }
        SystemClock.sleep(40)
        nodes()
      }
      main { selection.clear() }
    }
    assertFalse(main { view.model.isZooming && view.model.size == 0 })
  }

  @Test fun memory_goes_when_it_is_asked_for() {
    show(20_000, 4)
    until("complete") { view.isComplete }
    main {
      view.pictures!!.pages.clear()
      view.pictures!!.tiles.clear()
      view.invalidate()
    }
    until("complete again") { view.isComplete }
  }
}
