package de.opennoodle.gallery.proto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Process
import android.os.SystemClock
import java.nio.ByteBuffer
import java.util.concurrent.Semaphore
import kotlin.concurrent.thread
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** A block of rows drawn into one bitmap. Dense levels show a handful of these instead of thousands of textures. */
class Page(val g: GridLayout, val first: Int, val until: Int) {
  val rows = (until - first + g.cols - 1) / g.cols
  val width = ceil(g.cols * g.pitch).toInt()
  val height = ceil(rows * g.pitch).toInt()

  /** One pixel per photo, ready at once and drawn scaled up until the page itself arrives. */
  val tiny: Bitmap = Bitmap.createBitmap(
    IntArray(g.cols * rows) { k -> if (first + k < until) g.lib.color[first + k] else 0 }, g.cols, rows, Bitmap.Config.ARGB_8888,
  )

  // Main thread.
  var shown: Bitmap? = null
  var before: Bitmap? = null
  var born = 0L

  // Guarded by Pages.lock.
  var soft: Bitmap? = null
  var based = false
  var next = 0

  /** Photos arrive scattered over the page, so a screen dissolves in rather than filling block by block. */
  private val stride = (until - first).let { n ->
    var s = max(1, (n * .618f).toInt())
    while (gcd(s, n) != 1) s++
    s
  }

  fun item(k: Int) = first + ((k.toLong() * stride) % (until - first)).toInt()
  var left = until - first
  var dirty = false
  var publishing = false
  var published = 0L
  var dead = false

  @Volatile var fresh: Bitmap? = null
  @Volatile var complete = false

  val bytes get() = width * height * 4L * ((if (shown != null) 1 else 0) + (if (soft != null) 1 else 0))
}

private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

class Pages(private val api: Api, private val lib: Library, private val onReady: () -> Unit) {
  private val lock = Object()
  private val cache = LinkedHashMap<Long, Page>(64, .75f, true)
  private var wanted: List<Page> = emptyList()
  private var onScreen = 0
  private var paused = false

  @Volatile private var open = true

  /** Enough to fetch in parallel, while only a few decode, so the UI and render threads keep their cores. */
  private val decoding = Semaphore(max(2, Runtime.getRuntime().availableProcessors() / 2))

  init {
    repeat(8) { worker() }
  }

  fun close() {
    open = false
    synchronized(lock) { lock.notifyAll() }
    clear()
  }

  fun clear() {
    synchronized(lock) {
      wanted = emptyList()
      for (p in cache.values) kill(p)
    }
    cache.clear()
  }

  private fun kill(p: Page) {
    p.dead = true
    p.soft = null
    p.shown?.recycle()
    p.before?.recycle()
    p.fresh?.recycle()
    p.shown = null
    p.before = null
    p.fresh = null
  }

  fun rowsPerPage(g: GridLayout) = max(2, (512 / g.pitch).toInt())

  /** Main thread. Always returns at once; the page fills in later. */
  fun get(g: GridLayout, level: Int, sec: Int, block: Int): Page {
    val n = rowsPerPage(g) * g.cols
    val first = g.starts[sec] + block * n
    return cache.getOrPut(first.toLong() * 8 + level) { Page(g, first, min(g.end(sec), first + n)) }
  }

  /** Main thread, once per frame: what is on screen first, then the margin. `fast` means nobody can read it yet. */
  fun want(list: List<Page>, visible: Int, fast: Boolean, budget: Long) {
    if (fast != paused || list != wanted) synchronized(lock) {
      wanted = ArrayList(list)
      onScreen = visible
      paused = fast
      lock.notifyAll()
    }
    var used = 0L
    for (p in cache.values) used += p.bytes
    if (used <= budget) return
    val keep = HashSet(list)
    val it = cache.values.iterator()
    while (used > budget && it.hasNext()) {
      val p = it.next()
      if (p in keep) continue
      used -= p.bytes
      synchronized(lock) { kill(p) }
      it.remove()
    }
  }

  /** Main thread: takes a newly published bitmap and starts its fade. */
  fun refresh(p: Page, now: Long) {
    if (p.before != null && now - p.born >= FADE) {
      p.before?.recycle()
      p.before = null
    }
    if (p.fresh == null || (p.shown != null && now - p.born < FADE)) return
    synchronized(lock) {
      p.before = p.shown
      p.shown = p.fresh
      p.fresh = null
    }
    p.born = now
  }

  val ready get() = synchronized(lock) { wanted.all { it.complete } }

