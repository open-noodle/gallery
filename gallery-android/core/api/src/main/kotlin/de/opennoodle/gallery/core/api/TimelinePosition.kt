package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RowKey
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.YearMonth

/**
 * The photo that stays where it is on screen, [offset] pixels from the top, whatever comes or goes around it. [day] finds the
 * neighborhood when the photo is gone and nothing else is known, as after the process was killed.
 */
@Serializable
data class TimelineAnchor(val row: RowKey, val day: Int, val offset: Int) {
  companion object {
    /** An offset: just under the header, whatever its height. A grid at its very top stands at its first photo there. */
    const val UNDER_HEADER = Int.MIN_VALUE
  }
}

/** What a screen keeps to come back. The index itself is built again. [density] is the grid's own number. */
@Serializable
data class TimelinePosition(val scope: TimelineScope, val density: Int, val anchor: TimelineAnchor?)

fun IndexSnapshot.anchorAt(position: Int, offset: Int) = TimelineAnchor(key(position), days[position], offset)

/**
 * Where to show [anchor], which was taken in [before]: the photo itself, or the row that continues it. Else what moved into its
 * place: the next photo of [before] that is still here, or the one before it. Else its day, or where that day would be. -1 when
 * there is nothing.
 */
fun IndexSnapshot.positionOf(anchor: TimelineAnchor, before: IndexSnapshot? = null): Int {
  if (size == 0) return -1
  positionOf(anchor.row).let { if (it >= 0) return it }
  successors.of(anchor.row)?.let { next -> positionOf(next).let { if (it >= 0) return it } }
  val was = before?.positionOf(anchor.row) ?: -1
  if (before != null && was >= 0) {
    val here = KeySet(this)
    for (i in was + 1 until before.size) if (here.contains(before, i)) return positionOf(before.key(i))
    for (i in was - 1 downTo 0) if (here.contains(before, i)) return positionOf(before.key(i))
  }
  return positionOfDay(anchor.day)
}

/**
 * The first photo of [day], or of the next day that has one in the order of the timeline; the last photo when none has. A ranked
 * list has its days in no order: its first photo.
 */
fun IndexSnapshot.positionOfDay(day: Int): Int {
  if (order == TimelineOrder.Ranked) return if (size == 0) -1 else 0
  var low = 0
  var high = sectionStarts.size
  while (low < high) {
    val middle = (low + high) ushr 1
    val found = days[sectionStarts[middle]]
    val isPast = if (order == TimelineOrder.OldestFirst) found >= day else found <= day
    if (isPast) high = middle else low = middle + 1
  }
  return if (low < sectionStarts.size) sectionStarts[low] else size - 1
}

/** The rows of a snapshot. Keys of the database come from one small sequence, so they are bits. */
internal class KeySet(snapshot: IndexSnapshot) {
  private var bits: LongArray? = null
  private var keys: HashSet<RowKey>? = null

  init {
    var largest = 0L
    var small = snapshot.hasSmallKeys
    for (i in 0 until snapshot.size) {
      val key = snapshot.keyLow(i)
      if (key < 0 || key > MOST) small = false
      if (key > largest) largest = key
    }
    if (small) {
      val set = LongArray((largest ushr 6).toInt() + 1)
      for (i in 0 until snapshot.size) snapshot.keyLow(i).let { set[(it ushr 6).toInt()] = set[(it ushr 6).toInt()] or (1L shl it.toInt()) }
      bits = set
    } else {
      keys = HashSet<RowKey>(snapshot.size * 2).also { set -> for (i in 0 until snapshot.size) set += snapshot.key(i) }
    }
  }

  fun contains(of: IndexSnapshot, position: Int): Boolean =
    if (bits == null) of.key(position) in keys!! else of.keyHigh(position) == 0L && isSet(of.keyLow(position))

  fun contains(key: RowKey): Boolean = if (bits == null) key in keys!! else key.high == 0L && isSet(key.low)

