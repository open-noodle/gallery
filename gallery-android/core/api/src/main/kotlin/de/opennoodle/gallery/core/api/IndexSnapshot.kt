package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RowKey
import kotlinx.serialization.Serializable

/** Which photos the main timeline shows: everything, what is in no space, or what came through spaces. */
@Serializable
enum class LibraryView { Both, Personal, Spaces }

/**
 * [days] of a snapshot fall, except in [OldestFirst], and in [Ranked], where they are in no order. In [LastAddedFirst] they are the days of the upload, in [LastTrashedFirst]
 * those it went to the trash.
 */
enum class TimelineOrder {
  NewestFirst, OldestFirst, LastAddedFirst, LastTrashedFirst,

  /** A search's answer by relevance: one group in the server's order, without headings. Its days are for a screen reader. */
  Ranked,
}

/** What a tile draws without asking for details. Stored in the database: a bit never changes its meaning. */
object TileFlags {
  const val VIDEO = 1
  const val MOTION = 2
  const val FAVORITE = 4
  const val EDITED = 8
  const val STACK = 16
  const val ON_SERVER = 32
  const val ON_DEVICE = 64

  /** A model picked it. 128 is the iPhone app's: an animated image. */
  const val AI_STAR = 256
}

/**
 * Rows that another row of the timeline stands for: device files whose photo, as their checksum tells, is already there; in a
 * search's answer, the stand-ins of a month just read and the photos that took their places ([fromHigh], [toHigh]: whole keys, where
 * rows have high halves). Pairs, in no order. A selection, an anchor or a viewer that holds such a row goes on with the other one.
 */
class RowSuccessors(
  private val from: LongArray,
  private val to: LongArray,
  private val fromHigh: LongArray? = null,
  private val toHigh: LongArray? = null,
) {
  init {
    require(fromHigh == null || fromHigh.size == from.size && toHigh?.size == to.size)
  }

  val size: Int get() = from.size

  private fun fromAt(i: Int) = RowKey(fromHigh?.get(i) ?: 0, from[i])

  private fun toAt(i: Int) = RowKey(toHigh?.get(i) ?: 0, to[i])

  /** A scan. */
  fun of(key: RowKey): RowKey? {
    if (fromHigh == null) {
      if (key.high != 0L) return null
      val i = from.indexOf(key.low)
      return if (i < 0) null else RowKey(0, to[i])
    }
    for (i in from.indices) if (from[i] == key.low && fromHigh[i] == key.high) return toAt(i)
    return null
  }

  /** One scan for all of [keys]. */
  fun of(keys: Set<RowKey>): Map<RowKey, RowKey> {
    val out = HashMap<RowKey, RowKey>()
    if (keys.isNotEmpty()) for (i in from.indices) {
      val key = fromAt(i)
      if (key in keys) out.putIfAbsent(key, toAt(i))
    }
    return out
  }

  companion object {
    val None = RowSuccessors(LongArray(0), LongArray(0))
  }
}