  private class Job(val page: Page, val kind: Int, val item: Int)

  private fun pick(): Job? {
    val now = SystemClock.uptimeMillis()
    for (p in wanted) {
      if (!p.publishing && p.dirty && (p.left == 0 || now - p.published > FADE)) {
        p.publishing = true
        p.dirty = false
        return Job(p, 2, 0)
      }
    }
    if (paused) return null
    for (p in wanted) if (!p.based && p.soft == null && !p.complete) {
      p.soft = Bitmap.createBitmap(p.width, p.height, Bitmap.Config.ARGB_8888)
      return Job(p, 0, 0)
    }
    // The page furthest behind goes first, so the whole screen advances together; the margin waits for it.
    var best: Page? = null
    var least = 2f
    wanted.forEachIndexed { k, p ->
      val n = p.until - p.first
      val done = p.next / n.toFloat() + if (k < onScreen) 0f else 1f
      if (p.based && p.next < n && done < least) {
        least = done
        best = p
      }
    }
    return best?.let { Job(it, 1, it.item(it.next++)) }
  }

  private fun worker() = thread(isDaemon = true, name = "pages") {
    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    val flat = Paint()
    val src = Rect()
    val dst = RectF()
    fun put(p: Page, i: Int, b: Bitmap) {
      val k = i - p.first
      val x = (k % p.g.cols) * p.g.pitch
      val y = (k / p.g.cols) * p.g.pitch
      val side = min(b.width, b.height)
      src.set((b.width - side) / 2, (b.height - side) / 2, (b.width + side) / 2, (b.height + side) / 2)
      dst.set(x, y, x + p.g.cell, y + p.g.cell)
      // Cells never overlap, so drawing different cells of one page from several threads needs no lock.
      p.soft?.let { Canvas(it).drawBitmap(b, src, dst, paint) }
    }
    while (open) {
      val job = synchronized(lock) { pick().also { if (it == null && open) lock.wait(if (wanted.any { p -> p.dirty }) 40L else 0L) } } ?: continue
      val p = job.page
      when (job.kind) {
        0 -> {
          for (i in p.first until p.until) {
            if (p.dead) break
            if (p.g.cell > 90) {
              lib.hash[i]?.let { h -> ThumbHash.decode(h, 16) }?.let {
                put(p, i, it)
                it.recycle()
              }
            } else {
              // Too small for a blur to say more than its colour: one step from colour to photo.
              flat.color = lib.color[i]
              val k = i - p.first
              dst.set((k % p.g.cols) * p.g.pitch, (k / p.g.cols) * p.g.pitch, 0f, 0f)
              p.soft?.let { Canvas(it).drawRect(dst.left, dst.top, dst.left + p.g.cell, dst.top + p.g.cell, flat) }
            }
          }
          synchronized(lock) {
            p.based = true
            // Flat tiles look exactly like the placeholder, so the first thing worth showing is a first batch of photos.
            if (p.g.cell > 90) p.dirty = true else p.published = SystemClock.uptimeMillis() - FADE / 2
            lock.notifyAll()
          }
        }
        1 -> {
          val b = runCatching {
            val data = api.bytes("/assets/${lib.id[job.item]}/thumbnail?size=thumbnail")
            decoding.acquire()
            try {
              decode(data, ceil(p.g.cell).toInt())
            } finally {
              decoding.release()
            }
          }.getOrNull()
          if (b != null) {
            put(p, job.item, b)
            b.recycle()
          }
          synchronized(lock) {
            p.left--
            p.dirty = true
            if (p.left == 0) lock.notifyAll()
          }
        }
        else -> {
          val soft = synchronized(lock) { p.soft }
          val last = synchronized(lock) { p.left == 0 }
          val hw = soft?.copy(Bitmap.Config.HARDWARE, false)
          synchronized(lock) {
            p.publishing = false
            p.published = SystemClock.uptimeMillis()
            if (p.dead) {
              hw?.recycle()
            } else if (hw != null) {
              p.fresh?.recycle()
              p.fresh = hw
              if (last) {
                p.complete = true
                p.soft = null
              }
            }
          }
          onReady()
        }
      }
    }
  }

  private fun decode(data: ByteArray, side: Int): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data))) { d, info, _ ->
      d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
      d.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
      val s = side / min(info.size.width, info.size.height).toFloat()
      if (s < 1f) d.setTargetSize(max(1, (info.size.width * s).toInt()), max(1, (info.size.height * s).toInt()))
    }

  companion object {
    const val FADE = 320L
  }
}
