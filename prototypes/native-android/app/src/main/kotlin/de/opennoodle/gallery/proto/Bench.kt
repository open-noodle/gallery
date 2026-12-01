package de.opennoodle.gallery.proto

import android.app.Activity
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Window
import android.view.WindowManager
import kotlinx.coroutines.delay
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/** One rendered frame, in ms. ui = input + animation + layout + draw; issue = RenderThread; gpu overlaps the rest. */
class Frame(val total: Float, val wait: Float, val ui: Float, val sync: Float, val issue: Float, val swap: Float, val gpu: Float)

/** Per-frame timings from the platform, plus the main thread's stack whenever it stalls. */
class Probe(private val window: Window) {
  private val worker = HandlerThread("probe").apply { start() }
  private val frames = ArrayList<Frame>()
  private val lock = Any()

  @Volatile private var alive = true

  @Volatile private var beat = SystemClock.uptimeMillis()
  private val main = Handler(Looper.getMainLooper())

  private val listener = Window.OnFrameMetricsAvailableListener { _, m, _ ->
    fun ms(id: Int) = m.getMetric(id) / 1e6f
    val f = Frame(
      ms(FrameMetrics.TOTAL_DURATION), ms(FrameMetrics.UNKNOWN_DELAY_DURATION),
      ms(FrameMetrics.INPUT_HANDLING_DURATION) + ms(FrameMetrics.ANIMATION_DURATION) + ms(FrameMetrics.LAYOUT_MEASURE_DURATION) + ms(FrameMetrics.DRAW_DURATION),
      ms(FrameMetrics.SYNC_DURATION), ms(FrameMetrics.COMMAND_ISSUE_DURATION), ms(FrameMetrics.SWAP_BUFFERS_DURATION), ms(FrameMetrics.GPU_DURATION),
    )
    synchronized(lock) { frames.add(f) }
  }

  private val pulse = object : Runnable {
    override fun run() {
      beat = SystemClock.uptimeMillis()
      if (alive) main.postDelayed(this, 20)
    }
  }

  init {
    window.addOnFrameMetricsAvailableListener(listener, Handler(worker.looper))
    main.post(pulse)
    Thread({
      val thread = Looper.getMainLooper().thread
      while (alive) {
        Thread.sleep(25)
        val late = SystemClock.uptimeMillis() - beat
        if (late > 120) {
          val at = thread.stackTrace.take(9).joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber }
          Log.w("bench", "STALL ${late}ms  $at")
        }
      }
    }, "watchdog").apply {
      isDaemon = true
      priority = Thread.MAX_PRIORITY
    }.start()
  }

  fun take(): List<Frame> = synchronized(lock) { frames.toList().also { frames.clear() } }

  fun stop() {
    alive = false
    window.removeOnFrameMetricsAvailableListener(listener)
    worker.quitSafely()
  }
}

/** Drives the real touch path: am start -n <pkg>/.MainActivity --ez demo true --ez stress true --ez bench true; logcat -s bench */
class Bench(private val activity: Activity, private val view: TimelineView, private val go: (Int) -> Unit) {
  private val w get() = view.width.toFloat()
  private val h get() = view.height.toFloat()
  private val dp = activity.resources.displayMetrics.density
  private val probe = Probe(activity.window)
  private val only = activity.intent.getStringExtra("only").orEmpty()

  private suspend fun frame(): Long = suspendCoroutine { c -> Choreographer.getInstance().postFrameCallback { c.resume(it) } }

  private var downAt = 0L

