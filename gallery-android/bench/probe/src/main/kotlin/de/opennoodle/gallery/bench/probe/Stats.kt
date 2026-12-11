package de.opennoodle.gallery.bench.probe

data class Spread(val p50: Float, val p95: Float, val max: Float)

/** Frames as primitives, so that measuring does not feed the garbage collector it measures. */
class FrameLog(capacity: Int = 16_384) {
  private val lock = Any()
  private var values = FloatArray(capacity * STAGES)
  private var size = 0

  fun add(total: Float, wait: Float, ui: Float, sync: Float, issue: Float, swap: Float, gpu: Float) = synchronized(lock) {
    if (size + STAGES > values.size) values = values.copyOf(values.size * 2)
    values[size + TOTAL] = total
    values[size + WAIT] = wait
    values[size + UI] = ui
    values[size + SYNC] = sync
    values[size + ISSUE] = issue
    values[size + SWAP] = swap
    values[size + GPU] = gpu
    size += STAGES
  }

  fun take(): Frames = synchronized(lock) { Frames(values.copyOf(size)).also { size = 0 } }

  companion object {
    /** In ms. ui is input, animation, layout and draw; issue is the RenderThread; gpu overlaps the rest. */
    const val TOTAL = 0
    const val WAIT = 1
    const val UI = 2
    const val SYNC = 3
    const val ISSUE = 4
    const val SWAP = 5
    const val GPU = 6
    internal const val STAGES = 7
    val names = listOf("total", "wait", "ui", "sync", "issue", "swap", "gpu")
  }
}

class Frames internal constructor(private val values: FloatArray) {
  val count get() = values.size / FrameLog.STAGES

  fun spread(stage: Int): Spread {
    if (count == 0) return Spread(0f, 0f, 0f)
    val sorted = FloatArray(count) { values[it * FrameLog.STAGES + stage] }.apply { sort() }
    return Spread(sorted[count / 2], sorted[((count - 1) * .95f).toInt()], sorted.last())
  }

  fun over(ms: Float): Int = (0 until count).count { values[it * FrameLog.STAGES] > ms }
}

/** The longest time between two vsync ticks, which is what a person sees as a hang. */
class Gaps {
  private var last = 0L
  private var longest = 0L
  var ticks = 0
    private set
  val worst get() = longest / 1e6f

  fun tick(nanos: Long) {
    if (ticks++ > 0) longest = maxOf(longest, nanos - last)
    last = nanos
  }
}

data class Stall(val ms: Long, val stack: String)

/** Groups the watchdog's samples: however often one stall was sampled, it is one stall. */
class StallTracker(private val limitMs: Long) {
  private val done = ArrayList<Stall>()
  private var open: Stall? = null

  /** The open stall was already handed out, at the end of the scene it began in. */
  private var reported = false

  @Synchronized
  fun observe(lateMs: Long, stack: () -> String) {
    if (lateMs <= limitMs) return close()
    val stall = open
    open = if (stall == null) Stall(lateMs, stack()) else stall.copy(ms = maxOf(stall.ms, lateMs))
  }

  @Synchronized
  fun take(): List<Stall> {
    val out = done.toMutableList()
    done.clear()
    open?.takeUnless { reported }?.let {
      out += it
      reported = true
    }
    return out
  }

  private fun close() {
    open?.takeUnless { reported }?.let { done += it }
    open = null
    reported = false
  }
}