  private fun isSet(key: Long): Boolean {
    val set = bits!!
    val word = key ushr 6
    return key >= 0 && word < set.size && set[word.toInt()] and (1L shl key.toInt()) != 0L
  }

  private companion object {
    const val MOST = 1L shl 28
  }
}

/** What changed from one snapshot to the next. Positions are ascending. */
class SnapshotDiff(
  /** Positions of the earlier snapshot. */
  val removed: IntArray,
  /** Positions of the later one. */
  val inserted: IntArray,
  /** Rows that were on this phone only and are on the server now, as positions of the later one. */
  val merged: IntArray,
  /** Of the removed rows, those another row stands for now. */
  val continued: Map<RowKey, RowKey>,
) {
  companion object {
    fun between(earlier: IndexSnapshot, later: IndexSnapshot): SnapshotDiff {
      val here = KeySet(later)
      val removed = Positions()
      val local = HashSet<RowKey>()
      for (i in 0 until earlier.size) {
        if (!here.contains(earlier, i)) removed += i else if (earlier.flags[i] and TileFlags.ON_SERVER == 0) local += earlier.key(i)
      }
      val there = KeySet(earlier)
      val inserted = Positions()
      val merged = Positions()
      for (i in 0 until later.size) {
        if (!there.contains(later, i)) inserted += i
        else if (local.isNotEmpty() && later.flags[i] and TileFlags.ON_SERVER != 0 && later.key(i) in local) merged += i
      }
      val gone = removed.toArray()
      val continued = if (gone.isEmpty()) emptyMap() else {
        later.successors.of(gone.mapTo(HashSet()) { earlier.key(it) }).filterValues(here::contains)
      }
      return SnapshotDiff(gone, inserted.toArray(), merged.toArray(), continued)
    }
  }

  private class Positions {
    private var items = IntArray(16)
    private var size = 0

    operator fun plusAssign(position: Int) {
      if (size == items.size) items = items.copyOf(size * 2)
      items[size++] = position
    }

    fun toArray(): IntArray = items.copyOf(size)
  }
}

/** Why a timeline shows nothing. */
enum class EmptyTimeline {
  /** The first sync is not through: photos may be on their way. */
  Arriving,

  /** They may be, but the server cannot be reached. */
  Unreachable,

  /** The library view leaves everything out. */
  NothingInView,

  /** There is nothing: on Photos, time to set up the backup. */
  NothingHere,
}

/**
 * [status] is null when nobody is signed in. A narrowed view counts before a running sync, and nothing is said to be empty
 * while it may only not have arrived (mobile's `timeline_empty_state.widget.dart`, which knows only whether a sync runs).
 */
fun emptyTimeline(scope: TimelineScope, status: SyncStatus?, reachable: Boolean): EmptyTimeline = when {
  scope is TimelineScope.Main && scope.view != LibraryView.Both -> EmptyTimeline.NothingInView
  scope is TimelineScope.DeviceAlbum || status == null -> EmptyTimeline.NothingHere
  status.isRunning -> EmptyTimeline.Arriving
  status.completedAt != null -> EmptyTimeline.NothingHere
  reachable -> EmptyTimeline.Arriving
  else -> EmptyTimeline.Unreachable
}

/** The positions of the [number]th section, a day. */
fun IndexSnapshot.section(number: Int): IntRange =
  sectionStarts[number] until if (number + 1 < sectionStarts.size) sectionStarts[number + 1] else size

/** The positions of the month that [position] lies in. */
fun IndexSnapshot.month(position: Int): IntRange {
  val month = YearMonth.from(LocalDate.ofEpochDay(days[position].toLong()))
  val days = month.atDay(1).toEpochDay()..month.atEndOfMonth().toEpochDay()
  fun last(forward: Boolean): Int {
    var section = sectionStarts.binarySearch(position).let { if (it >= 0) it else -it - 2 }
    while (true) {
      val next = if (forward) section + 1 else section - 1
      if (next !in sectionStarts.indices || this.days[sectionStarts[next]].toLong() !in days) return section
      section = next
    }
  }
  return section(last(forward = false)).first..section(last(forward = true)).last
}
