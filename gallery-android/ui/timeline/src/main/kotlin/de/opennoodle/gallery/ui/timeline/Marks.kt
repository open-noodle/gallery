package de.opennoodle.gallery.ui.timeline

import de.opennoodle.gallery.core.api.DragSelection
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.RowKey

/** What a tile of this list may be marked with. A list's own page says nothing about what all of it has in common. */
data class MarkRules(
  /** Photos that are only on this phone. The user can turn it off. */
  val storage: Boolean = true,
  /** Photos of a space. The user can turn it off; a space's own pages, the trash and the locked folder never have it. */
  val spaces: Boolean = true,
  /** Favorites in a list of favorites are nothing unusual. */
  val favorites: Boolean = true,
  val stacks: Boolean = true,
) {
  companion object {
    /** What is unusual in the list of [scope], as far as the user wants to be told. */
    fun of(scope: TimelineScope, storage: Boolean = true, spaces: Boolean = true) = MarkRules(
      // Where photos are is told where photos of this phone may be.
      storage = storage && (scope is TimelineScope.Main || scope is TimelineScope.DeviceAlbum),
      // A space's own lists would mark every tile, those of its people too; the trash is out of the spaces.
      spaces = spaces && scope !is TimelineScope.Space && scope !is TimelineScope.SpaceAlbum && scope !is TimelineScope.RemoteAssets && scope != TimelineScope.Trash,
      favorites = scope != TimelineScope.Favorites,
    )
  }
}

/** The mark in the upper corner. One: what the photo is. */
enum class KindMark { None, Video, Stack, Motion, Animated }

/** The mark in the lower corner: what happens to the photo. */
enum class StorageMark { None, OnDeviceOnly, Waiting, Uploading, Done, Failed }

/** "Mark only what is unusual": pure, so that a test says it. */
object Marks {
  /** A video says how long it is; otherwise a stack says so before what its cover is. */
  fun kind(flags: Int, isAnimated: Boolean, rules: MarkRules): KindMark = when {
    flags and TileFlags.VIDEO != 0 -> KindMark.Video
    rules.stacks && flags and TileFlags.STACK != 0 -> KindMark.Stack
    flags and TileFlags.MOTION != 0 -> KindMark.Motion
    isAnimated -> KindMark.Animated
    else -> KindMark.None
  }

  /** [upload] as [TileUploads.state] has it. A running or failed upload shows also where the user wants no storage marks. */
  fun storage(flags: Int, upload: Float, rules: MarkRules): StorageMark = when {
    upload == TileUploads.FAILED -> StorageMark.Failed
    upload == TileUploads.DONE -> StorageMark.Done
    upload == TileUploads.WAITING -> StorageMark.Waiting
    upload >= 0f -> StorageMark.Uploading
    rules.storage && flags and (TileFlags.ON_SERVER or TileFlags.ON_DEVICE) == TileFlags.ON_DEVICE -> StorageMark.OnDeviceOnly
    else -> StorageMark.None
  }

  fun favorite(flags: Int, rules: MarkRules): Boolean = rules.favorites && flags and TileFlags.FAVORITE != 0

  /** A model picked it. Marked in every list: only some are, also among favorites. */
  fun aiStar(flags: Int): Boolean = flags and TileFlags.AI_STAR != 0

  /** "0:07", "12:03", "1:02:03". */
  fun duration(millis: Long): String {
    val seconds = (millis / 1000).coerceAtLeast(0)
    val minutes = seconds / 60 % 60
    val rest = (seconds % 60).toString().padStart(2, '0')
    val hours = seconds / 3600
    return if (hours > 0) "$hours:${minutes.toString().padStart(2, '0')}:$rest" else "$minutes:$rest"
  }
}

/** Uploads somebody asked for and those of the backup, as tiles show them. Asked for every tile in every frame: no objects. */
interface TileUploads {
  /** 0 to 1 while it runs, or one of the numbers below. */
  fun state(high: Long, low: Long): Float

