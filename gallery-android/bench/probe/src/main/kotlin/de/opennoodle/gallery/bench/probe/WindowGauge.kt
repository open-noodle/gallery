package de.opennoodle.gallery.bench.probe

import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.Window
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Measures a window: platform frame timings, gaps between vsyncs, main-thread stalls with their stacks, memory. */
class WindowGauge(private val window: Window, private val meter: DrawMeter?) : Gauge {
  private val worker = HandlerThread("bench-frames").apply { start() }
  private val workerHandler = Handler(worker.looper)
  private val main = Handler(Looper.getMainLooper())
  private val frames = FrameLog()
  private val stalls = StallTracker(STALL_MS)

  @Volatile private var dropped = 0
  @Volatile private var alive = true
  @Volatile private var beat = SystemClock.uptimeMillis()

  private var gaps = Gaps()
  private var counted = false
  private var ticking = false
  private var t0 = 0L
  private var cpu0 = 0L
  private var gc0 = 0L

  private val listener = Window.OnFrameMetricsAvailableListener { _, m, lost ->
    fun ms(id: Int) = m.getMetric(id) / 1e6f
    dropped += lost
    frames.add(
      total = ms(FrameMetrics.TOTAL_DURATION),
      wait = ms(FrameMetrics.UNKNOWN_DELAY_DURATION),
      ui = ms(FrameMetrics.INPUT_HANDLING_DURATION) + ms(FrameMetrics.ANIMATION_DURATION) +
        ms(FrameMetrics.LAYOUT_MEASURE_DURATION) + ms(FrameMetrics.DRAW_DURATION),
      sync = ms(FrameMetrics.SYNC_DURATION),
      issue = ms(FrameMetrics.COMMAND_ISSUE_DURATION),
      swap = ms(FrameMetrics.SWAP_BUFFERS_DURATION),
      // Not reported before Android 12.
      gpu = if (Build.VERSION.SDK_INT >= 31) ms(FrameMetrics.GPU_DURATION) else 0f,
    )
  }

  private val pulse = object : Runnable {
    override fun run() {
      beat = SystemClock.uptimeMillis()
      if (alive) main.postDelayed(this, PULSE_MS)
    }
  }

  private val tick = object : Choreographer.FrameCallback {
    override fun doFrame(nanos: Long) {
      if (!ticking) return
      gaps.tick(nanos)
      Choreographer.getInstance().postFrameCallback(this)
    }
  }

  init {
    window.addOnFrameMetricsAvailableListener(listener, workerHandler)
    main.post(pulse)
    Thread({ watch(Looper.getMainLooper().thread) }, "bench-watchdog").apply {
      isDaemon = true
      priority = Thread.MAX_PRIORITY
      start()
    }
  }

  private fun watch(thread: Thread) {
    while (alive) {
      Thread.sleep(25)
      stalls.observe(SystemClock.uptimeMillis() - beat) {
        thread.stackTrace.take(9).joinToString(" < ") {
          it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber
        }
      }
    }
  }

  override fun begin(counted: Boolean) {
    this.counted = counted && meter != null
    frames.take()
    stalls.take()
    dropped = 0
    gc0 = gcs()
    cpu0 = Process.getElapsedCpuTime()
    t0 = SystemClock.uptimeMillis()
    gaps = Gaps()
    ticking = true
    Choreographer.getInstance().postFrameCallback(tick)
    if (this.counted) meter?.begin()
  }

  override suspend fun end(): Sample {
    val ms = SystemClock.uptimeMillis() - t0
    ticking = false
    val drawing = if (counted) meter?.end() else null
    val gc = gcs() - gc0
    val cpu = (Process.getElapsedCpuTime() - cpu0) / ms.coerceAtLeast(1).toFloat()
    // The last frames are reported after they are on the screen.
    delay(150)
    return Sample(ms, gaps.ticks, gaps.worst, frames.take(), stalls.take(), gc, cpu, dropped, drawing)
  }

  /** Walks the process's mappings, which is slow: between scenes only, and off the main thread. */
  override suspend fun memory(): Memory = withContext(workerHandler.asCoroutineDispatcher()) {
    val info = Debug.MemoryInfo()
    Debug.getMemoryInfo(info)
    val runtime = Runtime.getRuntime()
    Memory(
      pssMb = info.totalPss / 1024,
      nativeMb = (Debug.getNativeHeapAllocatedSize() shr 20).toInt(),
      javaMb = ((runtime.totalMemory() - runtime.freeMemory()) shr 20).toInt(),
    )
  }

  override fun stop() {
    alive = false
    ticking = false
    window.removeOnFrameMetricsAvailableListener(listener)
    worker.quitSafely()
  }

  private fun gcs() = Debug.getRuntimeStat("art.gc.gc-count").toLongOrNull() ?: 0L

  private companion object {
    const val STALL_MS = 120L
    const val PULSE_MS = 20L
  }
}
