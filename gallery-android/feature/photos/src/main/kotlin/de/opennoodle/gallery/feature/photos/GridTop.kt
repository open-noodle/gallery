package de.opennoodle.gallery.feature.photos

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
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
 * whether the photos carry the dates themselves (spec 2026-12-04, section 3).
 *
 * ADAPTER. ui/timeline's [TimelineState] is to say these three itself, as read-only flags. Until it does they are read here from
 * what is public today: the level at rest, the first photo on screen, and the offset the grid's listener reports. Switching to
 * those flags changes this file only.
 */
@Stable
internal class GridTop(private val timeline: TimelineState) {
  /** Pixels from the very top, as the grid last said. */
  private var offset by mutableFloatStateOf(0f)

  /** From the grid's listener. */
  fun scrolled(offset: Float) {
    this.offset = offset
  }

  /** Scrolled by more than a pixel: photos are under the title. */
  val underTitle: Boolean get() = offset > 1f || timeline.first > 0

  /** At the very top, or pulled past it. */
  val atTop: Boolean get() = offset <= 0f && timeline.first <= 0

  /** From [Levels.PAGED] out the photos carry month or year chips: the title shows no date. */
  val datesOnPhotos: Boolean get() = (timeline.level ?: Levels.START) >= Levels.PAGED
}

/**
 * What the title says of the photos on screen at [level]: nothing where the photos carry the dates (an empty line, so that it
 * fades), the month of the top photo over its year where days have headings, else the time from the top to the bottom.
 */
internal fun titleDates(firstDay: Int, lastDay: Int, level: Int, dayHeadings: Boolean, words: DateWords): TimeOnScreen = when {
  level >= Levels.PAGED -> TimeOnScreen("", "", NO_DATE)
  dayHeadings -> TimeOnScreen.of(firstDay, firstDay, Period.Month, words)
  else -> TimeOnScreen.of(firstDay, lastDay, Levels.period(level), words)
}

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

/**
 * ADAPTER. The band under the title while photos are under it: ui/timeline draws it, blurred, once `Timeline` takes
 * `seeThroughTop`. Until then its tint alone, the way API 30 has it: black 0.36 at the top, 0.22 where full strength ends at
 * the status bar + 22 dp, eased out to nothing at the status bar + 62 dp. Remove it with that switch.
 */
@Composable
internal fun TitleScrim(on: Boolean) {
  val policy = LocalMotionPolicy.current
  val shown by animateFloatAsState(if (on) 1f else 0f, policy.fade(Duration.Base), label = "scrim")
  if (shown == 0f) return
  val top = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
  Canvas(Modifier.fillMaxWidth().height(top + SCRIM).testTag("title-scrim").clearAndSetSemantics { }.graphicsLayer { alpha = shown }) {
    val edge = ((top + SCRIM_SOLID).toPx() / size.height).coerceIn(0f, 1f)
    val stops = buildList {
      add(0f to Color.Black.copy(alpha = .36f))
      for (n in 0..8) {
        val t = n / 8f
        add(edge + (1 - edge) * t to Color.Black.copy(alpha = .22f * (1 - t * t * (3 - 2 * t))))
      }
    }
    drawRect(Brush.verticalGradient(*stops.toTypedArray()))
  }
}

private val SCRIM = 62.dp
private val SCRIM_SOLID = 22.dp
