package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.model.RemoteId

/** A photo as [ShelfRules] see it. [visibility] null: none (an asset of a later version). */
data class ShelfCandidate(
  val id: RemoteId,
  val isImage: Boolean,
  val visibility: AssetVisibility?,
  val isTrashed: Boolean,
  val isOwn: Boolean,
  val isFavorite: Boolean,
)

/** What may be shown in a set (`specs/2026-12-15-native-widgets-design.md`, "What may be shown"; iOS `ShelfRules`). */
object ShelfRules {
  fun allows(photo: ShelfCandidate, source: WidgetSource): Boolean {
    if (!photo.isImage || photo.isTrashed) return false
    val visibility = photo.visibility ?: return false
    val timeline = visibility == AssetVisibility.Timeline
    return when (source) {
      // An album or a Space shows what is in it as its page does, archived photos too, and those of whoever shares it.
      is WidgetSource.Album, is WidgetSource.Space -> timeline || visibility == AssetVisibility.Archive
      // A person, as the People page shows them: their photos in the timeline, whoever's they are.
      is WidgetSource.Person, is WidgetSource.SpacePerson -> timeline
      WidgetSource.All, WidgetSource.Memories -> timeline && photo.isOwn
      WidgetSource.Favorites -> timeline && photo.isOwn && photo.isFavorite
      // No set: nothing.
      else -> false
    }
  }
}

/** What a widget says instead of a photo. [key] is the shared fixtures' name of it, the iOS string's. */
enum class WidgetMessage(val key: String) {
  SignedOut("widget_signed_out"),
  NoPhotos("no_assets_to_show"),
  AlbumEmpty("widget_album_empty"),
  AlbumMissing("widget_album_missing"),
  AlbumWaiting("widget_album_waiting"),
  Unreachable("widget_unreachable_ios"),
}

/** [at] epoch milliseconds; a photo or a message. */
data class PlanEntry(val at: Long, val photo: ShelfPhoto? = null, val caption: String? = null, val message: WidgetMessage? = null)

sealed interface PlanReload {
  /** When the last photo has had its time. */
  data object AtEnd : PlanReload
  data class After(val at: Long) : PlanReload

  /** The app draws it again when it writes the shelf. */
  data object Never : PlanReload
}

/** [wish]: a source whose photos the app should prepare. */
data class WidgetPlan(val entries: List<PlanEntry>, val reload: PlanReload, val wish: WidgetSource? = null)

/**
 * The photos a widget shows from the shelf, every 20 minutes, 12 at most, in the order of its [WidgetState], as on iOS
 * (`WidgetPlanner.swift`; the order is in `fixtures/README.md`, "Widgets"). An Android widget shows the first entry, at the time its
 * work runs.
 */
object WidgetPlanner {
  const val STEP = 20 * 60 * 1000L
  const val MOST = 12

  /** A message is looked at again after this. */
  const val RETRY = 60 * 60 * 1000L

  /** A photo frame: all photos (null), favorites, or a collection. Any other source, or one this account does not have, is not found. */
  fun random(source: WidgetSource?, showName: Boolean, contents: ShelfContents, now: Long, state: WidgetState): WidgetPlan {
    val shelf = when (contents) {
      ShelfContents.SignedOut -> return message(WidgetMessage.SignedOut, now, PlanReload.Never)
      ShelfContents.Waiting -> return message(WidgetMessage.AlbumWaiting, now)
      is ShelfContents.Ready -> contents.shelf
    }
    return when (val chosen = source ?: WidgetSource.All) {
      WidgetSource.All, WidgetSource.Favorites -> {
        val set = shelf[chosen]
        if (set == null || set.photos.isEmpty()) message(if (set?.isIncomplete == true) WidgetMessage.Unreachable else WidgetMessage.NoPhotos, now)
        else photos(set.photos, null, now, state, null)
      }
      is WidgetSource.Album, is WidgetSource.Space, is WidgetSource.Person, is WidgetSource.SpacePerson -> {
        val collection = shelf.collection(chosen) ?: return message(WidgetMessage.AlbumMissing, now)
        val set = shelf[chosen] ?: return message(WidgetMessage.AlbumWaiting, now, PlanReload.Never, chosen)
        if (set.photos.isEmpty()) message(if (set.isIncomplete) WidgetMessage.Unreachable else WidgetMessage.AlbumEmpty, now, wish = chosen)
        else photos(set.photos, if (showName) collection.name else null, now, state, chosen)
      }
      else -> message(WidgetMessage.AlbumMissing, now)
    }
  }

  /** Today's memories in their order, with their titles; without any, a photo frame of all. */
  fun memories(contents: ShelfContents, now: Long, state: WidgetState): WidgetPlan {
    val set = (contents as? ShelfContents.Ready)?.shelf?.get(WidgetSource.Memories)
    if (set == null || set.photos.isEmpty()) return random(WidgetSource.All, false, contents, now, state)
    val entries = set.photos.take(MOST).mapIndexed { at, photo -> PlanEntry(now + at * STEP, photo, photo.caption) }
    return WidgetPlan(entries, PlanReload.AtEnd)
  }

  private fun steps(state: WidgetState, now: Long) = maxOf(0L, now - state.start) / STEP

  /** The photo at each place of the state's sequence: each round of [all] in its own order, shuffled from the seed and the round. */
  private fun photos(all: List<ShelfPhoto>, caption: String?, now: Long, state: WidgetState, wish: WidgetSource?): WidgetPlan {
    val steps = steps(state, now)
    val first = state.offset + steps
    val rounds = HashMap<Long, List<ShelfPhoto>>()
    val n = all.size.toLong()
    val entries = (0 until minOf(all.size, MOST)).map { at ->
      val place = first + at
      val round = Math.floorDiv(place, n)
      val photo = rounds.getOrPut(round) { order(all, state.seed + round) }[(place - round * n).toInt()]
      PlanEntry(if (at == 0) now else state.start + (steps + at) * STEP, photo, caption)
    }
    return WidgetPlan(entries, PlanReload.AtEnd, wish)
  }

  private fun message(message: WidgetMessage, now: Long, reload: PlanReload? = null, wish: WidgetSource? = null) =
    WidgetPlan(listOf(PlanEntry(now, message = message)), reload ?: PlanReload.After(now + RETRY), wish)

  /** The shuffle of round [seed]: Fisher-Yates from the last place down, with SplitMix64. The same on both apps. */
  fun <T> order(items: List<T>, seed: Long): List<T> {
    val out = items.toMutableList()
    val random = SplitMix(seed)
    for (at in out.size - 1 downTo 1) {
      val other = random.next().toULong().rem((at + 1).toULong()).toInt()
      out[at] = out[other].also { out[other] = out[at] }
    }
    return out
  }
}

/** SplitMix64: the same numbers for the same seed, on every device and in both apps. Arithmetic wraps at 64 bits. */
internal class SplitMix(private var state: Long) {
  fun next(): Long {
    state += -0x61c8864680b583ebL // 0x9E3779B97F4A7C15
    var z = state
    z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L // 0xBF58476D1CE4E5B9
    z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L // 0x94D049BB133111EB
    return z xor (z ushr 31)
  }
}
