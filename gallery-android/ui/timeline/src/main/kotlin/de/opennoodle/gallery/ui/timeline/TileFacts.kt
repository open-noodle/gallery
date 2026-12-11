package de.opennoodle.gallery.ui.timeline

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TileMarks
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** What is written on a tile, ready to be drawn. */
class TileFacts(marks: TileMarks, count: (Int) -> String) {
  val duration: String? = marks.durationMs?.let(Marks::duration)
  val isAnimated = marks.isAnimated
  val stack: String? = marks.stackCount.takeIf { it > 1 }?.let(count)

  /** 0 when the photo is in none of the user's spaces. */
  val spaces = marks.spaces
  val spaceText: String? = marks.spaces.takeIf { it > 1 }?.let(count)

  /** The space's when there is one, white when there are several. */
  val spaceColor: Int = if (marks.spaces == 1) SpaceColors.of(marks.spaceColor) else 0xFFFFFFFF.toInt()
}

/** `spaceBadgeColor`: the light end of a space's gradient, which reads on a photo. */
object SpaceColors {
  fun of(name: String?): Int = when (name) {
    "pink" -> 0xFFF9A8D4
    "red" -> 0xFFF87171
    "yellow" -> 0xFFFDE047
    "blue" -> 0xFF60A5FA
    "green" -> 0xFF4ADE80
    "purple" -> 0xFFC084FC
    "orange" -> 0xFFFB923C
    "gray" -> 0xFF9CA3AF
    "amber" -> 0xFFFBBF24
    // Primary, and what a later server may call one: a lighter indigo, as its light end is still dark.
    else -> 0xFF818CF8
  }.toInt()
}

/**
 * The facts of tiles on screen. What the grid shows is asked for when it rests and kept up to date while it does; what was seen
 * lately is kept. Main thread.
 */
class FactsLoader(
  private val scope: CoroutineScope,
  private val marks: (List<RowKey>) -> Flow<List<TileMarks>>,
  private val count: (Int) -> String,
  private val onReady: () -> Unit,
) {
  private val known = RowMap<TileFacts>()
  private val wanted = MutableSharedFlow<List<RowKey>>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  private var first = -1
  private var last = -1
  private var shown: IndexSnapshot? = null

  /** Reads until the job it gives is cancelled, or its scope ends: [rememberFactsLoader] does both. */
  fun start() = scope.launch {
    wanted.collectLatest { rows ->
      marks(rows).collect { found ->
        if (known.size > MOST) known.clear()
        for (one in found) known.put(one.row.high, one.row.low, TileFacts(one, count))
        onReady()
      }
    }
  }

  fun get(high: Long, low: Long): TileFacts? = known.get(high, low)

  /** Positions on screen. */
  fun want(snapshot: IndexSnapshot, from: Int, to: Int) {
    if (shown === snapshot && from == first && to == last || to < from || from < 0 || to >= snapshot.size) return
    shown = snapshot
    first = from
    last = to
    wanted.tryEmit(List(to - from + 1) { snapshot.key(from + it) })
  }

  private companion object {
    const val MOST = 4_096
  }
}

/** Values by row key that make no object to be found. One thread. */
internal class RowMap<V : Any> {
  private var high = LongArray(64)
  private var low = LongArray(64)
  private var values = arrayOfNulls<Any>(64)
  var size = 0
    private set

  @Suppress("UNCHECKED_CAST")
  fun get(high: Long, low: Long): V? {
    var i = slot(high, low)
    while (true) {
      val value = values[i] ?: return null
      if (this.low[i] == low && this.high[i] == high) return value as V
      i = (i + 1) and (values.size - 1)
    }
  }

  fun put(high: Long, low: Long, value: V) {
    if (size * 2 >= values.size) grow()
    var i = slot(high, low)
    while (values[i] != null && (this.low[i] != low || this.high[i] != high)) i = (i + 1) and (values.size - 1)
    if (values[i] == null) size++
    this.high[i] = high
    this.low[i] = low
    values[i] = value
  }

  fun clear() {
    values.fill(null)
    size = 0
  }

  private fun slot(high: Long, low: Long): Int = (((low xor (high * -0x3d4d51c2d82b14b1L)) * -0x61c8864680b583ebL) ushr 32).toInt() and (values.size - 1)

  private fun grow() {
    val oldHigh = high
    val oldLow = low
    val oldValues = values
    high = LongArray(oldHigh.size * 2)
    low = LongArray(high.size)
    values = arrayOfNulls(high.size)
    size = 0
    @Suppress("UNCHECKED_CAST")
    for (i in oldValues.indices) oldValues[i]?.let { put(oldHigh[i], oldLow[i], it as V) }
  }
}

/** Two numbers per row: where its cell was. */
internal class RowPlaces {
  private val index = RowMap<IntArray>()
  private var x = FloatArray(256)
  private var y = FloatArray(256)
  val size get() = index.size

  /** -1 when the row was not there. */
  fun find(high: Long, low: Long): Int = index.get(high, low)?.get(0) ?: -1

  fun x(at: Int) = x[at]
  fun y(at: Int) = y[at]

  fun put(high: Long, low: Long, x: Float, y: Float) {
    val at = index.size
    if (at == this.x.size) {
      this.x = this.x.copyOf(at * 2)
      this.y = this.y.copyOf(at * 2)
    }
    this.x[at] = x
    this.y[at] = y
    index.put(high, low, intArrayOf(at))
  }

  fun clear() = index.clear()
}

/**
 * A [FactsLoader] made again whenever [keys] change, which reads while it is in the composition: the one before stops, where it went
 * on reading as long as the page did.
 */
@Composable
fun rememberFactsLoader(vararg keys: Any?, marks: (List<RowKey>) -> Flow<List<TileMarks>>, count: (Int) -> String, onReady: () -> Unit): FactsLoader {
  val scope = rememberCoroutineScope()
  val loader = remember(*keys) { FactsLoader(scope, marks, count, onReady) }
  DisposableEffect(loader) {
    val reading = loader.start()
    onDispose { reading.cancel() }
  }
  return loader
}