/**
 * Every photo of a timeline in order, as parallel arrays, never changed once published. [days] are days since 1970,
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
  /**
   * Each photo's height over its width times [Shape.UNIT], 0 where it is not known; null when none is known, when every photo
   * is taken for a square. Only the main timeline reads them: the nearest level shows each photo whole, at its own shape.
   */
  val shapes: ShortArray? = null,
) {
  init {
    require(shapes == null || shapes.size == size)
  }

  /** A photo's height over its width as [shapes] keeps it: between a quarter and four, wider and taller ones as those. */
  object Shape {
    const val UNIT = 4096
    const val LEAST = UNIT / 4
    const val MOST = UNIT * 4

    /** 0 where either side is not known. The database works it out the same way, as a generated column. */
    fun encode(width: Long, height: Long): Short =
      if (width <= 0 || height <= 0) 0 else (height * UNIT / width).coerceIn(LEAST.toLong(), MOST.toLong()).toInt().toShort()
  }

  /** Height over width; 0 where it is not known. */
  fun shape(position: Int): Float = if (shapes == null) 0f else shapes[position] / Shape.UNIT.toFloat()

  /** All of [keyHigh] are 0: a row is [keyLow] alone. */
  val hasSmallKeys: Boolean get() = keysHigh == null

  fun keyHigh(position: Int): Long = if (keysHigh == null) 0 else keysHigh[position]
  fun keyLow(position: Int): Long = keysLow[position]
  fun key(position: Int) = RowKey(keyHigh(position), keyLow(position))

  /** The same photos in the same places with other tiles, and [shapes]. The unchanged arrays are shared. */
  fun with(version: Long, colors: IntArray, flags: IntArray, shapes: ShortArray? = this.shapes): IndexSnapshot {
    require(colors.size == size && flags.size == size)
    return IndexSnapshot(version, size, keysHigh, keysLow, days, colors, flags, sectionStarts, order, successors, shapes)
  }

  /** The same photos in the same places, whatever their tiles show. */
  fun hasSamePlaces(other: IndexSnapshot): Boolean = this === other || size == other.size && order == other.order &&
    (keysLow === other.keysLow || keysLow.contentEquals(other.keysLow)) && (days === other.days || days.contentEquals(other.days)) &&
    hasSameShapes(other) &&
    (keysHigh === other.keysHigh || keysHigh contentEquals other.keysHigh || (0 until size).all { keyHigh(it) == other.keyHigh(it) })

  /**
   * [other] with photos after its end and nothing else changed: every photo it had is in its place, with its day and shape. A search
   * that reads its answer page by page grows like this.
   */
  fun grows(other: IndexSnapshot): Boolean {
    if (size <= other.size || order != other.order) return false
    for (i in 0 until other.size) {
      if (keysLow[i] != other.keysLow[i] || keyHigh(i) != other.keyHigh(i) || days[i] != other.days[i] || shape(i) != other.shape(i)) return false
    }
    return true
  }

  /** The same without [rows], which are low halves of keys that have no high one. */
  fun without(version: Long, rows: Set<Long>): IndexSnapshot {
    val gone = RowKeys().also { set -> rows.forEach { set.add(RowKey(0, it)) } }
    val kept = IntArray(size)
    var count = 0
    for (i in 0 until size) if (keyHigh(i) != 0L || !gone.contains(0, keysLow[i])) kept[count++] = i
    if (count == size) return IndexSnapshot(version, size, keysHigh, keysLow, days, colors, flags, sectionStarts, order, successors, shapes)
    fun of(values: IntArray) = IntArray(count) { values[kept[it]] }
    val days = of(days)
    val sections = IntArray(sectionStarts.size)
    var sectionCount = 0
    for (i in 0 until count) if (i == 0 || days[i] != days[i - 1]) sections[sectionCount++] = i
    return IndexSnapshot(
      version, count, keysHigh?.let { high -> LongArray(count) { high[kept[it]] } }, LongArray(count) { keysLow[kept[it]] }, days, of(colors),
      of(flags), sections.copyOf(sectionCount), order, successors, shapes?.let { all -> ShortArray(count) { all[kept[it]] } },
    )
  }

  /** The same photos in the same places with the same tiles: nothing to show anew. [version] and [successors] may differ. */
  fun shows(other: IndexSnapshot): Boolean = size == other.size && order == other.order && keysLow.contentEquals(other.keysLow) &&
    days.contentEquals(other.days) && colors.contentEquals(other.colors) && flags.contentEquals(other.flags) &&
    hasSameShapes(other) &&
    (keysHigh contentEquals other.keysHigh || (0 until size).all { keyHigh(it) == other.keyHigh(it) })

  /** No list is as good as one where none is known. */
  private fun hasSameShapes(other: IndexSnapshot): Boolean {
    val mine = shapes
    val theirs = other.shapes
    return mine === theirs || mine contentEquals theirs || mine == null && theirs!!.all { it == 0.toShort() } ||
      theirs == null && mine!!.all { it == 0.toShort() }
  }

  /** -1 when [key] is not here. A scan: for one anchor or the open photo, not for a selection. */
  fun positionOf(key: RowKey): Int {
    for (i in 0 until size) if (keyLow(i) == key.low && keyHigh(i) == key.high) return i
    return -1
  }
}
