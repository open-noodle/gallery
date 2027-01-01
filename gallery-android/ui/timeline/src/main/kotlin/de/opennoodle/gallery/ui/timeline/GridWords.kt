package de.opennoodle.gallery.ui.timeline

import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings

/** Everything the grid says, written or read aloud. */
interface GridWords : DateWords {
  val select: String
  val deselect: String
  val open: String
  val zoomIn: String
  val zoomOut: String
  val scrubber: String
  val video: String
  val image: String
  val motion: String
  val animated: String
  val favorite: String
  val aiStar: String
  val notBackedUp: String
  val uploading: String
  val waiting: String
  val uploadFailed: String
  fun stack(count: String?): String
  fun spaces(count: Int): String
  fun selectPeriod(period: String): String
  fun photos(count: Int): String

  /** Where a list without dates is: the [index]th of [total], from 1. */
  fun position(index: Int, total: Int): String = "$index / $total"
}

class AppGridWords(private val strings: Strings, private val dates: DateWords = AndroidDateWords(strings.locale.locale)) : GridWords, DateWords by dates {
  override val select = strings.get(S.select)
  override val deselect = strings.get(S.timeline_deselect)
  override val open = strings.get(S.open)
  override val zoomIn = strings.get(S.timeline_zoom_in)
  override val zoomOut = strings.get(S.timeline_zoom_out)
  override val scrubber = strings.get(S.timeline_scrubber)
  override val video = strings.get(S.video)
  override val image = strings.get(S.image)
  override val motion = strings.get(S.timeline_tile_motion)
  override val animated = strings.get(S.timeline_tile_animated)
  override val favorite = strings.get(S.favorite)
  override val aiStar = strings.get(S.ai_star)
  override val notBackedUp = strings.get(S.timeline_tile_not_backed_up)
  override val uploading = strings.get(S.uploading)
  override val waiting = strings.get(S.waiting)
  override val uploadFailed = strings.get(S.timeline_tile_upload_failed)
  override fun stack(count: String?) = if (count == null) strings.get(S.stack) else strings.get(S.timeline_tile_stack, "count" to count)
  override fun spaces(count: Int) = strings.get(S.timeline_tile_in_spaces, "count" to count)
  override fun selectPeriod(period: String) = strings.get(S.timeline_select_period, "period" to period)
  override fun photos(count: Int) = strings.get(S.timeline_overview_photo_count, "count" to count)
  private val numbers = java.text.NumberFormat.getIntegerInstance(strings.locale.locale)
  override fun position(index: Int, total: Int) = strings.get(S.search_relevance_position, "index" to numbers.format(index), "total" to numbers.format(total))
}

/** What a tile is, for who cannot see it: what it is, when it was taken, and what is unusual about it. */
internal fun tileLabel(flags: Int, date: String, facts: TileFacts?, upload: Float, rules: MarkRules, words: GridWords): String = buildList {
  when (Marks.kind(flags, facts?.isAnimated == true, rules)) {
    KindMark.Video -> {
      add(words.video)
      facts?.duration?.let(::add)
    }
    KindMark.Stack -> add(words.stack(facts?.stack))
    KindMark.Motion -> add(words.motion)
    KindMark.Animated -> add(words.animated)
    KindMark.None -> add(words.image)
  }
  add(date)
  // Said also where all of them are: it is a fact about the photo, not a mark.
  if (flags and TileFlags.FAVORITE != 0) add(words.favorite)
  if (Marks.aiStar(flags)) add(words.aiStar)
  when (Marks.storage(flags, upload, rules)) {
    StorageMark.OnDeviceOnly -> add(words.notBackedUp)
    StorageMark.Waiting -> add(words.waiting)
    StorageMark.Uploading -> add(words.uploading)
    StorageMark.Failed -> add(words.uploadFailed)
    StorageMark.None, StorageMark.Done -> Unit
  }
  if (rules.spaces && facts != null && facts.spaces > 0) add(words.spaces(facts.spaces))
}.joinToString(", ")
