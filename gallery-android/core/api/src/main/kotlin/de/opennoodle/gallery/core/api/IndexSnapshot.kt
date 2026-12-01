package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RowKey

/** Which photos the main timeline shows: everything, what is in no space, or what came through spaces. */
enum class LibraryView { Both, Personal, Spaces }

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
) {
  fun keyHigh(position: Int): Long = if (keysHigh == null) 0 else keysHigh[position]
  fun keyLow(position: Int): Long = keysLow[position]
  fun key(position: Int) = RowKey(keyHigh(position), keyLow(position))

  /** The same photos in the same places with other tiles. The unchanged arrays are shared. */
  fun with(version: Long, colors: IntArray, flags: IntArray): IndexSnapshot {
    require(colors.size == size && flags.size == size)
    return IndexSnapshot(version, size, keysHigh, keysLow, days, colors, flags, sectionStarts)
  }

  /** -1 when [key] is not here. A scan: for one anchor or the open photo, not for a selection. */
  fun positionOf(key: RowKey): Int {
    for (i in 0 until size) if (keyLow(i) == key.low && keyHigh(i) == key.high) return i
    return -1
  }
}