  private fun send(action: Int, vararg p: Pair<Float, Float>) {
    val t = SystemClock.uptimeMillis()
    if (action == MotionEvent.ACTION_DOWN) downAt = t
    val props = Array(p.size) {
      MotionEvent.PointerProperties().apply {
        id = it
        toolType = MotionEvent.TOOL_TYPE_FINGER
      }
    }
    val at = Array(p.size) { k ->
      MotionEvent.PointerCoords().apply {
        x = p[k].first
        y = p[k].second
        pressure = 1f
        size = 1f
      }
    }
    val e = MotionEvent.obtain(downAt, t, action, p.size, props, at, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    activity.dispatchTouchEvent(e)
    e.recycle()
  }

  private suspend fun over(ms: Long, step: (Float) -> Unit) {
    val t0 = SystemClock.uptimeMillis()
    while (true) {
      frame()
      val f = (SystemClock.uptimeMillis() - t0) / ms.toFloat()
      if (f >= 1f) break
      step(f)
    }
    step(1f)
  }

  private suspend fun drag(y0: Float, y1: Float, ms: Long) {
    val x = w * .4f
    send(MotionEvent.ACTION_DOWN, x to y0)
    over(ms) { send(MotionEvent.ACTION_MOVE, x to y0 + (y1 - y0) * it) }
    send(MotionEvent.ACTION_UP, x to y1)
  }

  private suspend fun flings(n: Int) {
    repeat(n) {
      drag(h * .75f, h * .25f, 110)
      delay(700)
    }
    drag(h * .3f, h * .75f, 110)
    delay(700)
  }

  private suspend fun pinch(from: Float, to: Float, ms: Long) {
    fun pts(g: Float) = arrayOf(w / 2 to h / 2 - g / 2, w / 2 to h / 2 + g / 2)
    val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
    send(MotionEvent.ACTION_DOWN, pts(from)[0])
    send(MotionEvent.ACTION_POINTER_DOWN or second, *pts(from))
    over(ms) { send(MotionEvent.ACTION_MOVE, *pts(from + (to - from) * it)) }
    send(MotionEvent.ACTION_POINTER_UP or second, *pts(to))
    send(MotionEvent.ACTION_UP, pts(to)[0])
    delay(900)
  }

  private suspend fun scrub(ms: Long, path: (Float) -> Float) {
    drag(h * .6f, h * .45f, 200)
    delay(300)
    val (top, bottom) = view.track
    val x = w - 18 * dp
    val y0 = view.handleY()
    var y = y0
    send(MotionEvent.ACTION_DOWN, x to y0)
    over(ms) {
      val want = top + (bottom - top) * path(it)
      y = if (it < .06f) y0 + (want - y0) * it / .06f else want
      send(MotionEvent.ACTION_MOVE, x to y)
    }
    send(MotionEvent.ACTION_UP, x to y)
  }

  private suspend fun scene(name: String, body: suspend () -> Unit) {
    if (only.isNotEmpty() && only !in name) return
    delay(300)
    probe.take()
    val gc = Debug.getRuntimeStat("art.gc.gc-count").toLong()
    val cpu = Process.getElapsedCpuTime()
    val t0 = SystemClock.uptimeMillis()
    var worst = 0f
    var ticks = 0
    var last = 0L
    var on = true
    val cb = object : Choreographer.FrameCallback {
      override fun doFrame(t: Long) {
        if (last != 0L) worst = max(worst, (t - last) / 1e6f)
        last = t
        ticks++
        if (on) Choreographer.getInstance().postFrameCallback(this)
      }
    }
    Choreographer.getInstance().postFrameCallback(cb)
    body()
    val ms = SystemClock.uptimeMillis() - t0
    on = false
    delay(150)
    val f = probe.take()
    if (f.isEmpty()) return
    fun line(v: (Frame) -> Float): String {
      val s = f.map(v).sorted()
      return "%.1f/%.1f/%.0f".format(s[s.size / 2], s[((s.size - 1) * .95f).toInt()], s.last())
    }
    Log.i(
      "bench",
      "%-14s z%d %4.0f fps gap %5.0f | total %s | >33 %4.1f%% >100 %d | ui %s sync %s issue %s swap %s gpu %s wait %s | gc %d cpu %.1f heap %d".format(
        name, view.level, ticks * 1000f / ms, worst, line { it.total }, f.count { it.total > 33 } * 100f / f.size, f.count { it.total > 100 },
        line { it.ui }, line { it.sync }, line { it.issue }, line { it.swap }, line { it.gpu }, line { it.wait },
        Debug.getRuntimeStat("art.gc.gc-count").toLong() - gc, (Process.getElapsedCpuTime() - cpu) / ms.toFloat(), Debug.getNativeHeapSize() shr 20,
      ),
    )
  }

  suspend fun run() {
    activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    while (only.isEmpty() && view.count < 200_000) delay(100)
    delay(3000)
    Log.i("bench", "start ${view.width}x${view.height} columns ${view.columns}, p50/p95/max in ms")
    for (pass in 1..2) {
      view.zoomTo(2)
      delay(1500)
      scene("$pass fling days") { flings(5) }
      scene("$pass scrub days") { scrub(4000) { it } }
      scene("$pass pinch out") { repeat(3) { pinch(h * .5f, h * .18f, 450) } }
      scene("$pass fling dense") { flings(6) }
      scene("$pass dwell dense") { delay(2500) }
      scene("$pass scrub sweep") { scrub(5000) { it } }
      scene("$pass scrub shake") { scrub(5000) { .5f + .45f * sin(it * 6 * PI.toFloat()) } }
      scene("$pass scrub steps") { scrub(6000) { (it * 8).toInt() / 8f } }
      val t0 = SystemClock.uptimeMillis()
      while (!view.filled && SystemClock.uptimeMillis() - t0 < 8000) delay(16)
      Log.i("bench", "$pass screen full ${SystemClock.uptimeMillis() - t0} ms after letting go")
      scene("$pass dense drag") {
        repeat(3) {
          drag(h * .8f, h * .2f, 900)
          drag(h * .2f, h * .8f, 900)
        }
      }
      scene("$pass pinch in") { repeat(3) { pinch(h * .18f, h * .5f, 450) } }
      go(1)
      delay(1500)
      scene("$pass fling months") { flings(5) }
      scene("$pass pinch months") {
        repeat(3) { pinch(h * .5f, h * .28f, 500) }
        repeat(3) { pinch(h * .28f, h * .55f, 500) }
      }
      go(0)
      delay(1500)
      scene("$pass fling years") { flings(4) }
      scene("$pass pinch years") {
        repeat(2) { pinch(h * .5f, h * .28f, 500) }
        repeat(2) { pinch(h * .28f, h * .55f, 500) }
      }
      scene("$pass switching") {
        for (m in listOf(1, 2, 1, 0, 2)) {
          go(m)
          delay(800)
        }
      }
    }
    Log.i("bench", "done")
    probe.stop()
  }
}
