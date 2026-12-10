package de.opennoodle.gallery.feature.photos

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.ui.timeline.DateWords
import de.opennoodle.gallery.ui.timeline.Levels
import de.opennoodle.gallery.ui.timeline.Period
import de.opennoodle.gallery.ui.timeline.TimeOnScreen
import de.opennoodle.gallery.ui.timeline.TimelineState
import de.opennoodle.gallery.ui.timeline.rememberPacedTime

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

/** [titleDates] of what is on screen, paced as ui/timeline's `rememberTimeOnScreen` is: not faster than it can be read. */
@Composable
internal fun rememberTitleDates(timeline: TimelineState, snapshot: IndexSnapshot?, dayHeadings: Boolean): TimeOnScreen? =
  rememberPacedTime(timeline, snapshot, dayHeadings) { first, last, level, words -> titleDates(first, last, level, dayHeadings, words) }

