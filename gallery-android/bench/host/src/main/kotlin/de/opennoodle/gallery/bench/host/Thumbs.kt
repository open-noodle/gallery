package de.opennoodle.gallery.bench.host

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.Shader
import android.os.Process
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Semaphore
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

/** A bitmap plus a paint whose shader is already centre-cropped, so drawing a rounded cell allocates nothing. */
class Thumb(val bitmap: Bitmap, val item: Int, val tier: Int) {
  val side = min(bitmap.width, bitmap.height).toFloat()
  val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
    shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
      setLocalMatrix(Matrix().apply { setTranslate(-(bitmap.width - side) / 2f, -(bitmap.height - side) / 2f) })
    }
  }

  /** A shader makes its native half at its first use. Here that is on the worker, not in the frame it is first drawn in. */
  fun prime(scratch: Picture) {
    scratch.beginRecording(1, 1).drawRect(0f, 0f, 1f, 1f, paint)
    scratch.endRecording()
  }
}

/** One texture per photo, for the large levels. Slots belong to the main thread; workers post results back. */
class Thumbs(private val photos: Photos, count: Int, private val onLoaded: () -> Unit) {
  private val slots = Array(SIDES.size) { arrayOfNulls<Thumb>(count) }
  private val busy = Array(SIDES.size) { BooleanArray(count) }
  private val loaded = ArrayDeque<Thumb>()
  private var used = 0L
  private val queue = ArrayDeque<Long>()
  @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN") private val lock = Object()
  private val done = ConcurrentLinkedQueue<Thumb>()
  private val dropped = ConcurrentLinkedQueue<Long>()
  private val decoding = Semaphore(max(2, Runtime.getRuntime().availableProcessors() / 3))
  private var wake = false

  @Volatile private var lo = 0
  @Volatile private var hi = 0
  @Volatile private var open = true

  init {
    repeat(6) { worker() }
  }

  fun tier(cell: Float) = if (cell <= 120) 0 else if (cell <= 300) 1 else 2

  fun best(i: Int): Thumb? = slots[2][i] ?: slots[1][i] ?: slots[0][i]

  /** Main thread. Work that left the margin around [from]..[to] is dropped, not finished. */
  fun want(from: Int, to: Int, tier: Int) {
    val margin = max(40, to - from)
    lo = from - margin
    hi = to + margin
    for (i in to downTo from) request(i, tier)
    for (i in to + 1..min(slots[0].size - 1, to + margin / 2)) request(i, tier)
    synchronized(lock) {
      if (wake) lock.notifyAll()
      wake = false
    }
  }

  private fun request(i: Int, tier: Int) {
    if (busy[tier][i] || slots[tier][i] != null) return
    busy[tier][i] = true
    synchronized(lock) {
      queue.addFirst(i * 4L + tier)
      wake = true
    }
  }

  /** Takes a bounded batch of finished bitmaps, so a burst never lands in a single frame. */
  fun drain(max: Int) {
    while (true) {
      val key = dropped.poll() ?: break
      busy[(key % 4).toInt()][(key / 4).toInt()] = false
    }
    for (n in 0 until max) {
      val t = done.poll() ?: break
      busy[t.tier][t.item] = false
      slots[t.tier][t.item] = t
      loaded.addLast(t)
      used += t.bitmap.width * t.bitmap.height * 4L
    }
    while (used > BUDGET && loaded.isNotEmpty()) {
      val t = loaded.removeFirst()
      used -= t.bitmap.width * t.bitmap.height * 4L
      if (t.item in lo..hi) {
        // Still near the screen: to the back of the line.
        loaded.addLast(t)
        used += t.bitmap.width * t.bitmap.height * 4L
        break
      }
      slots[t.tier][t.item] = null
    }
    if (done.isNotEmpty()) onLoaded()
  }

  fun close() {
    open = false
    synchronized(lock) { lock.notifyAll() }
  }

  private fun worker() = thread(isDaemon = true, name = "thumbs") {
    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
    val scratch = Picture()
    while (open) {
      val key = synchronized(lock) {
        while (open && queue.isEmpty()) lock.wait()
        queue.removeFirstOrNull()
      } ?: continue
      val i = (key / 4).toInt()
      if (i !in lo..hi) {
        dropped.add(key)
        continue
      }
      decoding.acquire()
      try {
        done.add(Thumb(photos.decode(i, SIDES[(key % 4).toInt()], hardware = true), i, (key % 4).toInt()).apply { prime(scratch) })
      } finally {
        decoding.release()
      }
      onLoaded()
    }
  }

  private companion object {
    val SIDES = intArrayOf(120, 256, 400)
    const val BUDGET = 224L shl 20
  }
}
