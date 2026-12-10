package de.opennoodle.gallery.bench.host

import android.os.Process
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TileMarks
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import java.security.MessageDigest
import kotlin.concurrent.thread

/** Days of the photos, newest first, the same on every device and in every run. */
fun sampleDays(count: Int): IntArray {
  val days = IntArray(count)
  var day = 20_000
  var left = 0
  var seed = 12345
  for (i in 0 until count) {
    if (left == 0) {
      seed = seed * 1103515245 + 12345
      val r = (seed ushr 16) and 0x7fff
      left = if (r % 11 == 0) 120 + r % 180 else 2 + r % 22
      day -= 1 + (if (r % 7 == 0) 2 else 0)
    }
    days[i] = day
    left--
  }
  return days
}

/** The arrays of the real index, made instead of read: what the grid gets is the same. */
class FakeCore(private val photos: Photos, private val size: Int) {
  private val days = sampleDays(size)
  private val keys = LongArray(size) { size - it.toLong() }
  private val flags = IntArray(size) { i ->
    // As unusual as in a library.
    TileFlags.ON_SERVER or (if (i % 23 == 0) TileFlags.VIDEO else 0) or (if (i % 31 == 0) TileFlags.FAVORITE else 0) or (if (i % 47 == 0) TileFlags.STACK else 0)
  }
  private var version = 0L
  private var next = size.toLong()

  val first: IndexSnapshot = snapshot(keys, days, flags)
  private var last = first

  private fun snapshot(keys: LongArray, days: IntArray, flags: IntArray): IndexSnapshot {
    val colors = IntArray(keys.size) { photos.color(keys[it]) }
    val starts = IntArray(days.size)
    var n = 0
    for (i in days.indices) if (i == 0 || days[i] != days[i - 1]) starts[n++] = i
    return IndexSnapshot(++version, keys.size, null, keys, days, colors, flags, starts.copyOf(n))
  }

  fun reset() {
    last = first
  }

  /** What a sync brings: [count] photos all over the library. */
  fun more(count: Int): IndexSnapshot {
    val old = last
    val keys = LongArray(old.size + count)
    val days = IntArray(keys.size)
    val flags = IntArray(keys.size)
    val step = old.size / count
    var from = 0
    for (i in keys.indices) {
      if (i % (step + 1) == step && i - from < count) {
        keys[i] = ++next
        days[i] = old.days[from - 1]
        flags[i] = TileFlags.ON_SERVER
      } else {
        keys[i] = old.keyLow(from)
        days[i] = old.days[from]
        flags[i] = old.flags[from++]
      }
    }
    return snapshot(keys, days, flags).also { last = it }
  }

  /** What an upload or a favorite brings: the same photos with other tiles. */
  fun retiled(every: Int): IndexSnapshot {
    val old = last
    return old.with(++version, old.colors, IntArray(old.size) { if (it % every == 0) old.flags[it] xor TileFlags.FAVORITE else old.flags[it] }).also { last = it }
  }

  fun without(first: Int, count: Int): IndexSnapshot {
    val old = last
    val left = old.size - count
    fun from(i: Int) = if (i < first) i else i + count
    return snapshot(LongArray(left) { old.keyLow(from(it)) }, IntArray(left) { old.days[from(it)] }, IntArray(left) { old.flags[from(it)] }).also { last = it }
  }

  /** The marks of the first list, as the database gives them: a video's length, a stack's count. */
  fun marks(rows: List<RowKey>): List<TileMarks> = rows.map { row ->
    val at = (size - row.low).toInt()
    val tile = if (at in 0 until size) first.flags[at] else 0
    TileMarks(row, if (tile and TileFlags.VIDEO != 0) 4_000 + row.low % 600 * 1_000 else null, false, if (tile and TileFlags.STACK != 0) 3 else 0, 0, null)
  }

  fun details(rows: List<RowKey>): List<AssetDetails> = rows.map { row ->
    AssetDetails(
      AssetRef(row, RemoteId(1, row.low)), RemoteId(0, 1), AssetKind.Image, "", 0, 0, 300, 300, null, isFavorite = false, isEdited = false, motionVideo = null,
      isMotion = false, isAnimated = false, visibility = AssetVisibility.Timeline, deletedAt = null, uploadedAt = null, stack = null, library = null,
      thumbHash = null, deviceVersion = null, orientation = 0,
    )
  }
}

/** What goes on beside the screen in the worst of hours: lists that change, and files that are hashed, at the priorities the app has for them. */
class Load(private val core: FakeCore, private val submit: (IndexSnapshot) -> Unit) {
  @Volatile private var isOn = false
  private val threads = ArrayList<Thread>()

  fun start() {
    isOn = true
    threads += thread(name = "sync") {
      Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
      var turn = 0
      while (isOn) {
        // As often as an index is read while a sync writes.
        submit(if (turn++ % 4 == 0) core.more(40) else core.retiled(400))
        Thread.sleep(250)
      }
    }
    repeat(2) {
      threads += thread(name = "hash-$it") {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        val digest = MessageDigest.getInstance("SHA-1")
        val bytes = ByteArray(1 shl 16) { i -> i.toByte() }
        while (isOn) digest.update(bytes)
      }
    }
  }

  fun stop() {
    isOn = false
    threads.forEach { it.join() }
    threads.clear()
  }
}
