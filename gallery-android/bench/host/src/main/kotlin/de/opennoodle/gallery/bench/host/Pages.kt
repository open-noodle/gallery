package de.opennoodle.gallery.bench.host

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Process
import android.os.SystemClock
import android.util.LongSparseArray
import java.util.concurrent.Semaphore
import kotlin.concurrent.thread
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** A block of rows drawn into one bitmap: dense levels show a handful of these instead of thousands of textures. */
class Page(val grid: Grid, val first: Int, val until: Int, photos: Photos) {
  val count = until - first
  val rows = (count + grid.cols - 1) / grid.cols
  val width = ceil(grid.cols * grid.pitch).toInt()
  val height = ceil(rows * grid.pitch).toInt()

  /** One pixel per photo, ready at once and drawn scaled up until the page itself arrives. */
  val tiny: Bitmap = Bitmap.createBitmap(
    IntArray(grid.cols * rows) { k -> if (first + k < until) photos.color(first + k) else 0 },
    grid.cols, rows, Bitmap.Config.ARGB_8888,
  )

  // Main thread.
  var shown: Bitmap? = null
  var before: Bitmap? = null
  var born = 0L
  var seen = 0L

  // Guarded by Pages.lock.
  var soft: Bitmap? = null
  var based = false
  var next = 0
  var left = count
  var dirty = false
  var publishing = false
  var published = 0L
  var dead = false

  @Volatile var fresh: Bitmap? = null
  @Volatile var complete = false

  private val stride = coprime(count)

  /** Photos arrive scattered over the page, so a screen dissolves in rather than filling block by block. */
  fun item(k: Int) = first + ((k.toLong() * stride) % count).toInt()

  val bytes get() = width * height * 4L * ((if (shown != null) 1 else 0) + (if (soft != null) 1 else 0))

  private fun coprime(n: Int): Int {
    var s = max(1, (n * .618f).toInt())
    while (gcd(s, n) != 1) s++
    return s
  }

  private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
}

class Pages(private val photos: Photos, private val onReady: () -> Unit) {
  @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN") private val lock = Object()
  private val cache = LongSparseArray<Page>()
  private var wanted: List<Page> = emptyList()
  private var onScreen = 0
  private var paused = false
  private val decoding = Semaphore(max(2, Runtime.getRuntime().availableProcessors() / 2))

  @Volatile private var open = true

  init {
    repeat(8) { worker() }
  }

  fun close() {
    open = false
    synchronized(lock) { lock.notifyAll() }
  }

  fun rowsPerPage(g: Grid) = max(2, (512 / g.pitch).toInt())

  private fun key(g: Grid, level: Int, sec: Int, block: Int) = (g.start(sec) + block * rowsPerPage(g) * g.cols) * 8L + level

  /** Main thread. Returns at once; the page fills in later. */
  fun get(g: Grid, level: Int, sec: Int, block: Int): Page {
    val k = key(g, level, sec, block)
    cache.get(k)?.let { return it }
    val n = rowsPerPage(g) * g.cols
    val first = g.start(sec) + block * n
    return Page(g, first, min(g.end(sec), first + n), photos).also { cache.put(k, it) }
  }

  fun peek(g: Grid, level: Int, sec: Int, block: Int): Page? = cache.get(key(g, level, sec, block))

  /** Main thread, once per frame: what is on screen first, then the margin. [fast] means nobody can read it yet. */
  fun want(list: ArrayList<Page>, visible: Int, fast: Boolean, budget: Long, now: Long) {
    if (fast != paused || list != wanted) synchronized(lock) {
      wanted = ArrayList(list)
      onScreen = visible
      paused = fast
      lock.notifyAll()
    }
    var used = 0L
    for (k in 0 until cache.size()) used += cache.valueAt(k).bytes
    for (k in list.indices) list[k].seen = now
    if (used > budget) evict(used, budget, now)
  }

  private fun evict(total: Long, budget: Long, now: Long) {
    var used = total
    val old = (0 until cache.size()).filter { cache.valueAt(it).seen != now }.sortedBy { cache.valueAt(it).seen }
    val gone = ArrayList<Long>()
    for (k in old) {
      if (used <= budget) break
      val p = cache.valueAt(k)
      used -= p.bytes
      gone += cache.keyAt(k)
      synchronized(lock) { kill(p) }
    }
    for (k in gone) cache.remove(k)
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

  val ready get() = synchronized(lock) { wanted.isNotEmpty() && wanted.all { it.complete } }

  private class Job(val page: Page, val kind: Int, val item: Int)

  private fun pick(): Job? {
    val now = SystemClock.uptimeMillis()
    for (p in wanted) {
      if (!p.publishing && p.dirty && (p.left == 0 || now - p.published > FADE)) {
        p.publishing = true
        p.dirty = false
        return Job(p, PUBLISH, 0)
      }
    }
    if (paused) return null
    for (p in wanted) if (!p.based && p.soft == null && !p.complete && !p.dead) {
      p.soft = Bitmap.createBitmap(p.width, p.height, Bitmap.Config.ARGB_8888)
      return Job(p, BASE, 0)
    }
    // The page furthest behind goes first, so the whole screen advances together; the margin waits for it.
    var best: Page? = null
    var least = 2f
    wanted.forEachIndexed { k, p ->
      val done = p.next / p.count.toFloat() + if (k < onScreen) 0f else 1f
      if (p.based && p.next < p.count && done < least) {
        least = done
        best = p
      }
    }
    return best?.let { Job(it, PHOTO, it.item(it.next++)) }
  }

  private fun worker() = thread(isDaemon = true, name = "pages") {
    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    val flat = Paint()
    val src = Rect()
    val dst = RectF()
    fun place(p: Page, i: Int) {
      val k = i - p.first
      val x = (k % p.grid.cols) * p.grid.pitch
      val y = (k / p.grid.cols) * p.grid.pitch
      dst.set(x, y, x + p.grid.cell, y + p.grid.cell)
    }
    while (open) {
      val job = synchronized(lock) {
        pick().also { if (it == null && open) lock.wait(if (wanted.any { p -> p.dirty }) 40L else 0L) }
      } ?: continue
      val p = job.page
      val soft = synchronized(lock) { p.soft }
      when (job.kind) {
        BASE -> {
          val canvas = soft?.let { Canvas(it) }
          for (i in p.first until p.until) {
            flat.color = photos.color(i)
            place(p, i)
            canvas?.drawRect(dst, flat)
          }
          synchronized(lock) {
            p.based = true
            // Flat cells look like the placeholder, so the first thing worth showing is a first batch of photos.
            p.published = SystemClock.uptimeMillis() - FADE / 2
            lock.notifyAll()
          }
        }
        PHOTO -> {
          decoding.acquire()
          val b = try {
            photos.decode(job.item, ceil(p.grid.cell).toInt(), hardware = false)
          } finally {
            decoding.release()
          }
          val side = min(b.width, b.height)
          src.set((b.width - side) / 2, (b.height - side) / 2, (b.width + side) / 2, (b.height + side) / 2)
          place(p, job.item)
          // Cells never overlap, so drawing different cells of one page from several threads needs no lock.
          soft?.let { Canvas(it).drawBitmap(b, src, dst, paint) }
          b.recycle()
          synchronized(lock) {
            p.left--
            p.dirty = true
            if (p.left == 0) lock.notifyAll()
          }
        }
        else -> {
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

  companion object {
    const val FADE = 320L
    private const val BASE = 0
    private const val PHOTO = 1
    private const val PUBLISH = 2
  }
}
