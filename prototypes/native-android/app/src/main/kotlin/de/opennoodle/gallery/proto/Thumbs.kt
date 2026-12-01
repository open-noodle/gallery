package de.opennoodle.gallery.proto

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import java.nio.ByteBuffer
import java.util.concurrent.Semaphore
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

/** A bitmap plus a paint whose shader is already centre-cropped, so drawing a rounded cell allocates nothing. */
class Thumb(val bitmap: Bitmap, fade: Boolean) {
  val side = min(bitmap.width, bitmap.height).toFloat()
  val born = if (fade) SystemClock.uptimeMillis() else 0L
  val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
    shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
      setLocalMatrix(Matrix().apply { setTranslate(-(bitmap.width - side) / 2f, -(bitmap.height - side) / 2f) })
    }
  }
}

const val HASH = 3

/** Tiers: 0 tiny, 1 thumbnail, 2 preview, 3 thumbhash. Slots are main-thread only; workers post results back. */
class Thumbs(private val api: Api, val lib: Library) {
  private val slots = Array(4) { arrayOfNulls<Thumb>(lib.size) }
  private val busy = Array(4) { BooleanArray(lib.size) }
  private val loaded = ArrayDeque<Long>()
  private var used = 0L
  private val budget = 224L shl 20
  private val main = Handler(Looper.getMainLooper())
  private val net = ArrayDeque<Long>()
  private val hashes = ArrayDeque<Long>()
  private val lock = Object()

  @Volatile private var lo = 0

  @Volatile private var hi = 0

  @Volatile private var open = true
  private val decoding = Semaphore(max(2, Runtime.getRuntime().availableProcessors() / 3))
  var onLoaded: () -> Unit = {}

  init {
    repeat(8) { worker(net) }
    repeat(2) { worker(hashes) }
  }

  fun close() {
    open = false
    synchronized(lock) { lock.notifyAll() }
  }

  /** Only rows near the viewport are worth loading; queued work outside it is dropped, not finished. */
  fun window(from: Int, to: Int) {
    val m = max(40, to - from)
    lo = from - m
    hi = to + m
  }

  private var wake = false

  /** Wakes the workers once per frame rather than once per request. */
  fun flush() {
    synchronized(lock) {
      if (wake) lock.notifyAll()
      wake = false
    }
  }

  private class Done(val key: Long, val bitmap: Bitmap?)

  private val done = java.util.concurrent.ConcurrentLinkedQueue<Done>()

  /** Takes a bounded batch of finished bitmaps, so a burst never lands in a single frame. */
  fun drain(max: Int) {
    var n = 0
    while (n < max) {
      val d = done.poll() ?: break
      val i = (d.key / 4).toInt()
      val tier = (d.key % 4).toInt()
      busy[tier][i] = false
      val b = d.bitmap ?: continue
      slots[tier][i] = Thumb(b, tier != HASH)
      loaded.addLast(d.key)
      used += bytes(b)
      n++
    }
    if (n > 0) trim()
    if (done.isNotEmpty()) onLoaded()
  }

  fun get(i: Int, tier: Int): Thumb? = slots[tier][i]

  /** Sharpest bitmap already in memory. */
  fun best(i: Int): Thumb? = slots[2][i] ?: slots[1][i] ?: slots[0][i] ?: slots[HASH][i]

  fun request(i: Int, tier: Int) {
    if (busy[tier][i] || slots[tier][i] != null || (tier == HASH && lib.hash[i] == null)) return
    busy[tier][i] = true
    synchronized(lock) {
      (if (tier == HASH) hashes else net).addFirst(i * 4L + tier)
      wake = true
    }
  }

  private fun worker(queue: ArrayDeque<Long>) = thread(isDaemon = true) {
    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
    while (open) {
      var key = -1L
      synchronized(lock) {
        while (queue.isEmpty() && open) lock.wait()
        if (open) key = queue.removeFirst()
      }
      if (key < 0) return@thread
      val i = (key / 4).toInt()
      val tier = (key % 4).toInt()
      val wanted = i in lo..hi
      val bmp = if (wanted) runCatching { load(i, tier) }.getOrNull() else null
      val failed = wanted && bmp == null
      if (failed) main.postDelayed({ busy[tier][i] = false }, 2000L) else done.add(Done(key, bmp))
      if (open) onLoaded()
    }
  }

  private fun bytes(b: Bitmap) = b.width * b.height * 4L

  private fun trim() {
    var tries = loaded.size
    while (used > budget && tries-- > 0) {
      val key = loaded.removeFirst()
      val i = (key / 4).toInt()
      if (i in lo..hi) {
        loaded.addLast(key)
        continue
      }
      val tier = (key % 4).toInt()
      slots[tier][i]?.let { used -= bytes(it.bitmap) }
      slots[tier][i] = null
    }
  }

  private fun load(i: Int, tier: Int): Bitmap? {
    if (tier == HASH) return lib.hash[i]?.let(ThumbHash::decode)
    val kind = if (tier == 2) "preview" else "thumbnail"
    val target = when (tier) { 0 -> 96; 1 -> 320; else -> 720 }
    val data = api.bytes("/assets/${lib.id[i]}/thumbnail?size=$kind")
    decoding.acquire()
    return try {
      decode(data, target)
    } finally {
      decoding.release()
    }
  }

  companion object {
    /** Hardware bitmaps. ImageDecoder keeps an Ultra HDR gain map when the file has one. */
    fun decode(data: ByteArray, shortSide: Int): Bitmap =
      ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data))) { d, info, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_HARDWARE
        val s = shortSide / min(info.size.width, info.size.height).toFloat()
        if (s < 1f) d.setTargetSize(max(1, (info.size.width * s).toInt()), max(1, (info.size.height * s).toInt()))
      }
  }
}
