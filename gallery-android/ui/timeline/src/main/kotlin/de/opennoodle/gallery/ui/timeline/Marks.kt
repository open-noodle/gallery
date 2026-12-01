package de.opennoodle.gallery.ui.timeline

import de.opennoodle.gallery.core.api.TileFlags

/** What a tile of this list may be marked with. A list's own page says nothing about what all of it has in common. */
data class MarkRules(
  /** Photos that are only on this phone. The user can turn it off. */
  val storage: Boolean = true,
  /** Photos of a space. The user can turn it off; a space's own pages, the trash and the locked folder never have it. */
  val spaces: Boolean = true,
  /** Favorites in a list of favorites are nothing unusual. */
  val favorites: Boolean = true,
  val stacks: Boolean = true,
)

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

/** The selection as the grid needs it. Asked for every tile in every frame: no objects. The model behind it is slice 16a's. */
interface GridSelection {
  /** How many, also of photos that are not in this list. */
  val size: Int

  fun contains(high: Long, low: Long): Boolean

  /** Positions [first] until [until] of what is shown, all on or all off. */
  fun set(first: Int, until: Int, selected: Boolean)

  /** A drag: everything between [anchor] and [to], both included, on top of what was selected when it began. Ends with the next call of another kind. */
  fun dragTo(anchor: Int, to: Int)

  fun dragEnd()

  object None : GridSelection {
    override val size get() = 0
    override fun contains(high: Long, low: Long) = false
    override fun set(first: Int, until: Int, selected: Boolean) = Unit
    override fun dragTo(anchor: Int, to: Int) = Unit
    override fun dragEnd() = Unit
  }
}
