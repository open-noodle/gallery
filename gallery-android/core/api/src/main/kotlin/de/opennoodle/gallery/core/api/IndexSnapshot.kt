package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RowKey
import kotlinx.serialization.Serializable

/** Which photos the main timeline shows: everything, what is in no space, or what came through spaces. */
@Serializable
enum class LibraryView { Both, Personal, Spaces }

/**
 * [days] of a snapshot fall, except in [OldestFirst]. In [LastAddedFirst] they are the days of the upload, in [LastTrashedFirst]
 * those it went to the trash.
 */
enum class TimelineOrder { NewestFirst, OldestFirst, LastAddedFirst, LastTrashedFirst }

/** What a tile draws without asking for details. Stored in the database: a bit never changes its meaning. */
object TileFlags {
  const val VIDEO = 1
  const val MOTION = 2
  const val FAVORITE = 4
  const val EDITED = 8
  const val STACK = 16
  const val ON_SERVER = 32
  const val ON_DEVICE = 64
}

/**
 * Rows that another row of the timeline stands for: device files whose photo, as their checksum tells, is already there.
 * Pairs, in no order. A selection, an anchor or a viewer that holds such a row goes on with the other one.
 */
class RowSuccessors(private val from: LongArray, private val to: LongArray) {
  val size: Int get() = from.size

  /** A scan. */
  fun of(key: RowKey): RowKey? {
    if (key.high != 0L) return null
    val i = from.indexOf(key.low)
    return if (i < 0) null else RowKey(0, to[i])
  }

  /** One scan for all of [keys]. */
  fun of(keys: Set<RowKey>): Map<RowKey, RowKey> {
    val out = HashMap<RowKey, RowKey>()
    if (keys.isNotEmpty()) for (i in from.indices) {
      val key = RowKey(0, from[i])
      if (key in keys) out.putIfAbsent(key, RowKey(0, to[i]))
    }
    return out
  }

  companion object {
    val None = RowSuccessors(LongArray(0), LongArray(0))
  }
}

/**
 * Every photo of a timeline in order, as parallel arrays, never changed once published (4.3). [days] are days since 1970,
 * [colors] opaque ARGB or 0 where unknown. [sectionStarts] are the positions at which [days] changes, 0 first.
 * No [keysHigh] means they are all 0.
 */
class IndexSnapshot(
  val version: Long,
  val size: Int,
  private val keysHigh: LongArray?,
  private val keysLow: LongArray,
  val days: IntArray,
  val colors: IntArray,
  val flags: IntArray,
  val sectionStarts: IntArray,
  val order: TimelineOrder = TimelineOrder.NewestFirst,
  val successors: RowSuccessors = RowSuccessors.None,
) {
  /** All of [keyHigh] are 0: a row is [keyLow] alone. */
  val hasSmallKeys: Boolean get() = keysHigh == null

  fun keyHigh(position: Int): Long = if (keysHigh == null) 0 else keysHigh[position]
  fun keyLow(position: Int): Long = keysLow[position]
  fun key(position: Int) = RowKey(keyHigh(position), keyLow(position))

  /** The same photos in the same places with other tiles. The unchanged arrays are shared. */
  fun with(version: Long, colors: IntArray, flags: IntArray): IndexSnapshot {
    require(colors.size == size && flags.size == size)
    return IndexSnapshot(version, size, keysHigh, keysLow, days, colors, flags, sectionStarts, order, successors)
  }

  /** The same photos in the same places, whatever their tiles show. */
  fun hasSamePlaces(other: IndexSnapshot): Boolean = this === other || size == other.size && order == other.order &&
    (keysLow === other.keysLow || keysLow.contentEquals(other.keysLow)) && (days === other.days || days.contentEquals(other.days)) &&
    (keysHigh === other.keysHigh || keysHigh contentEquals other.keysHigh || (0 until size).all { keyHigh(it) == other.keyHigh(it) })

  /** The same without [rows], which are low halves of keys that have no high one. */
  fun without(version: Long, rows: Set<Long>): IndexSnapshot {
    val gone = RowKeys().also { set -> rows.forEach { set.add(RowKey(0, it)) } }
    val kept = IntArray(size)
    var count = 0
    for (i in 0 until size) if (keyHigh(i) != 0L || !gone.contains(0, keysLow[i])) kept[count++] = i
    if (count == size) return IndexSnapshot(version, size, keysHigh, keysLow, days, colors, flags, sectionStarts, order, successors)
    fun of(values: IntArray) = IntArray(count) { values[kept[it]] }
    val days = of(days)
    val sections = IntArray(sectionStarts.size)
    var sectionCount = 0
    for (i in 0 until count) if (i == 0 || days[i] != days[i - 1]) sections[sectionCount++] = i
    return IndexSnapshot(
      version, count, keysHigh?.let { high -> LongArray(count) { high[kept[it]] } }, LongArray(count) { keysLow[kept[it]] }, days, of(colors),
      of(flags), sections.copyOf(sectionCount), order, successors,
    )
  }

  /** The same photos in the same places with the same tiles: nothing to show anew. [version] and [successors] may differ. */
  fun shows(other: IndexSnapshot): Boolean = size == other.size && order == other.order && keysLow.contentEquals(other.keysLow) &&
    days.contentEquals(other.days) && colors.contentEquals(other.colors) && flags.contentEquals(other.flags) &&
    (keysHigh contentEquals other.keysHigh || (0 until size).all { keyHigh(it) == other.keyHigh(it) })

  /** -1 when [key] is not here. A scan: for one anchor or the open photo, not for a selection. */
  fun positionOf(key: RowKey): Int {
    for (i in 0 until size) if (keyLow(i) == key.low && keyHigh(i) == key.high) return i
    return -1
  }
}
