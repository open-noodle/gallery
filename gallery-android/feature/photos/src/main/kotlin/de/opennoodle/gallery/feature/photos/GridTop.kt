package de.opennoodle.gallery.feature.photos

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.timeline.AndroidDateWords
import de.opennoodle.gallery.ui.timeline.DateWords
import de.opennoodle.gallery.ui.timeline.Levels
import de.opennoodle.gallery.ui.timeline.Period
import de.opennoodle.gallery.ui.timeline.TimeOnScreen
import de.opennoodle.gallery.ui.timeline.TimelineState
import de.opennoodle.gallery.ui.timeline.TitlePace
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * What the Library's title needs of the grid: whether photos lie under the title, whether the grid is at its very top, and
 * whether the photos carry the dates themselves (spec 2026-12-04, section 3). [TimelineState] says them; All is this page's.
 */
@Stable
internal class GridTop(private val timeline: TimelineState) {
  /** Scrolled by more than a pixel: photos are under the title. */
  val underTitle: Boolean get() = timeline.photosUnderTitle

  /** Within 24 dp of the top, or pulled past it, also before there are photos. */
  val atTop: Boolean get() = timeline.isAtTop

  /** The photos carry month or year chips: the title shows no date. */
  val datesOnPhotos: Boolean get() = timeline.datesOnPhotos
}

/**
 * What the title says of the photos on screen at [level]: nothing where the photos carry the dates (an empty line, so that it
 * fades), the month of the top photo over its year where days have headings, else the time from the top to the bottom.
 */
internal fun titleDates(firstDay: Int, lastDay: Int, level: Int, dayHeadings: Boolean, words: DateWords): TimeOnScreen = when {
  datesOnPhotos(level) -> TimeOnScreen("", "", NO_DATE)
  dayHeadings -> TimeOnScreen.of(firstDay, firstDay, Period.Month, words)
  else -> TimeOnScreen.of(firstDay, lastDay, Levels.period(level), words)
}

/** As [TimelineState.datesOnPhotos] has it, of a level. */
private fun datesOnPhotos(level: Int) = level >= Levels.PAGED

/** Below any day. */
private const val NO_DATE = Long.MIN_VALUE

/** [titleDates] of what is on screen, as ui/timeline's `rememberTimeOnScreen` paces it: not faster than it can be read. */
@Composable
internal fun rememberTitleDates(timeline: TimelineState, snapshot: IndexSnapshot?, dayHeadings: Boolean): TimeOnScreen? {
  val strings = LocalStrings.current
  val words = remember(strings) { AndroidDateWords(strings.locale.locale) }
  var told by remember(words) { mutableStateOf<TimeOnScreen?>(null) }
  LaunchedEffect(timeline, snapshot, words, dayHeadings) {
    val list = snapshot?.takeIf { it.size > 0 }
    if (list == null) {
      told = null
      return@LaunchedEffect
    }
    val pace = TitlePace()
    val begun = System.nanoTime()
    fun now() = (System.nanoTime() - begun) / 1_000_000
    snapshotFlow { Triple(timeline.first, timeline.last, timeline.level) }.collectLatest { (first, last, level) ->
      if (first !in 0 until list.size || last !in 0 until list.size) return@collectLatest
      val next = titleDates(list.days[first], list.days[last], level ?: Levels.START, dayHeadings, words)
      val value = next.hashCode().toLong()
      if (told == null || told == next) pace.show(value, now() - SHOWN_LONG_AGO)
      while (true) {
        val wait = pace.due(value, now())
        if (wait < 0) break
        if (wait == 0L) {
          pace.show(value, now())
          told = next
          break
        }
        delay(wait)
      }
      if (told == null) told = next
    }
  }
  return told
}

private const val SHOWN_LONG_AGO = 10_000L