  companion object {
    const val NONE = -1f
    const val WAITING = -2f
    const val FAILED = -3f

    /** It has just arrived. The view shows it once and asks no more. */
    const val DONE = -4f

    val Nothing = object : TileUploads {
      override fun state(high: Long, low: Long) = NONE
    }
  }
}

/** [TileUploads] of rows that are set. Main thread. */
class RowUploads : TileUploads {
  private var states = RowMap<FloatArray>()

  fun set(all: Map<RowKey, Float>) {
    states.clear()
    for ((row, state) in all) states.put(row.high, row.low, floatArrayOf(state))
  }

  override fun state(high: Long, low: Long): Float = states.get(high, low)?.get(0) ?: TileUploads.NONE
}

/**
 * The selection as the grid needs it: what `core:api`'s Selection has, asked for every tile in every frame, so it makes
 * no objects. Main thread.
 */
interface GridSelection {
  /** Differs after every change. */
  val version: Long

  /** How many, also of photos that are not in this list. */
  val size: Int

  fun contains(list: IndexSnapshot, position: Int): Boolean

  /** Positions [first] until [until] of [list], all on or all off. */
  fun set(list: IndexSnapshot, first: Int, until: Int, selected: Boolean)

  /** What is selected now stays so, whatever the drag does. */
  fun dragStart()

  /** Everything between two positions, both included, and what was selected when the drag began. */
  fun dragTo(list: IndexSnapshot, anchor: Int, to: Int)

  fun dragEnd()

  object None : GridSelection {
    override val version get() = 0L
    override val size get() = 0
    override fun contains(list: IndexSnapshot, position: Int) = false
    override fun set(list: IndexSnapshot, first: Int, until: Int, selected: Boolean) = Unit
    override fun dragStart() = Unit
    override fun dragTo(list: IndexSnapshot, anchor: Int, to: Int) = Unit
    override fun dragEnd() = Unit
  }
}

/** [selection] on the grid. */
class SelectionOnGrid(val selection: Selection) : GridSelection {
  private val drag = DragSelection(selection)

  override val version get() = selection.state.value.version
  override val size get() = selection.state.value.size
  override fun contains(list: IndexSnapshot, position: Int) = selection.contains(list, position)
  override fun set(list: IndexSnapshot, first: Int, until: Int, selected: Boolean) = selection.set(list, first until until, selected)
  override fun dragStart() = drag.end()

  override fun dragTo(list: IndexSnapshot, anchor: Int, to: Int) {
    if (!drag.isActive) drag.begin(list, anchor)
    drag.moveTo(list, to)
  }

  override fun dragEnd() = drag.end()
}

/** A selection that only the grid changes. */
class RowSelection(var onChange: () -> Unit = {}) : GridSelection {
  private val rows = RowSet()
  private var before: RowSet? = null

  override var version = 0L
    private set
  override val size get() = rows.size

  override fun contains(list: IndexSnapshot, position: Int) = rows.contains(list.keyHigh(position), list.keyLow(position))

  override fun set(list: IndexSnapshot, first: Int, until: Int, selected: Boolean) {
    for (i in first until until) if (selected) rows.add(list.keyHigh(i), list.keyLow(i)) else rows.remove(list.keyHigh(i), list.keyLow(i))
    changed()
  }

  override fun dragStart() {
    before = RowSet().also { copy -> rows.forEach { high, low -> copy.add(high, low) } }
  }

  override fun dragTo(list: IndexSnapshot, anchor: Int, to: Int) {
    rows.clear()
    before?.forEach { high, low -> rows.add(high, low) }
    for (i in minOf(anchor, to)..maxOf(anchor, to)) rows.add(list.keyHigh(i), list.keyLow(i))
    changed()
  }

  override fun dragEnd() {
    before = null
  }

  fun add(row: RowKey) {
    rows.add(row.high, row.low)
    changed()
  }

  fun clear() {
    rows.clear()
    changed()
  }

  val keys: List<RowKey> get() = ArrayList<RowKey>(rows.size).also { list -> rows.forEach { high, low -> list += RowKey(high, low) } }

  private fun changed() {
    version++
    onChange()
  }
}
